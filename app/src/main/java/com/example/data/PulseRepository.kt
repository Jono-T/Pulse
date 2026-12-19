package com.example.data

import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.room.withTransaction
import com.example.engine.AdaptiveCoachEngine
import com.example.engine.CoachSnapshot
import com.example.engine.LoggedEdgeEvent
import com.example.engine.SessionCheckpoint
import com.example.engine.SessionLiveState
import com.example.media.PhotoVaultManager
import com.example.security.Argon2Kdf
import com.example.security.CryptoPrimitives
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

class PulseRepository(
    val dbManager: PulseDatabaseManager,
    val photoVault: PhotoVaultManager
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun ensureSeeded(): PulseDatabase {
        val db = dbManager.getOrOpenDatabase()
        if (dbManager.seededForCurrentOpen) return db
        val entryDao = db.entryDao()
        val edgeDao = db.edgeDao()
        val settingsDao = db.settingsAndRollupDao()

        if (entryDao.getAllTagsOnce().isEmpty()) {
            entryDao.upsertTags(SeedData.starterTags)
        }
        if (edgeDao.getAllCardsOnce().isEmpty()) {
            edgeDao.upsertCards(SeedData.builtInCards)
        }
        if (edgeDao.getAllProgramsOnce().isEmpty()) {
            edgeDao.upsertPrograms(SeedData.starterPrograms)
        }
        if (edgeDao.getAllAchievementsOnce().isEmpty()) {
            edgeDao.upsertAchievements(SeedData.starterAchievements)
        }
        if (edgeDao.getAllRoutinesOnce().isEmpty()) {
            SeedData.starterRoutines().forEach { edgeDao.upsertRoutine(it) }
        }
        if (settingsDao.getSettingsOnce() == null) {
            settingsDao.upsertSettings(VaultFeatureSettingsEntity())
        }
        if (settingsDao.getHistogramBin(0) == null) {
            settingsDao.upsertHistogramBins(SeedData.starterHistogramBins)
        }
        val wk = SeedData.currentWeekKey()
        val allQuests = edgeDao.getAllQuestsOnce()
        if (allQuests.none { it.weekKey == wk }) {
            edgeDao.upsertQuests(SeedData.starterQuests(wk))
        }
        dbManager.markSeeded()
        return db
    }

    fun pagedEntries(
        includeEdge: Boolean,
        contextFilter: String?,
        tagId: String?,
        searchQuery: String
    ): Flow<PagingData<EntrySummaryProjection>> = flow {
        val db = ensureSeeded()
        emitAll(
            Pager(PagingConfig(pageSize = 25, enablePlaceholders = false)) {
                db.entryDao().pagedSummaries(
                    includeEdge = if (includeEdge) 1 else 0,
                    contextFilter = contextFilter,
                    tagId = tagId,
                    searchQuery = searchQuery
                )
            }.flow
        )
    }

    suspend fun saveEntryWithTagsAndPhotos(
        entry: PulseEntryEntity,
        tagIds: List<String>,
        newPhotos: List<PhotoAttachmentEntity>,
        removedPhotos: List<PhotoAttachmentEntity>
    ) {
        val db = ensureSeeded()
        val dao = db.entryDao()
        db.withTransaction {
            val previous = dao.getEntryById(entry.id)
            dao.upsertEntry(entry)
            dao.deleteTagsForEntry(entry.id)
            if (tagIds.isNotEmpty()) {
                dao.insertEntryTagRefs(tagIds.map { EntryTagCrossRef(entry.id, it) })
            }
            if (newPhotos.isNotEmpty()) {
                dao.insertPhotos(newPhotos)
            }
            removedPhotos.forEach { dao.deletePhotoById(it.id) }

            // Keep the daily rollup exact when an entry is created, re-dated or re-classified.
            val rollupDao = db.settingsAndRollupDao()
            RollupMath.entryCountDeltas(previous?.rollupKey(), entry.rollupKey()).forEach { (dayKey, delta) ->
                val updated = applyEntryDelta(rollupDao.getDailyRollup(dayKey), dayKey, delta)
                if (updated != null) rollupDao.upsertDailyRollup(updated)
            }
        }
        removedPhotos.forEach { photoVault.deleteEncryptedFiles(it) }
        if (removedPhotos.isNotEmpty()) dbManager.checkpointWalTruncate()
    }

    /**
     * Deletes an entry and crypto-shreds its photos: the per-photo data keys live only in the
     * deleted rows, so the encrypted files become unrecoverable even before they're unlinked.
     * Edge sessions/events linked to the entry go too, and rollups are corrected.
     */
    suspend fun deleteEntryAndCryptoShredPhotos(entryId: String) {
        val db = ensureSeeded()
        val dao = db.entryDao()
        val edgeDao = db.edgeDao()
        val photos = dao.getPhotosForEntry(entryId)
        var removedEdgeSession = false
        db.withTransaction {
            val entry = dao.getEntryById(entryId)
            val sessions = edgeDao.getSessionsForEntry(entryId)
            sessions.forEach { edgeDao.deleteEventsForSession(it.id) }
            edgeDao.deleteSessionsForEntry(entryId)
            removedEdgeSession = sessions.any { !it.isCheckpointedActive }
            dao.deletePhotosForEntry(entryId)
            dao.deleteTagsForEntry(entryId)
            dao.deleteEntryById(entryId)

            val key = entry?.rollupKey()
            if (key != null) {
                val rollupDao = db.settingsAndRollupDao()
                val updated = applyEntryDelta(rollupDao.getDailyRollup(key), key, -1)
                if (updated != null) rollupDao.upsertDailyRollup(updated)
            }
        }
        photos.forEach { photoVault.deleteEncryptedFiles(it) }
        // Session rollups (averages, histogram, technique stats) can't be un-averaged exactly;
        // deleting a session is rare, so rebuild them from source in that case only.
        if (removedEdgeSession) rebuildRollupsAndCoach()
        dbManager.checkpointWalTruncate()
    }

    private fun applyEntryDelta(previous: DailyRollupEntity?, dayKey: String, delta: Int): DailyRollupEntity? {
        val count = RollupMath.nextEntryCount(previous?.entryCount, delta) ?: return null
        return previous?.copy(entryCount = count) ?: DailyRollupEntity(dayKey, count, 0, 0, 0, 0f, 0)
    }

    /** Day bucket a plain journal entry counts toward, or null for Edge-session entries. */
    private fun PulseEntryEntity.rollupKey(): String? =
        if (contextType == "EDGE_SESSION") null else SeedData.currentDayKey(timestampMillis)

    /** Most recent hand-logged entry (Edge sessions excluded), used by "Same as last time". */
    suspend fun getLatestManualEntry(): EntryWithDetails? =
        ensureSeeded().entryDao().getLatestManualEntryDetails()

    suspend fun createCustomTag(name: String, colorHex: String = "#2DD4BF"): TagEntity {
        val db = ensureSeeded()
        val tag = TagEntity(
            id = "tag_${UUID.randomUUID()}",
            name = name.trim(),
            colorHex = colorHex,
            isBuiltIn = false
        )
        db.entryDao().upsertTags(listOf(tag))
        return tag
    }

    suspend fun flushCheckpointAndEvents(
        checkpoint: SessionCheckpoint,
        newEvents: List<LoggedEdgeEvent>
    ) {
        val db = ensureSeeded()
        val edgeDao = db.edgeDao()
        db.withTransaction {
            val sessionEntity = EdgeSessionEntity(
                id = checkpoint.sessionId,
                entryId = checkpoint.entryId,
                mode = checkpoint.mode,
                protocolType = checkpoint.protocolType,
                tempoPattern = checkpoint.tempoPattern,
                programLevelId = checkpoint.programLevelId,
                routineTemplateId = checkpoint.routineTemplateId,
                startedAt = checkpoint.startedAtWallMillis,
                endedAt = System.currentTimeMillis(),
                edgeCount = checkpoint.edgeCount,
                closeCallCount = checkpoint.closeCallCount,
                avgTimeToEdgeSec = 0,
                avgRecoverySec = 0,
                controlScore = 0,
                finishOutcome = checkpoint.finishOutcome ?: "NOT_USED",
                oddsAtStart = checkpoint.finishOddsPercent,
                oddsHidden = checkpoint.oddsHidden,
                focusScore = null,
                distractionLevel = null,
                techniqueLabel = null,
                coachTakeaway = null,
                isCheckpointedActive = true,
                checkpointJson = json.encodeToString(checkpoint)
            )
            edgeDao.upsertSession(sessionEntity)
            if (newEvents.isNotEmpty()) {
                edgeDao.insertEvents(
                    newEvents.map {
                        EdgeEventEntity(
                            sessionId = checkpoint.sessionId,
                            type = it.type,
                            elapsedMillis = it.elapsedMillis,
                            arousalLevel = it.arousalLevel,
                            payload = it.payload
                        )
                    }
                )
            }
        }
    }

    suspend fun finalizeEdgeSession(
        liveState: SessionLiveState,
        remainingEvents: List<LoggedEdgeEvent>,
        startedAtWallMillis: Long,
        programLevelId: String?,
        routineTemplateId: String?,
        focusScore: Int?,
        distractionLevel: Int?,
        techniqueLabel: String?,
        notes: String
    ) {
        val db = ensureSeeded()
        val summary = liveState.summary ?: return
        val now = System.currentTimeMillis()
        val entryDao = db.entryDao()
        val edgeDao = db.edgeDao()
        val rollupDao = db.settingsAndRollupDao()

        db.withTransaction {
            if (remainingEvents.isNotEmpty()) {
                edgeDao.insertEvents(
                    remainingEvents.map {
                        EdgeEventEntity(
                            sessionId = liveState.sessionId,
                            type = it.type,
                            elapsedMillis = it.elapsedMillis,
                            arousalLevel = it.arousalLevel,
                            payload = it.payload
                        )
                    }
                )
            }

            val autoEntry = PulseEntryEntity(
                id = liveState.entryId,
                timestampMillis = startedAtWallMillis,
                durationMinutes = (summary.totalDurationSec / 60).coerceAtLeast(1),
                intensityScore = ((summary.controlScore / 20).coerceIn(1, 5)),
                moodRating = focusScore ?: 4,
                energyLevel = 4,
                contextType = "EDGE_SESSION",
                notes = notes.ifBlank {
                    if (liveState.finishOutcome == com.example.engine.FinishOutcome.ORGASM) {
                        "Orgasm Mode: finished after ${summary.edgeCount} edges."
                    } else {
                        "Edge Mode (${liveState.mode.label}): ${summary.edgeCount} edges, ${summary.closeCallCount} close calls, Control ${summary.controlScore}/100."
                    }
                },
                createdAt = now,
                updatedAt = now
            )
            entryDao.upsertEntry(autoEntry)

            val session = EdgeSessionEntity(
                id = liveState.sessionId,
                entryId = liveState.entryId,
                mode = liveState.mode.name,
                protocolType = liveState.protocolType?.name,
                tempoPattern = liveState.tempoPattern.name,
                programLevelId = programLevelId,
                routineTemplateId = routineTemplateId,
                startedAt = startedAtWallMillis,
                endedAt = now,
                edgeCount = summary.edgeCount,
                closeCallCount = summary.closeCallCount,
                avgTimeToEdgeSec = summary.avgTimeToEdgeSec,
                avgRecoverySec = summary.avgRecoverySec,
                controlScore = summary.controlScore,
                finishOutcome = (liveState.finishOutcome ?: com.example.engine.FinishOutcome.NOT_USED).name,
                oddsAtStart = liveState.finishOddsPercent,
                oddsHidden = liveState.oddsHidden,
                focusScore = focusScore,
                distractionLevel = distractionLevel,
                techniqueLabel = techniqueLabel,
                coachTakeaway = liveState.coachTakeaway,
                isCheckpointedActive = false,
                checkpointJson = null
            )
            edgeDao.upsertSession(session)

            // Update CoachModel from last 15 completed sessions
            val recent = edgeDao.getRecentCompletedSessions(15)
            val updatedCoach = AdaptiveCoachEngine.updateModel(
                recentTimeToEdgeSec = recent.map { it.avgTimeToEdgeSec },
                recentRecoverySec = recent.map { it.avgRecoverySec },
                recentControlScores = recent.map { it.controlScore }
            )
            edgeDao.upsertCoachModel(
                CoachModelEntity(
                    id = 1,
                    medianTimeToEdgeSec = updatedCoach.medianTimeToEdgeSec,
                    medianRecoverySec = updatedCoach.medianRecoverySec,
                    spreadTimeToEdgeSec = updatedCoach.spreadTimeToEdgeSec,
                    sampleCount = updatedCoach.sampleCount,
                    suggestedBuildSec = updatedCoach.suggestedBuildSec,
                    updatedAt = now
                )
            )

            // Incremental Insights Rollups
            val dayKey = SeedData.currentDayKey(startedAtWallMillis)
            val prevDaily = rollupDao.getDailyRollup(dayKey)
            val newDaily = if (prevDaily == null) {
                DailyRollupEntity(dayKey, 1, 1, summary.edgeCount, summary.closeCallCount, summary.controlScore.toFloat(), 0)
            } else {
                val n = prevDaily.edgeSessionCount + 1
                val avg = ((prevDaily.avgControlScore * prevDaily.edgeSessionCount) + summary.controlScore) / n
                prevDaily.copy(
                    entryCount = prevDaily.entryCount + 1,
                    edgeSessionCount = n,
                    totalEdges = prevDaily.totalEdges + summary.edgeCount,
                    totalCloseCalls = prevDaily.totalCloseCalls + summary.closeCallCount,
                    avgControlScore = avg
                )
            }
            rollupDao.upsertDailyRollup(newDaily)

            val weekKey = SeedData.currentWeekKey(startedAtWallMillis)
            val prevWeekly = rollupDao.getWeeklyRollup(weekKey)
            val outcomeName = session.finishOutcome
            val newWeekly = if (prevWeekly == null) {
                WeeklyRollupEntity(
                    weekKey = weekKey,
                    sessionCount = 1,
                    avgControlScore = summary.controlScore.toFloat(),
                    avgTimeToEdgeSec = summary.avgTimeToEdgeSec,
                    avgRecoverySec = summary.avgRecoverySec,
                    allowedCount = if (outcomeName == "ALLOWED") 1 else 0,
                    deniedCount = if (outcomeName == "DENIED") 1 else 0,
                    lostCount = if (outcomeName == "LOST_CONTROL") 1 else 0
                )
            } else {
                val n = prevWeekly.sessionCount + 1
                WeeklyRollupEntity(
                    weekKey = weekKey,
                    sessionCount = n,
                    avgControlScore = ((prevWeekly.avgControlScore * prevWeekly.sessionCount) + summary.controlScore) / n,
                    avgTimeToEdgeSec = ((prevWeekly.avgTimeToEdgeSec * prevWeekly.sessionCount) + summary.avgTimeToEdgeSec) / n,
                    avgRecoverySec = ((prevWeekly.avgRecoverySec * prevWeekly.sessionCount) + summary.avgRecoverySec) / n,
                    allowedCount = prevWeekly.allowedCount + if (outcomeName == "ALLOWED") 1 else 0,
                    deniedCount = prevWeekly.deniedCount + if (outcomeName == "DENIED") 1 else 0,
                    lostCount = prevWeekly.lostCount + if (outcomeName == "LOST_CONTROL") 1 else 0
                )
            }
            rollupDao.upsertWeeklyRollup(newWeekly)

            // Histogram Bin for avgTimeToEdgeSec
            if (summary.avgTimeToEdgeSec > 0) {
                val binIdx = when {
                    summary.avgTimeToEdgeSec < 120 -> 0
                    summary.avgTimeToEdgeSec < 240 -> 1
                    summary.avgTimeToEdgeSec < 360 -> 2
                    summary.avgTimeToEdgeSec < 480 -> 3
                    summary.avgTimeToEdgeSec < 600 -> 4
                    summary.avgTimeToEdgeSec < 900 -> 5
                    summary.avgTimeToEdgeSec < 1200 -> 6
                    else -> 7
                }
                val bin = rollupDao.getHistogramBin(binIdx)
                if (bin != null) {
                    rollupDao.upsertHistogramBins(listOf(bin.copy(count = bin.count + 1)))
                }
            }

            // Technique & Tempo effectiveness rollups
            val techKey = liveState.protocolType?.let { "PROTOCOL:${it.name}" } ?: "TEMPO:${liveState.tempoPattern.name}"
            val techLabel = liveState.protocolType?.label ?: liveState.tempoPattern.label
            val prevTech = rollupDao.getTechniqueStat(techKey)
            val updatedTech = if (prevTech == null) {
                TechniqueStatsEntity(techKey, techLabel, 1, summary.controlScore.toFloat())
            } else {
                prevTech.copy(
                    sessionCount = prevTech.sessionCount + 1,
                    avgControlScore = RollupMath.runningMean(prevTech.avgControlScore, prevTech.sessionCount, summary.controlScore.toFloat())
                )
            }
            rollupDao.upsertTechniqueStat(updatedTech)

            // Program Progression Check
            if (programLevelId != null) {
                val progs = edgeDao.getAllProgramsOnce()
                val current = progs.firstOrNull { it.levelId == programLevelId }
                if (current != null && !current.isCompleted) {
                    val met = summary.edgeCount >= current.targetEdges &&
                        (summary.totalDurationSec / 60) >= (current.targetDurationMin / 2) &&
                        (summary.avgRecoverySec == 0 || summary.avgRecoverySec <= current.maxRecoverySec)
                    if (met) {
                        val updatedList = progs.map { p ->
                            when {
                                p.levelId == current.levelId -> p.copy(isCompleted = true, completedAt = now)
                                p.levelOrder == current.levelOrder + 1 -> p.copy(isUnlocked = true, unlockedAt = p.unlockedAt ?: now)
                                else -> p
                            }
                        }
                        edgeDao.upsertPrograms(updatedList)
                        unlockAchievement(edgeDao, "ach_first_program", now)
                    }
                }
            }

            // Achievements & Quests
            unlockAchievement(edgeDao, "ach_first_session", now)
            val highControlCount = edgeDao.countCompletedSessionsWithControlAtLeast(80)
            if (highControlCount >= 10) unlockAchievement(edgeDao, "ach_perfect_hold_10", now)

            val quests = edgeDao.getAllQuestsOnce().filter { it.weekKey == weekKey && it.completedAt == null }
            val updatedQuests = quests.mapNotNull { q ->
                val inc = QuestRules.sessionIncrement(q.goalType, liveState.mode.name, summary.closeCallCount)
                val (updated, justDone) = QuestRules.advance(q, inc, now)
                if (justDone && q.rewardBadgeId != null) unlockAchievement(edgeDao, q.rewardBadgeId, now)
                updated.takeIf { it != q }
            }
            if (updatedQuests.isNotEmpty()) edgeDao.upsertQuests(updatedQuests)

            // Multi-day Challenge Progress (a session after the last day expires it instead)
            val activeChallenge = edgeDao.getActiveChallengeOnce()
            if (activeChallenge != null) {
                edgeDao.upsertChallenge(ChallengeRules.applyCompletedSession(activeChallenge, now, outcomeName))
            }
        }
    }

    suspend fun recordKegelSession(routineName: String, durationSec: Int, completedReps: Int) {
        val db = ensureSeeded()
        val now = System.currentTimeMillis()
        val edgeDao = db.edgeDao()
        val rollupDao = db.settingsAndRollupDao()
        db.withTransaction {
            edgeDao.insertKegelSession(
                KegelSessionEntity(UUID.randomUUID().toString(), routineName, now, durationSec, completedReps)
            )
            val dayKey = SeedData.currentDayKey(now)
            val prevDaily = rollupDao.getDailyRollup(dayKey)
            val kegelsAlreadyToday = prevDaily?.kegelCount ?: 0
            rollupDao.upsertDailyRollup(
                prevDaily?.copy(kegelCount = prevDaily.kegelCount + 1)
                    ?: DailyRollupEntity(dayKey, 0, 0, 0, 0, 0f, 1)
            )
            val weekKey = SeedData.currentWeekKey(now)
            val quests = edgeDao.getAllQuestsOnce().filter { it.weekKey == weekKey && it.completedAt == null }
            val updated = quests.mapNotNull { q ->
                val (next, justDone) = QuestRules.advance(q, QuestRules.kegelIncrement(q.goalType, kegelsAlreadyToday), now)
                if (justDone && q.rewardBadgeId != null) unlockAchievement(edgeDao, q.rewardBadgeId, now)
                next.takeIf { it != q }
            }
            if (updated.isNotEmpty()) edgeDao.upsertQuests(updated)
        }
    }

    private suspend fun unlockAchievement(edgeDao: EdgeDao, id: String, now: Long) {
        val list = edgeDao.getAllAchievementsOnce()
        val item = list.firstOrNull { it.id == id }
        if (item != null && item.unlockedAt == null) {
            edgeDao.upsertAchievements(listOf(item.copy(unlockedAt = now)))
        }
    }

    suspend fun getCoachSnapshot(): CoachSnapshot? {
        val db = ensureSeeded()
        val c = db.edgeDao().getCoachModelOnce() ?: return null
        return CoachSnapshot(c.medianTimeToEdgeSec, c.medianRecoverySec, c.spreadTimeToEdgeSec, c.sampleCount, c.suggestedBuildSec)
    }

    /**
     * The ACTIVE challenge a new session should follow, after expiring it if its last day
     * has passed. Null when no challenge is running.
     */
    suspend fun activeChallengeForSession(now: Long = System.currentTimeMillis()): ChallengeEntity? {
        val edgeDao = ensureSeeded().edgeDao()
        val active = edgeDao.getActiveChallengeOnce() ?: return null
        val checked = ChallengeRules.expireIfOverdue(active, now)
        if (checked != active) edgeDao.upsertChallenge(checked)
        return checked.takeIf { it.status == ChallengeRules.STATUS_ACTIVE }
    }

    /**
     * Starts a challenge. Returns an error message instead of starting when the input is
     * invalid or another challenge is still running. The Partner PIN, if set, is stored only
     * as an Argon2id hash with its own salt; hashing runs off the main thread.
     */
    suspend fun startMultiDayChallenge(
        title: String,
        description: String,
        targetDays: Int,
        targetSessions: Int,
        initialOdds: Int,
        partnerPinChars: CharArray?
    ): String? {
        val pin = partnerPinChars?.takeIf { it.isNotEmpty() }
        try {
            ChallengeRules.validateNewChallenge(title, targetDays, targetSessions, initialOdds)?.let { return it }
            if (pin != null && !PinAttemptThrottle.isValidPin(pin)) {
                return "Partner PIN must be ${PinAttemptThrottle.MIN_PIN_DIGITS}-${PinAttemptThrottle.MAX_PIN_DIGITS} digits"
            }
            if (activeChallengeForSession() != null) return "Finish or end the current challenge first"

            var saltB64: String? = null
            var hashB64: String? = null
            if (pin != null) {
                val salt = CryptoPrimitives.randomBytes(16)
                val hash = hashPartnerPin(pin, salt)
                saltB64 = android.util.Base64.encodeToString(salt, android.util.Base64.NO_WRAP)
                hashB64 = android.util.Base64.encodeToString(hash, android.util.Base64.NO_WRAP)
                hash.fill(0)
            }
            ensureSeeded().edgeDao().upsertChallenge(
                ChallengeEntity(
                    id = UUID.randomUUID().toString(),
                    title = title.trim().take(60),
                    description = description.trim().take(280),
                    rulesJson = "{\"targetDays\":$targetDays,\"targetSessions\":$targetSessions}",
                    isPartnerControlled = pin != null,
                    partnerPinSaltB64 = saltB64,
                    partnerPinHashB64 = hashB64,
                    startedAt = System.currentTimeMillis(),
                    targetDays = targetDays,
                    completedSessions = 0,
                    targetSessions = targetSessions,
                    currentOdds = initialOdds,
                    lastFinishAllowedAt = null,
                    status = ChallengeRules.STATUS_ACTIVE
                )
            )
            return null
        } finally {
            partnerPinChars?.let { CryptoPrimitives.zeroize(it) }
        }
    }

    suspend fun verifyPartnerPin(challenge: ChallengeEntity, pinChars: CharArray): Boolean {
        try {
            val saltB64 = challenge.partnerPinSaltB64 ?: return !challenge.isPartnerControlled
            val hashB64 = challenge.partnerPinHashB64 ?: return !challenge.isPartnerControlled
            val salt = android.util.Base64.decode(saltB64, android.util.Base64.NO_WRAP)
            val expected = android.util.Base64.decode(hashB64, android.util.Base64.NO_WRAP)
            val actual = hashPartnerPin(pinChars, salt)
            return try {
                CryptoPrimitives.constantTimeEquals(actual, expected)
            } finally {
                actual.fill(0)
            }
        } finally {
            CryptoPrimitives.zeroize(pinChars)
        }
    }

    /** Argon2id (t=2, m=32 MiB) on Dispatchers.Default so the UI thread never runs it. */
    private suspend fun hashPartnerPin(pin: CharArray, salt: ByteArray): ByteArray =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val pwBytes = CryptoPrimitives.charsToUtf8Bytes(pin)
            try {
                Argon2Kdf.deriveArgon2id(pwBytes, salt, 2, 32768, Argon2Kdf.recommendedParallelism())
            } finally {
                pwBytes.fill(0)
            }
        }

    suspend fun rebuildRollupsAndCoach() {
        val db = ensureSeeded()
        val entryDao = db.entryDao()
        val edgeDao = db.edgeDao()
        val rollupDao = db.settingsAndRollupDao()
        val now = System.currentTimeMillis()

        db.withTransaction {
            val entries = entryDao.getAllEntriesOnce()
            val completedSessions = edgeDao.getAllSessionsOnce().filter { !it.isCheckpointedActive }
            val kegels = edgeDao.getAllKegelSessionsOnce()

            rollupDao.clearDailyRollups()
            rollupDao.clearWeeklyRollups()
            rollupDao.clearHistogramBins()
            rollupDao.clearTechniqueStats()

            // Rebuild daily rollups
            val dailyMap = linkedMapOf<String, DailyRollupEntity>()
            for (e in entries) {
                if (e.contextType == "EDGE_SESSION") continue
                val dk = SeedData.currentDayKey(e.timestampMillis)
                val prev = dailyMap[dk]
                dailyMap[dk] = prev?.copy(entryCount = prev.entryCount + 1)
                    ?: DailyRollupEntity(dk, 1, 0, 0, 0, 0f, 0)
            }
            for (s in completedSessions) {
                val dk = SeedData.currentDayKey(s.startedAt)
                val prev = dailyMap[dk]
                dailyMap[dk] = if (prev == null) {
                    DailyRollupEntity(dk, 1, 1, s.edgeCount, s.closeCallCount, s.controlScore.toFloat(), 0)
                } else {
                    val n = prev.edgeSessionCount + 1
                    prev.copy(
                        entryCount = prev.entryCount + 1,
                        edgeSessionCount = n,
                        totalEdges = prev.totalEdges + s.edgeCount,
                        totalCloseCalls = prev.totalCloseCalls + s.closeCallCount,
                        avgControlScore = ((prev.avgControlScore * prev.edgeSessionCount) + s.controlScore) / n
                    )
                }
            }
            for (k in kegels) {
                val dk = SeedData.currentDayKey(k.startedAt)
                val prev = dailyMap[dk]
                dailyMap[dk] = prev?.copy(kegelCount = prev.kegelCount + 1)
                    ?: DailyRollupEntity(dk, 0, 0, 0, 0, 0f, 1)
            }
            dailyMap.values.forEach { rollupDao.upsertDailyRollup(it) }

            // Rebuild weekly rollups
            val weeklyMap = linkedMapOf<String, WeeklyRollupEntity>()
            for (s in completedSessions) {
                val wk = SeedData.currentWeekKey(s.startedAt)
                val prev = weeklyMap[wk]
                val out = s.finishOutcome
                weeklyMap[wk] = if (prev == null) {
                    WeeklyRollupEntity(
                        weekKey = wk,
                        sessionCount = 1,
                        avgControlScore = s.controlScore.toFloat(),
                        avgTimeToEdgeSec = s.avgTimeToEdgeSec,
                        avgRecoverySec = s.avgRecoverySec,
                        allowedCount = if (out == "ALLOWED") 1 else 0,
                        deniedCount = if (out == "DENIED") 1 else 0,
                        lostCount = if (out == "LOST_CONTROL") 1 else 0
                    )
                } else {
                    val n = prev.sessionCount + 1
                    WeeklyRollupEntity(
                        weekKey = wk,
                        sessionCount = n,
                        avgControlScore = ((prev.avgControlScore * prev.sessionCount) + s.controlScore) / n,
                        avgTimeToEdgeSec = ((prev.avgTimeToEdgeSec * prev.sessionCount) + s.avgTimeToEdgeSec) / n,
                        avgRecoverySec = ((prev.avgRecoverySec * prev.sessionCount) + s.avgRecoverySec) / n,
                        allowedCount = prev.allowedCount + if (out == "ALLOWED") 1 else 0,
                        deniedCount = prev.deniedCount + if (out == "DENIED") 1 else 0,
                        lostCount = prev.lostCount + if (out == "LOST_CONTROL") 1 else 0
                    )
                }
            }
            weeklyMap.values.forEach { rollupDao.upsertWeeklyRollup(it) }

            // Rebuild timing histogram bins
            val bins = SeedData.starterHistogramBins.map { it.copy(count = 0) }.toMutableList()
            for (s in completedSessions) {
                if (s.avgTimeToEdgeSec > 0) {
                    val idx = when {
                        s.avgTimeToEdgeSec < 120 -> 0
                        s.avgTimeToEdgeSec < 240 -> 1
                        s.avgTimeToEdgeSec < 360 -> 2
                        s.avgTimeToEdgeSec < 480 -> 3
                        s.avgTimeToEdgeSec < 600 -> 4
                        s.avgTimeToEdgeSec < 900 -> 5
                        s.avgTimeToEdgeSec < 1200 -> 6
                        else -> 7
                    }
                    bins[idx] = bins[idx].copy(count = bins[idx].count + 1)
                }
            }
            rollupDao.upsertHistogramBins(bins)

            // Rebuild technique & tempo stats
            val techMap = linkedMapOf<String, TechniqueStatsEntity>()
            for (s in completedSessions) {
                val proto = s.protocolType?.let { runCatching { com.example.engine.ProtocolType.valueOf(it) }.getOrNull() }
                val tempo = runCatching { com.example.engine.TempoPattern.valueOf(s.tempoPattern) }.getOrDefault(com.example.engine.TempoPattern.CONSTANT)
                val key = proto?.let { "PROTOCOL:${it.name}" } ?: "TEMPO:${tempo.name}"
                val label = proto?.label ?: tempo.label
                val prev = techMap[key]
                techMap[key] = if (prev == null) {
                    TechniqueStatsEntity(key, label, 1, s.controlScore.toFloat())
                } else {
                    val n = prev.sessionCount + 1
                    prev.copy(
                        sessionCount = n,
                        avgControlScore = ((prev.avgControlScore * prev.sessionCount) + s.controlScore) / n
                    )
                }
            }
            techMap.values.forEach { rollupDao.upsertTechniqueStat(it) }

            // Rebuild coach model from recent 15 sessions
            val recent = edgeDao.getRecentCompletedSessions(15)
            if (recent.isNotEmpty()) {
                val updatedCoach = AdaptiveCoachEngine.updateModel(
                    recentTimeToEdgeSec = recent.map { it.avgTimeToEdgeSec },
                    recentRecoverySec = recent.map { it.avgRecoverySec },
                    recentControlScores = recent.map { it.controlScore }
                )
                edgeDao.upsertCoachModel(
                    CoachModelEntity(
                        id = 1,
                        medianTimeToEdgeSec = updatedCoach.medianTimeToEdgeSec,
                        medianRecoverySec = updatedCoach.medianRecoverySec,
                        spreadTimeToEdgeSec = updatedCoach.spreadTimeToEdgeSec,
                        sampleCount = updatedCoach.sampleCount,
                        suggestedBuildSec = updatedCoach.suggestedBuildSec,
                        updatedAt = now
                    )
                )
            }
        }
    }
}
