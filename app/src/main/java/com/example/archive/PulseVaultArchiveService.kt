package com.example.archive

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.example.data.*
import com.example.engine.RoutineExportPayload
import com.example.media.PhotoVaultManager
import com.example.security.Argon2Kdf
import com.example.security.CryptoPrimitives
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

@Serializable
data class ArchivePhotoRef(
    val id: String,
    val entryId: String,
    val zipFileName: String,
    val mimeType: String,
    val createdAt: Long
)

@Serializable
data class ArchiveEntryDto(
    val id: String,
    val timestampMillis: Long,
    val durationMinutes: Int,
    val intensityScore: Int,
    val moodRating: Int,
    val energyLevel: Int,
    val contextType: String,
    val notes: String,
    val createdAt: Long,
    val updatedAt: Long,
    val tagIds: List<String> = emptyList()
)

@Serializable
data class ArchiveTagDto(val id: String, val name: String, val colorHex: String, val isBuiltIn: Boolean)

@Serializable
data class ArchiveEdgeSessionDto(
    val id: String,
    val entryId: String,
    val mode: String,
    val protocolType: String? = null,
    val tempoPattern: String = "CONSTANT",
    val programLevelId: String? = null,
    val routineTemplateId: String? = null,
    val startedAt: Long,
    val endedAt: Long,
    val edgeCount: Int,
    val closeCallCount: Int = 0,
    val avgTimeToEdgeSec: Int = 0,
    val avgRecoverySec: Int = 0,
    val controlScore: Int,
    val finishOutcome: String,
    val oddsAtStart: Int = -1,
    val oddsHidden: Boolean = false,
    val focusScore: Int? = null,
    val distractionLevel: Int? = null,
    val techniqueLabel: String? = null,
    val coachTakeaway: String? = null
)

@Serializable
data class ArchiveEdgeEventDto(
    val sessionId: String,
    val type: String,
    val elapsedMillis: Long,
    val arousalLevel: Int? = null,
    val payload: String? = null
)

@Serializable
data class ArchiveRoutineDto(
    val id: String,
    val name: String,
    val description: String,
    val blocksJson: String,
    val isPinned: Boolean,
    val isFavorite: Boolean,
    val createdAt: Long
)

@Serializable
data class ArchiveCardDto(
    val id: String,
    val title: String,
    val instructionText: String,
    val phaseSpecJson: String,
    val isBuiltIn: Boolean,
    val isEnabled: Boolean
)

@Serializable
data class ArchiveProgramDto(
    val levelId: String,
    val programName: String,
    val levelOrder: Int,
    val goalSummary: String,
    val targetEdges: Int,
    val targetDurationMin: Int,
    val maxRecoverySec: Int,
    val isUnlocked: Boolean,
    val isCompleted: Boolean,
    val unlockedAt: Long? = null,
    val completedAt: Long? = null
)

@Serializable
data class ArchiveAchievementDto(
    val id: String,
    val title: String,
    val description: String,
    val unlockedAt: Long? = null
)

@Serializable
data class ArchiveKegelDto(
    val id: String,
    val routineName: String,
    val startedAt: Long,
    val durationSec: Int,
    val completedReps: Int
)

@Serializable
data class ArchiveChallengeDto(
    val id: String,
    val title: String,
    val description: String,
    val rulesJson: String,
    val isPartnerControlled: Boolean,
    val partnerPinSaltB64: String? = null,
    val partnerPinHashB64: String? = null,
    val startedAt: Long,
    val targetDays: Int,
    val completedSessions: Int,
    val targetSessions: Int,
    val currentOdds: Int,
    val lastFinishAllowedAt: Long? = null,
    val status: String
)

@Serializable
data class PulseVaultManifest(
    val schemaVersion: Int = 3,
    val exportedAt: Long,
    val entries: List<ArchiveEntryDto> = emptyList(),
    val tags: List<ArchiveTagDto> = emptyList(),
    val photos: List<ArchivePhotoRef> = emptyList(),
    val edgeSessions: List<ArchiveEdgeSessionDto> = emptyList(),
    val edgeEvents: List<ArchiveEdgeEventDto> = emptyList(),
    val cards: List<ArchiveCardDto> = emptyList(),
    val programs: List<ArchiveProgramDto> = emptyList(),
    val achievements: List<ArchiveAchievementDto> = emptyList(),
    val routines: List<ArchiveRoutineDto> = emptyList(),
    val kegelSessions: List<ArchiveKegelDto> = emptyList(),
    val challenges: List<ArchiveChallengeDto> = emptyList()
)

data class ArchiveImportSummary(
    val entriesImported: Int,
    val photosImported: Int,
    val sessionsImported: Int,
    val routinesImported: Int,
    val sourceSchemaVersion: Int
)

class PulseVaultArchiveService(
    private val context: Context,
    private val repository: PulseRepository,
    private val photoVault: PhotoVaultManager
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    companion object {
        private val MAGIC_VAULT = "PULSEV3".toByteArray(Charsets.US_ASCII)
        private val MAGIC_ROUTINE = "PULSERT1".toByteArray(Charsets.US_ASCII)
        private const val CHUNK_SIZE = 64 * 1024
        private const val MAX_ZIP_ENTRIES = 1000
        private const val MAX_SINGLE_ENTRY_BYTES = 15L * 1024L * 1024L
        private const val MAX_TOTAL_UNCOMPRESSED_BYTES = 250L * 1024L * 1024L
        private const val DEFAULT_ROUTINE_KEY_TAG = "pulse-routine-default-key-v1"
    }

    suspend fun exportVaultToUri(uri: Uri, passwordChars: CharArray): Int = withContext(Dispatchers.IO) {
        val db = repository.ensureSeeded()
        val entryDao = db.entryDao()
        val edgeDao = db.edgeDao()

        val entries = entryDao.getAllEntriesOnce()
        val tags = entryDao.getAllTagsOnce()
        val refs = entryDao.getAllEntryTagRefsOnce().groupBy { it.entryId }
        val photos = entryDao.getAllPhotosOnce()
        val sessions = edgeDao.getAllSessionsOnce().filter { !it.isCheckpointedActive }
        val events = edgeDao.getAllEventsOnce()
        val cards = edgeDao.getAllCardsOnce()
        val programs = edgeDao.getAllProgramsOnce()
        val achievements = edgeDao.getAllAchievementsOnce()
        val routines = edgeDao.getAllRoutinesOnce()
        val kegels = edgeDao.getAllKegelSessionsOnce()
        val challenges = edgeDao.getAllChallengesOnce()

        val photoRefs = photos.map { p ->
            ArchivePhotoRef(p.id, p.entryId, "photos/${p.id}.jpg", p.mimeType, p.createdAt)
        }
        val manifest = PulseVaultManifest(
            schemaVersion = 3,
            exportedAt = System.currentTimeMillis(),
            entries = entries.map { e ->
                ArchiveEntryDto(
                    e.id, e.timestampMillis, e.durationMinutes, e.intensityScore,
                    e.moodRating, e.energyLevel, e.contextType, e.notes,
                    e.createdAt, e.updatedAt,
                    refs[e.id]?.map { it.tagId } ?: emptyList()
                )
            },
            tags = tags.map { ArchiveTagDto(it.id, it.name, it.colorHex, it.isBuiltIn) },
            photos = photoRefs,
            edgeSessions = sessions.map { s ->
                ArchiveEdgeSessionDto(
                    s.id, s.entryId, s.mode, s.protocolType, s.tempoPattern,
                    s.programLevelId, s.routineTemplateId, s.startedAt, s.endedAt,
                    s.edgeCount, s.closeCallCount, s.avgTimeToEdgeSec, s.avgRecoverySec,
                    s.controlScore, s.finishOutcome, s.oddsAtStart, s.oddsHidden,
                    s.focusScore, s.distractionLevel, s.techniqueLabel, s.coachTakeaway
                )
            },
            edgeEvents = events.map { ev ->
                ArchiveEdgeEventDto(ev.sessionId, ev.type, ev.elapsedMillis, ev.arousalLevel, ev.payload)
            },
            cards = cards.map { ArchiveCardDto(it.id, it.title, it.instructionText, it.phaseSpecJson, it.isBuiltIn, it.isEnabled) },
            programs = programs.map {
                ArchiveProgramDto(it.levelId, it.programName, it.levelOrder, it.goalSummary, it.targetEdges, it.targetDurationMin, it.maxRecoverySec, it.isUnlocked, it.isCompleted, it.unlockedAt, it.completedAt)
            },
            achievements = achievements.map { ArchiveAchievementDto(it.id, it.title, it.description, it.unlockedAt) },
            routines = routines.map { ArchiveRoutineDto(it.id, it.name, it.description, it.blocksJson, it.isPinned, it.isFavorite, it.createdAt) },
            kegels.map { ArchiveKegelDto(it.id, it.routineName, it.startedAt, it.durationSec, it.completedReps) },
            challenges.map {
                ArchiveChallengeDto(
                    id = it.id,
                    title = it.title,
                    description = it.description,
                    rulesJson = it.rulesJson,
                    isPartnerControlled = it.isPartnerControlled,
                    partnerPinSaltB64 = it.partnerPinSaltB64,
                    partnerPinHashB64 = it.partnerPinHashB64,
                    startedAt = it.startedAt,
                    targetDays = it.targetDays,
                    completedSessions = it.completedSessions,
                    targetSessions = it.targetSessions,
                    currentOdds = it.currentOdds,
                    lastFinishAllowedAt = it.lastFinishAllowedAt,
                    status = it.status
                )
            }
        )

        val salt = CryptoPrimitives.randomBytes(16)
        val baseNonce = CryptoPrimitives.randomBytes(12)
        val mCost = 65536
        val tCost = 3
        val pCost = Argon2Kdf.recommendedParallelism()
        val pwBytes = CryptoPrimitives.charsToUtf8Bytes(passwordChars)
        val streamKey = try {
            Argon2Kdf.deriveArgon2id(pwBytes, salt, tCost, mCost, pCost, 32)
        } finally {
            pwBytes.fill(0)
            CryptoPrimitives.zeroize(passwordChars)
        }

        val headerBytes = buildVaultHeader(3, 1, mCost, tCost, pCost, salt, baseNonce)
        val rawOut = context.contentResolver.openOutputStream(uri)
            ?: throw IllegalStateException("Cannot open export destination")

        try {
            rawOut.use { out ->
                out.write(headerBytes)
                ChunkedAeadOutputStream(BufferedOutputStream(out), streamKey, baseNonce, headerBytes).use { encOut ->
                    ZipOutputStream(encOut).use { zip ->
                        // Manifest JSON (DEFLATED)
                        val manifestBytes = json.encodeToString(manifest).toByteArray(Charsets.UTF_8)
                        val manifestEntry = ZipEntry("manifest.json").apply { method = ZipEntry.DEFLATED }
                        zip.putNextEntry(manifestEntry)
                        zip.write(manifestBytes)
                        zip.closeEntry()

                        // Photos (STORED - no wasted CPU recompressing JPEGs)
                        for (photo in photos) {
                            val imgBytes = photoVault.decryptFullImageBytes(photo) ?: continue
                            try {
                                val crc = CRC32().apply { update(imgBytes) }.value
                                val imgEntry = ZipEntry("photos/${photo.id}.jpg").apply {
                                    method = ZipEntry.STORED
                                    size = imgBytes.size.toLong()
                                    compressedSize = imgBytes.size.toLong()
                                    this.crc = crc
                                }
                                zip.putNextEntry(imgEntry)
                                zip.write(imgBytes)
                                zip.closeEntry()
                            } finally {
                                imgBytes.fill(0)
                            }
                        }
                    }
                }
            }
            return@withContext entries.size
        } finally {
            streamKey.fill(0)
        }
    }

    suspend fun importVaultFromUri(uri: Uri, passwordChars: CharArray): ArchiveImportSummary = withContext(Dispatchers.IO) {
        val rawIn = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Cannot open archive")

        val pwBytes = CryptoPrimitives.charsToUtf8Bytes(passwordChars)
        var streamKey: ByteArray? = null

        try {
            BufferedInputStream(rawIn).use { bis ->
                val dataIn = DataInputStream(bis)
                val magic = ByteArray(MAGIC_VAULT.size)
                dataIn.readFully(magic)
                if (!magic.contentEquals(MAGIC_VAULT)) {
                    throw IllegalArgumentException("Not a valid .pulsevault archive")
                }
                val version = dataIn.readInt()
                val kdfId = dataIn.readInt()
                val mCost = dataIn.readInt()
                val tCost = dataIn.readInt()
                val pCost = dataIn.readInt()
                val salt = ByteArray(16).also { dataIn.readFully(it) }
                val baseNonce = ByteArray(12).also { dataIn.readFully(it) }

                if (kdfId != 1 || mCost !in 4096..262144 || tCost !in 1..10 || pCost !in 1..16) {
                    throw IllegalArgumentException("Unsupported KDF parameters")
                }
                val headerBytes = buildVaultHeader(version, kdfId, mCost, tCost, pCost, salt, baseNonce)
                streamKey = Argon2Kdf.deriveArgon2id(pwBytes, salt, tCost, mCost, pCost, 32)

                var manifest: PulseVaultManifest? = null
                val photoBytesMap = mutableMapOf<String, ByteArray>()
                var totalBytesRead = 0L
                var entryCount = 0

                ChunkedAeadInputStream(dataIn, streamKey, baseNonce, headerBytes).use { decIn ->
                    ZipInputStream(decIn).use { zip ->
                        var entry = zip.nextEntry
                        while (entry != null) {
                            entryCount++
                            if (entryCount > MAX_ZIP_ENTRIES) {
                                throw IllegalArgumentException("Archive exceeds max entry limit")
                            }
                            val name = entry.name
                            if (name.contains("..") || name.startsWith("/") || name.startsWith("\\")) {
                                throw SecurityException("Rejected unsafe path in archive: $name")
                            }
                            if (!entry.isDirectory) {
                                val bytes = readZipEntryBounded(zip, MAX_SINGLE_ENTRY_BYTES)
                                totalBytesRead += bytes.size
                                if (totalBytesRead > MAX_TOTAL_UNCOMPRESSED_BYTES) {
                                    throw IllegalArgumentException("Archive exceeds safe uncompressed size limit")
                                }
                                if (name == "manifest.json") {
                                    manifest = json.decodeFromString<PulseVaultManifest>(bytes.toString(Charsets.UTF_8))
                                } else if (name.startsWith("photos/")) {
                                    photoBytesMap[name] = bytes
                                }
                            }
                            zip.closeEntry()
                            entry = zip.nextEntry
                        }
                    }
                }

                val parsed = manifest ?: throw IllegalArgumentException("Archive missing manifest.json")
                val migrated = migrateManifestIfNeeded(parsed)
                val db = repository.ensureSeeded()
                val entryDao = db.entryDao()
                val edgeDao = db.edgeDao()

                var importedPhotos = 0
                val existingPhotos = entryDao.getAllPhotosOnce().associateBy { it.id }
                val ingestedPhotos = mutableListOf<PhotoAttachmentEntity>()
                try {
                    for (pref in migrated.photos) {
                        val existing = existingPhotos[pref.id]
                        if (existing != null && photoVault.hasEncryptedFiles(existing)) {
                            continue
                        }
                        val rawImg = photoBytesMap[pref.zipFileName] ?: continue
                        val storedPhoto = photoVault.ingestRawImageBytes(
                            entryId = pref.entryId,
                            rawBytes = rawImg,
                            overridePhotoId = pref.id,
                            createdAtMillis = pref.createdAt
                        )
                        ingestedPhotos += storedPhoto
                        importedPhotos++
                    }
                } finally {
                    photoBytesMap.values.forEach { it.fill(0) }
                }

                try {
                    db.withTransaction {
                        if (migrated.tags.isNotEmpty()) {
                            entryDao.upsertTags(migrated.tags.map { TagEntity(it.id, it.name, it.colorHex, it.isBuiltIn) })
                        }
                        for (e in migrated.entries) {
                            entryDao.upsertEntry(
                                PulseEntryEntity(e.id, e.timestampMillis, e.durationMinutes, e.intensityScore, e.moodRating, e.energyLevel, e.contextType, e.notes, e.createdAt, e.updatedAt)
                            )
                            entryDao.deleteTagsForEntry(e.id)
                            if (e.tagIds.isNotEmpty()) {
                                entryDao.insertEntryTagRefs(e.tagIds.map { EntryTagCrossRef(e.id, it) })
                            }
                        }
                        if (ingestedPhotos.isNotEmpty()) {
                            entryDao.insertPhotos(ingestedPhotos)
                        }
                        for (s in migrated.edgeSessions) {
                            edgeDao.upsertSession(
                                EdgeSessionEntity(
                                    s.id, s.entryId, s.mode, s.protocolType, s.tempoPattern,
                                    s.programLevelId, s.routineTemplateId, s.startedAt, s.endedAt,
                                    s.edgeCount, s.closeCallCount, s.avgTimeToEdgeSec, s.avgRecoverySec,
                                    s.controlScore, s.finishOutcome, s.oddsAtStart, s.oddsHidden,
                                    s.focusScore, s.distractionLevel, s.techniqueLabel, s.coachTakeaway,
                                    false, null
                                )
                            )
                        }
                        val sessionIdsToReplaceEvents = (
                            migrated.edgeSessions.map { it.id } + migrated.edgeEvents.map { it.sessionId }
                        ).toSet()
                        sessionIdsToReplaceEvents.forEach { sid ->
                            edgeDao.deleteEventsForSession(sid)
                        }
                        if (migrated.edgeEvents.isNotEmpty()) {
                            edgeDao.insertEvents(migrated.edgeEvents.map { EdgeEventEntity(sessionId = it.sessionId, type = it.type, elapsedMillis = it.elapsedMillis, arousalLevel = it.arousalLevel, payload = it.payload) })
                        }
                        if (migrated.cards.isNotEmpty()) {
                            edgeDao.upsertCards(migrated.cards.map { ChallengeCardEntity(it.id, it.title, it.instructionText, it.phaseSpecJson, it.isBuiltIn, it.isEnabled) })
                        }
                        if (migrated.programs.isNotEmpty()) {
                            edgeDao.upsertPrograms(
                                migrated.programs.map {
                                    ProgramProgressEntity(
                                        levelId = it.levelId,
                                        programName = it.programName,
                                        levelOrder = it.levelOrder,
                                        goalSummary = it.goalSummary,
                                        targetEdges = it.targetEdges,
                                        targetDurationMin = it.targetDurationMin,
                                        maxRecoverySec = it.maxRecoverySec,
                                        isUnlocked = it.isUnlocked,
                                        isCompleted = it.isCompleted,
                                        unlockedAt = it.unlockedAt,
                                        completedAt = it.completedAt
                                    )
                                }
                            )
                        }
                        if (migrated.achievements.isNotEmpty()) {
                            edgeDao.upsertAchievements(
                                migrated.achievements.map {
                                    AchievementEntity(it.id, it.title, it.description, it.unlockedAt)
                                }
                            )
                        }
                        if (migrated.routines.isNotEmpty()) {
                            migrated.routines.forEach { edgeDao.upsertRoutine(RoutineTemplateEntity(it.id, it.name, it.description, it.blocksJson, it.isPinned, it.isFavorite, it.createdAt)) }
                        }
                        if (migrated.kegelSessions.isNotEmpty()) {
                            migrated.kegelSessions.forEach { edgeDao.insertKegelSession(KegelSessionEntity(it.id, it.routineName, it.startedAt, it.durationSec, it.completedReps)) }
                        }
                        if (migrated.challenges.isNotEmpty()) {
                            val existingChallenges = edgeDao.getAllChallengesOnce().associateBy { it.id }
                            migrated.challenges.forEach { c ->
                                val prev = existingChallenges[c.id]
                                edgeDao.upsertChallenge(
                                    ChallengeEntity(
                                        id = c.id,
                                        title = c.title,
                                        description = c.description,
                                        rulesJson = c.rulesJson,
                                        isPartnerControlled = c.isPartnerControlled,
                                        partnerPinSaltB64 = c.partnerPinSaltB64 ?: prev?.partnerPinSaltB64,
                                        partnerPinHashB64 = c.partnerPinHashB64 ?: prev?.partnerPinHashB64,
                                        startedAt = c.startedAt,
                                        targetDays = c.targetDays,
                                        completedSessions = c.completedSessions,
                                        targetSessions = c.targetSessions,
                                        currentOdds = c.currentOdds,
                                        lastFinishAllowedAt = c.lastFinishAllowedAt,
                                        status = c.status
                                    )
                                )
                            }
                        }
                    }
                } catch (e: Exception) {
                    ingestedPhotos.forEach { photoVault.deleteEncryptedFiles(it) }
                    throw e
                }

                repository.rebuildRollupsAndCoach()

                return@withContext ArchiveImportSummary(
                    entriesImported = migrated.entries.size,
                    photosImported = importedPhotos,
                    sessionsImported = migrated.edgeSessions.size,
                    routinesImported = migrated.routines.size,
                    sourceSchemaVersion = parsed.schemaVersion
                )
            }
        } catch (_: AEADBadTagException) {
            throw IllegalArgumentException("Incorrect archive password or corrupted file")
        } finally {
            pwBytes.fill(0)
            streamKey?.fill(0)
            CryptoPrimitives.zeroize(passwordChars)
        }
    }

    suspend fun exportRoutineToUri(uri: Uri, template: RoutineTemplateEntity, passwordChars: CharArray?) =
        withContext(Dispatchers.IO) {
            val payload = RoutineExportPayload(
                schemaVersion = 1,
                name = template.name,
                description = template.description,
                blocks = json.decodeFromString(template.blocksJson)
            )
            val plain = json.encodeToString(payload).toByteArray(Charsets.UTF_8)
            val salt = CryptoPrimitives.randomBytes(16)
            val secretBytes = if (passwordChars != null && passwordChars.isNotEmpty()) {
                CryptoPrimitives.charsToUtf8Bytes(passwordChars)
            } else {
                DEFAULT_ROUTINE_KEY_TAG.toByteArray(Charsets.UTF_8)
            }
            val key = Argon2Kdf.deriveArgon2id(secretBytes, salt, 2, 16384, 2, 32)
            secretBytes.fill(0)
            CryptoPrimitives.zeroize(passwordChars)
            try {
                val (iv, ct) = CryptoPrimitives.aesGcmEncrypt(key, plain, MAGIC_ROUTINE + salt)
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(MAGIC_ROUTINE)
                    out.write(salt)
                    out.write(iv)
                    out.write(ct)
                }
            } finally {
                key.fill(0)
                plain.fill(0)
            }
        }

    suspend fun importRoutineFromUri(uri: Uri, passwordChars: CharArray?): RoutineTemplateEntity =
        withContext(Dispatchers.IO) {
            val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                val limit = com.example.engine.RoutineGraph.MAX_ROUTINE_FILE_BYTES
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(8 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > limit) throw IllegalArgumentException("Routine file is too large")
                }
                out.toByteArray()
            } ?: throw IllegalStateException("Cannot read .pulseroutine file")
            if (bytes.size < MAGIC_ROUTINE.size + 16 + 12 + 16 ||
                !bytes.copyOfRange(0, MAGIC_ROUTINE.size).contentEquals(MAGIC_ROUTINE)
            ) {
                throw IllegalArgumentException("Invalid .pulseroutine file")
            }
            val saltStart = MAGIC_ROUTINE.size
            val salt = bytes.copyOfRange(saltStart, saltStart + 16)
            val iv = bytes.copyOfRange(saltStart + 16, saltStart + 28)
            val ct = bytes.copyOfRange(saltStart + 28, bytes.size)

            val secretBytes = if (passwordChars != null && passwordChars.isNotEmpty()) {
                CryptoPrimitives.charsToUtf8Bytes(passwordChars)
            } else {
                DEFAULT_ROUTINE_KEY_TAG.toByteArray(Charsets.UTF_8)
            }
            val key = Argon2Kdf.deriveArgon2id(secretBytes, salt, 2, 16384, 2, 32)
            secretBytes.fill(0)
            CryptoPrimitives.zeroize(passwordChars)

            val plain = try {
                CryptoPrimitives.aesGcmDecrypt(key, iv, ct, MAGIC_ROUTINE + salt)
            } catch (_: AEADBadTagException) {
                throw IllegalArgumentException("Incorrect routine password or corrupted file")
            } finally {
                key.fill(0)
            }
            val decoded = json.decodeFromString<RoutineExportPayload>(plain.toString(Charsets.UTF_8))
            plain.fill(0)
            val payload = com.example.engine.RoutineGraph.sanitize(decoded).getOrElse {
                throw IllegalArgumentException("Routine can't be imported: ${it.message}")
            }
            val entity = RoutineTemplateEntity(
                id = "rt_${java.util.UUID.randomUUID()}",
                name = payload.name,
                description = payload.description,
                blocksJson = json.encodeToString(payload.blocks),
                isPinned = false,
                isFavorite = false,
                createdAt = System.currentTimeMillis()
            )
            repository.ensureSeeded().edgeDao().upsertRoutine(entity)
            entity
        }

    private fun migrateManifestIfNeeded(manifest: PulseVaultManifest): PulseVaultManifest {
        return when (manifest.schemaVersion) {
            1, 2, 3 -> manifest.copy(schemaVersion = 3)
            else -> throw IllegalArgumentException("Unsupported archive schema version ${manifest.schemaVersion}")
        }
    }

    private fun buildVaultHeader(
        version: Int,
        kdfId: Int,
        mCost: Int,
        tCost: Int,
        pCost: Int,
        salt: ByteArray,
        baseNonce: ByteArray
    ): ByteArray {
        val bb = ByteBuffer.allocate(MAGIC_VAULT.size + 4 * 5 + 16 + 12)
        bb.put(MAGIC_VAULT)
        bb.putInt(version)
        bb.putInt(kdfId)
        bb.putInt(mCost)
        bb.putInt(tCost)
        bb.putInt(pCost)
        bb.put(salt)
        bb.put(baseNonce)
        return bb.array()
    }

    private fun readZipEntryBounded(zip: ZipInputStream, maxBytes: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0L
        while (true) {
            val read = zip.read(buf)
            if (read <= 0) break
            total += read
            if (total > maxBytes) throw IllegalArgumentException("Archive entry exceeds size limit")
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }

    private class ChunkedAeadOutputStream(
        private val out: OutputStream,
        private val keyBytes: ByteArray,
        private val baseNonce: ByteArray,
        private val headerAad: ByteArray
    ) : OutputStream() {
        private val buffer = ByteArray(CHUNK_SIZE)
        private var pos = 0
        private var chunkCounter = 0
        private var closed = false

        override fun write(b: Int) {
            if (pos == buffer.size) flushChunk(isLast = false)
            buffer[pos++] = b.toByte()
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            var remaining = len
            var offset = off
            while (remaining > 0) {
                if (pos == buffer.size) flushChunk(isLast = false)
                val copy = minOf(remaining, buffer.size - pos)
                System.arraycopy(b, offset, buffer, pos, copy)
                pos += copy
                offset += copy
                remaining -= copy
            }
        }

        override fun close() {
            if (closed) return
            closed = true
            flushChunk(isLast = true)
            buffer.fill(0)
            out.flush()
            out.close()
        }

        private fun flushChunk(isLast: Boolean) {
            val plain = buffer.copyOfRange(0, pos)
            pos = 0
            val nonce = deriveChunkNonce(baseNonce, chunkCounter, isLast)
            val aad = headerAad + CryptoPrimitives.intToBigEndian(chunkCounter) + byteArrayOf(if (isLast) 1 else 0)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, nonce))
            cipher.updateAAD(aad)
            val ct = cipher.doFinal(plain)
            plain.fill(0)
            val dos = DataOutputStream(out)
            dos.writeByte(if (isLast) 1 else 0)
            dos.writeInt(ct.size)
            dos.write(ct)
            chunkCounter++
        }
    }

    private class ChunkedAeadInputStream(
        private val input: DataInputStream,
        private val keyBytes: ByteArray,
        private val baseNonce: ByteArray,
        private val headerAad: ByteArray
    ) : InputStream() {
        private var currentChunk = ByteArray(0)
        private var currentPos = 0
        private var chunkCounter = 0
        private var reachedLast = false

        override fun read(): Int {
            if (!ensureAvailable()) return -1
            return currentChunk[currentPos++].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (!ensureAvailable()) return -1
            val avail = minOf(len, currentChunk.size - currentPos)
            System.arraycopy(currentChunk, currentPos, b, off, avail)
            currentPos += avail
            return avail
        }

        override fun close() {
            currentChunk.fill(0)
            input.close()
        }

        private fun ensureAvailable(): Boolean {
            while (currentPos >= currentChunk.size) {
                if (reachedLast) return false
                val flagByte = try {
                    input.readByte().toInt()
                } catch (_: EOFException) {
                    throw IllegalArgumentException("Truncated archive stream")
                }
                val isLast = flagByte == 1
                val ctLen = input.readInt()
                if (ctLen < 16 || ctLen > CHUNK_SIZE + 1024) {
                    throw IllegalArgumentException("Corrupt archive chunk size")
                }
                val ct = ByteArray(ctLen)
                input.readFully(ct)
                val nonce = deriveChunkNonce(baseNonce, chunkCounter, isLast)
                val aad = headerAad + CryptoPrimitives.intToBigEndian(chunkCounter) + byteArrayOf(if (isLast) 1 else 0)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, nonce))
                cipher.updateAAD(aad)
                currentChunk.fill(0)
                currentChunk = cipher.doFinal(ct)
                currentPos = 0
                chunkCounter++
                if (isLast) reachedLast = true
            }
            return true
        }
    }
}

private fun deriveChunkNonce(baseNonce: ByteArray, counter: Int, isLast: Boolean): ByteArray {
    val nonce = baseNonce.copyOf()
    val cBytes = CryptoPrimitives.intToBigEndian(counter)
    for (i in 0 until 4) {
        nonce[7 + i] = (nonce[7 + i].toInt() xor cBytes[i].toInt()).toByte()
    }
    if (isLast) nonce[11] = (nonce[11].toInt() xor 0x01).toByte()
    return nonce
}
