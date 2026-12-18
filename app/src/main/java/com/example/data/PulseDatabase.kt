package com.example.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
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

/**
 * Opens the SQLCipher database lazily after unlock with a raw 256-bit key (no PBKDF2) and closes
 * it on lock after a `wal_checkpoint(TRUNCATE)`, so no plaintext-adjacent WAL frames outlive
 * the session.
 */
class PulseDatabaseManager(
    private val context: Context,
    private val keySession: KeyHierarchySession
) {
    private val mutex = Mutex()
    @Volatile
    private var dbInstance: PulseDatabase? = null
    @Volatile
    private var nativeLoaded = false

    /** Default rows are seeded at most once per open (i.e. once per unlock), not on every call. */
    @Volatile
    var seededForCurrentOpen: Boolean = false
        private set

    init {
        keySession.registerLockCallback {
            closeOnLockSync()
        }
    }

    /** Raw key of the open database; held until close because the connection pool reuses it. */
    @Volatile
    private var openKey: ByteArray? = null

    fun markSeeded() {
        seededForCurrentOpen = true
    }

    suspend fun getOrOpenDatabase(): PulseDatabase {
        dbInstance?.let { if (it.isOpen) return it }
        return mutex.withLock {
            dbInstance?.let { if (it.isOpen) return@withLock it }
            if (!nativeLoaded) {
                System.loadLibrary("sqlcipher")
                nativeLoaded = true
            }
            val rawKey = keySession.deriveDbRawHexKeyBytes()
            val factory = SupportOpenHelperFactory(rawKey, PerformancePragmas, true)
            val db = try {
                Room.databaseBuilder(context, PulseDatabase::class.java, DB_NAME)
                    .openHelperFactory(factory)
                    // Keep Room's journal mode in step with the WAL pragma set in postKey.
                    .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                    .fallbackToDestructiveMigration(false)
                    .build()
                    .also { it.openHelper.writableDatabase }
            } catch (t: Throwable) {
                rawKey.fill(0)
                throw t
            }
            // SQLCipher keeps a reference to this array and keys every extra WAL reader
            // connection with it later, so it must stay intact until the database is closed.
            // Zeroing it here made the next reader connection open with an all-zero key and
            // crash with "file is not a database". It is wiped in closeOnLockSync().
            openKey = rawKey
            seededForCurrentOpen = false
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

    /**
     * Normally checkpoints run only on lock. Deletions call this too so removed rows don't
     * linger in the WAL until the next lock.
     */
    fun checkpointWalTruncate() {
        val db = dbInstance ?: return
        if (!db.isOpen) return
        runCatching {
            db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE);").use { c ->
                c.moveToFirst()
            }
        }
    }

    fun isOpen(): Boolean = dbInstance?.isOpen == true

    fun closeOnLockSync() {
        val db = dbInstance ?: return
        dbInstance = null
        seededForCurrentOpen = false
        try {
            runCatching {
                if (db.isOpen) {
                    db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE);").use { it.moveToFirst() }
                    db.close()
                }
            }
        } finally {
            openKey?.fill(0)
            openKey = null
        }
    }

    companion object {
        const val DB_NAME = "pulse_vault.db"
    }
}

/**
 * Per-connection pragmas applied right after the key: WAL + synchronous=NORMAL avoid an fsync per
 * transaction, secure_delete=FAST zeroes freed pages that live in the WAL/btree without full-page
 * rewrites, and cipher_memory_security stays OFF (it locks and wipes every SQLCipher allocation,
 * a large CPU cost; key buffers are zeroed by Pulse itself).
 */
private object PerformancePragmas : SQLiteDatabaseHook {
    override fun preKey(connection: SQLiteConnection) {}
    override fun postKey(connection: SQLiteConnection) {
        connection.setPragma("PRAGMA cipher_memory_security = OFF;")
        connection.executeForString("PRAGMA journal_mode = WAL;", null, null)
        connection.setPragma("PRAGMA synchronous = NORMAL;")
        // secure_delete echoes its new value as a result row (2 for FAST), so it must be run as
        // a query: execute() rejects any statement that returns rows and the open would fail.
        connection.executeForLong("PRAGMA secure_delete = FAST;", null, null)
    }
}

/**
 * Runs a setting pragma whether or not it echoes a result row. execute() refuses statements that
 * return rows, but by then SQLite has already applied the setting, so the same pragma is re-run as
 * a one-row query only in that case. Any other error still fails the open.
 */
private fun SQLiteConnection.setPragma(sql: String) {
    try {
        execute(sql, null, null)
    } catch (e: RuntimeException) {
        if (e.message?.contains("rawQuery", ignoreCase = true) == true) {
            executeForString(sql, null, null)
        } else {
            throw e
        }
    }
}
