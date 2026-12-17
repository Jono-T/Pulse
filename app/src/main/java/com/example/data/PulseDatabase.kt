package com.example.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.example.security.CryptoPrimitives
import com.example.security.KeyHierarchySession
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.zetetic.database.sqlcipher.SQLiteConnection
import net.zetetic.database.sqlcipher.SQLiteDatabaseHook
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

@Database(
    entities = [
        PulseEntryEntity::class,
        TagEntity::class,
        EntryTagCrossRef::class,
        PhotoAttachmentEntity::class,
        EdgeSessionEntity::class,
        EdgeEventEntity::class,
        ChallengeCardEntity::class,
        ProgramProgressEntity::class,
        AchievementEntity::class,
        RoutineTemplateEntity::class,
        CoachModelEntity::class,
        ChallengeEntity::class,
        QuestEntity::class,
        KegelSessionEntity::class,
        VaultFeatureSettingsEntity::class,
        DailyRollupEntity::class,
        WeeklyRollupEntity::class,
        TimingHistogramBinEntity::class,
        TechniqueStatsEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class PulseDatabase : RoomDatabase() {
    abstract fun entryDao(): PulseEntryDao
    abstract fun edgeDao(): EdgeDao
    abstract fun settingsAndRollupDao(): SettingsAndRollupDao
}

class PulseDatabaseManager(
    private val context: Context,
    private val keySession: KeyHierarchySession
) {
    private val mutex = Mutex()
    @Volatile
    private var dbInstance: PulseDatabase? = null

    init {
        System.loadLibrary("sqlcipher")
        keySession.registerLockCallback {
            closeOnLockSync()
        }
    }

    suspend fun getOrOpenDatabase(): PulseDatabase {
        dbInstance?.let { if (it.isOpen) return it }
        return mutex.withLock {
            dbInstance?.let { if (it.isOpen) return@withLock it }
            val rawKey = keySession.deriveDbRawHexKeyBytes()
            val hook = object : SQLiteDatabaseHook {
                override fun preKey(connection: SQLiteConnection) {}
                override fun postKey(connection: SQLiteConnection) {
                    connection.executeForString("PRAGMA journal_mode = WAL;", null, null)
                    connection.execute("PRAGMA synchronous = NORMAL;", null, null)
                    connection.execute("PRAGMA secure_delete = FAST;", null, null)
                }
            }
            val factory = SupportOpenHelperFactory(rawKey, hook, true)
            val db = Room.databaseBuilder(context, PulseDatabase::class.java, "pulse_vault.db")
                .openHelperFactory(factory)
                .fallbackToDestructiveMigration(false)
                .build()
            // Trigger open & seed defaults if first open
            db.openHelper.writableDatabase
            rawKey.fill(0)
            dbInstance = db
            db
        }
    }

    fun getCipherVersion(): String {
        val db = dbInstance ?: return "Locked"
        if (!db.isOpen) return "Locked"
        return runCatching {
            db.openHelper.readableDatabase.query("PRAGMA cipher_version;").use { c ->
                if (c.moveToFirst()) c.getString(0) else "Unknown"
            }
        }.getOrDefault("Active")
    }

    fun checkpointWalTruncate() {
        val db = dbInstance ?: return
        if (!db.isOpen) return
        runCatching {
            db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE);").use { c ->
                c.moveToFirst()
            }
        }
    }

    suspend fun rekeyDatabase(newMasterKey: ByteArray) {
        val db = getOrOpenDatabase()
        val derived = CryptoPrimitives.hkdfSha256(
            ikm = newMasterKey,
            salt = "pulse-db-salt".toByteArray(),
            info = "pulse-sqlcipher-db-v1".toByteArray(),
            length = 32
        )
        val rawHex = CryptoPrimitives.toRawSqlCipherKeyBytes(derived)
        try {
            val hexStr = String(rawHex, Charsets.US_ASCII)
            db.openHelper.writableDatabase.query("PRAGMA rekey = $hexStr;").use { it.moveToFirst() }
            checkpointWalTruncate()
        } finally {
            derived.fill(0)
            rawHex.fill(0)
        }
    }

    fun isOpen(): Boolean = dbInstance?.isOpen == true

    fun closeOnLockSync() {
        val db = dbInstance ?: return
        dbInstance = null
        runCatching {
            if (db.isOpen) {
                db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE);").use { it.moveToFirst() }
                db.close()
            }
        }
    }
}
