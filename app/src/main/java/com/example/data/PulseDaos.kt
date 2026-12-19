package com.example.data

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface PulseEntryDao {

    @Query(
        """
        SELECT e.id, e.timestampMillis, e.durationMinutes, e.intensityScore,
               e.moodRating, e.energyLevel, e.contextType,
               (LENGTH(e.notes) > 0) AS hasNotes,
               (SELECT COUNT(*) FROM photo_attachments pc WHERE pc.entryId = e.id) AS photoCount,
               p.id AS firstThumbId,
               p.entryId AS firstThumbEntryId,
               p.encryptedThumbName AS firstThumbFile,
               p.wrappedDataKey AS firstThumbWrappedKey,
               s.controlScore AS edgeControlScore,
               s.edgeCount AS edgeCount
        FROM pulse_entries e
        LEFT JOIN photo_attachments p ON p.id = (
            SELECT p2.id FROM photo_attachments p2 WHERE p2.entryId = e.id ORDER BY p2.createdAt ASC LIMIT 1
        )
        LEFT JOIN edge_sessions s ON s.id = (
            SELECT s2.id FROM edge_sessions s2 WHERE s2.entryId = e.id LIMIT 1
        )
        WHERE (:includeEdge = 1 OR e.contextType != 'EDGE_SESSION')
          AND (:contextFilter IS NULL OR e.contextType = :contextFilter)
          AND (:tagId IS NULL OR EXISTS (SELECT 1 FROM entry_tags et WHERE et.entryId = e.id AND et.tagId = :tagId))
          AND (:searchQuery = '' OR e.notes LIKE '%' || :searchQuery || '%')
        ORDER BY e.timestampMillis DESC
        """
    )
    fun pagedSummaries(
        includeEdge: Int,
        contextFilter: String?,
        tagId: String?,
        searchQuery: String
    ): PagingSource<Int, EntrySummaryProjection>

    @Transaction
    @Query("SELECT * FROM pulse_entries WHERE id = :id LIMIT 1")
    fun observeEntryDetails(id: String): Flow<EntryWithDetails?>

    @Transaction
    @Query("SELECT * FROM pulse_entries WHERE id = :id LIMIT 1")
    suspend fun getEntryDetailsOnce(id: String): EntryWithDetails?

    @Transaction
    @Query("SELECT * FROM pulse_entries WHERE contextType != 'EDGE_SESSION' ORDER BY timestampMillis DESC LIMIT 1")
    suspend fun getLatestManualEntryDetails(): EntryWithDetails?

    @Query("SELECT * FROM pulse_entries ORDER BY timestampMillis DESC")
    suspend fun getAllEntriesOnce(): List<PulseEntryEntity>

    @Query("SELECT * FROM pulse_entries WHERE id = :id LIMIT 1")
    suspend fun getEntryById(id: String): PulseEntryEntity?

    @Query("SELECT * FROM pulse_entries WHERE timestampMillis >= :sinceMillis ORDER BY timestampMillis DESC")
    fun observeRecentEntries(sinceMillis: Long): Flow<List<PulseEntryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertEntry(entry: PulseEntryEntity)

    @Query("DELETE FROM pulse_entries WHERE id = :id")
    suspend fun deleteEntryById(id: String)

    @Query("SELECT * FROM tags ORDER BY isBuiltIn DESC, name ASC")
    fun observeAllTags(): Flow<List<TagEntity>>

    @Query("SELECT * FROM tags")
    suspend fun getAllTagsOnce(): List<TagEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTags(tags: List<TagEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEntryTagRefs(refs: List<EntryTagCrossRef>)

    @Query("DELETE FROM entry_tags WHERE entryId = :entryId")
    suspend fun deleteTagsForEntry(entryId: String)

    @Query("SELECT * FROM entry_tags")
    suspend fun getAllEntryTagRefsOnce(): List<EntryTagCrossRef>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPhotos(photos: List<PhotoAttachmentEntity>)

    @Query("SELECT * FROM photo_attachments WHERE entryId = :entryId")
    suspend fun getPhotosForEntry(entryId: String): List<PhotoAttachmentEntity>

    @Query("SELECT * FROM photo_attachments")
    suspend fun getAllPhotosOnce(): List<PhotoAttachmentEntity>

    @Query("DELETE FROM photo_attachments WHERE id = :photoId")
    suspend fun deletePhotoById(photoId: String)

    @Query("DELETE FROM photo_attachments WHERE entryId = :entryId")
    suspend fun deletePhotosForEntry(entryId: String)
}

@Dao
interface EdgeDao {
    @Query("SELECT * FROM edge_sessions WHERE isCheckpointedActive = 1 LIMIT 1")
    suspend fun getCheckpointedActiveSession(): EdgeSessionEntity?

    @Query("SELECT * FROM edge_sessions WHERE isCheckpointedActive = 1 LIMIT 1")
    fun observeCheckpointedActiveSession(): Flow<EdgeSessionEntity?>

    @Query("SELECT * FROM edge_sessions WHERE isCheckpointedActive = 0 ORDER BY startedAt DESC LIMIT :limit")
    fun observeRecentCompletedSessions(limit: Int): Flow<List<EdgeSessionEntity>>

    /**
     * Sessions grouped by local hour of day, aggregated in SQLite so Insights never loads the
     * session list itself (at most 24 small rows come back).
     */
    @Query(
        "SELECT CAST(strftime('%H', startedAt / 1000, 'unixepoch', 'localtime') AS INTEGER) AS hour, " +
            "COUNT(*) AS sessionCount, AVG(controlScore) AS avgControlScore " +
            "FROM edge_sessions WHERE isCheckpointedActive = 0 GROUP BY hour"
    )
    fun observeHourOfDayStats(): Flow<List<HourOfDayStat>>

    @Query("SELECT * FROM edge_sessions WHERE isCheckpointedActive = 0 ORDER BY startedAt DESC LIMIT :limit")
    suspend fun getRecentCompletedSessions(limit: Int): List<EdgeSessionEntity>

    @Query("SELECT * FROM edge_sessions WHERE id = :id LIMIT 1")
    suspend fun getSessionById(id: String): EdgeSessionEntity?

    @Query("SELECT * FROM edge_sessions WHERE entryId = :entryId LIMIT 1")
    suspend fun getSessionByEntryId(entryId: String): EdgeSessionEntity?

    @Query("SELECT * FROM edge_sessions")
    suspend fun getAllSessionsOnce(): List<EdgeSessionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSession(session: EdgeSessionEntity)

    @Query("DELETE FROM edge_sessions WHERE id = :id")
    suspend fun deleteSession(id: String)

    @Query("SELECT * FROM edge_sessions WHERE entryId = :entryId")
    suspend fun getSessionsForEntry(entryId: String): List<EdgeSessionEntity>

    @Query("DELETE FROM edge_sessions WHERE entryId = :entryId")
    suspend fun deleteSessionsForEntry(entryId: String)

    @Query("SELECT COUNT(*) FROM edge_sessions WHERE isCheckpointedActive = 0 AND controlScore >= :minScore")
    suspend fun countCompletedSessionsWithControlAtLeast(minScore: Int): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEvents(events: List<EdgeEventEntity>)

    @Query("SELECT * FROM edge_events WHERE sessionId = :sessionId ORDER BY elapsedMillis ASC, id ASC")
    suspend fun getEventsForSession(sessionId: String): List<EdgeEventEntity>

    @Query("SELECT * FROM edge_events")
    suspend fun getAllEventsOnce(): List<EdgeEventEntity>

    @Query("DELETE FROM edge_events WHERE sessionId = :sessionId")
    suspend fun deleteEventsForSession(sessionId: String)

    @Query("SELECT * FROM challenge_cards ORDER BY isBuiltIn DESC, title ASC")
    fun observeCards(): Flow<List<ChallengeCardEntity>>

    @Query("SELECT * FROM challenge_cards WHERE isEnabled = 1")
    suspend fun getEnabledCardsOnce(): List<ChallengeCardEntity>

    @Query("SELECT * FROM challenge_cards")
    suspend fun getAllCardsOnce(): List<ChallengeCardEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCard(card: ChallengeCardEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCards(cards: List<ChallengeCardEntity>)

    @Query("DELETE FROM challenge_cards WHERE id = :id")
    suspend fun deleteCard(id: String)

    @Query("SELECT * FROM program_progress ORDER BY levelOrder ASC")
    fun observePrograms(): Flow<List<ProgramProgressEntity>>

    @Query("SELECT * FROM program_progress ORDER BY levelOrder ASC")
    suspend fun getAllProgramsOnce(): List<ProgramProgressEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPrograms(items: List<ProgramProgressEntity>)

    @Query("SELECT * FROM achievements ORDER BY unlockedAt DESC, title ASC")
    fun observeAchievements(): Flow<List<AchievementEntity>>

    @Query("SELECT * FROM achievements")
    suspend fun getAllAchievementsOnce(): List<AchievementEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAchievements(items: List<AchievementEntity>)

    @Query("SELECT * FROM routine_templates ORDER BY isPinned DESC, isFavorite DESC, createdAt DESC")
    fun observeRoutines(): Flow<List<RoutineTemplateEntity>>

    @Query("SELECT * FROM routine_templates WHERE isPinned = 1 ORDER BY createdAt DESC LIMIT 3")
    fun observePinnedRoutines(): Flow<List<RoutineTemplateEntity>>

    @Query("SELECT * FROM routine_templates")
    suspend fun getAllRoutinesOnce(): List<RoutineTemplateEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRoutine(template: RoutineTemplateEntity)

    @Query("DELETE FROM routine_templates WHERE id = :id")
    suspend fun deleteRoutine(id: String)

    @Query("SELECT * FROM coach_model WHERE id = 1")
    fun observeCoachModel(): Flow<CoachModelEntity?>

    @Query("SELECT * FROM coach_model WHERE id = 1")
    suspend fun getCoachModelOnce(): CoachModelEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCoachModel(model: CoachModelEntity)

    @Query("SELECT * FROM challenges ORDER BY startedAt DESC")
    fun observeChallenges(): Flow<List<ChallengeEntity>>

    @Query("SELECT * FROM challenges WHERE status = 'ACTIVE' LIMIT 1")
    fun observeActiveChallenge(): Flow<ChallengeEntity?>

    @Query("SELECT * FROM challenges WHERE status = 'ACTIVE' LIMIT 1")
    suspend fun getActiveChallengeOnce(): ChallengeEntity?

    @Query("SELECT * FROM challenges")
    suspend fun getAllChallengesOnce(): List<ChallengeEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertChallenge(challenge: ChallengeEntity)

    @Query("SELECT * FROM quests WHERE weekKey = :weekKey")
    fun observeQuestsForWeek(weekKey: String): Flow<List<QuestEntity>>

    @Query("SELECT * FROM quests")
    suspend fun getAllQuestsOnce(): List<QuestEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertQuests(quests: List<QuestEntity>)

    @Query("SELECT * FROM kegel_sessions ORDER BY startedAt DESC")
    fun observeKegelSessions(): Flow<List<KegelSessionEntity>>

    @Query("SELECT * FROM kegel_sessions")
    suspend fun getAllKegelSessionsOnce(): List<KegelSessionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertKegelSession(session: KegelSessionEntity)
}

@Dao
interface SettingsAndRollupDao {
    @Query("SELECT * FROM vault_feature_settings WHERE id = 1")
    fun observeSettings(): Flow<VaultFeatureSettingsEntity?>

    @Query("SELECT * FROM vault_feature_settings WHERE id = 1")
    suspend fun getSettingsOnce(): VaultFeatureSettingsEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSettings(settings: VaultFeatureSettingsEntity)

    @Query("SELECT * FROM daily_rollups ORDER BY dayKey DESC")
    fun observeDailyRollups(): Flow<List<DailyRollupEntity>>

    @Query("SELECT * FROM daily_rollups WHERE dayKey = :dayKey LIMIT 1")
    suspend fun getDailyRollup(dayKey: String): DailyRollupEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDailyRollup(rollup: DailyRollupEntity)

    @Query("SELECT * FROM weekly_rollups ORDER BY weekKey ASC")
    fun observeWeeklyRollups(): Flow<List<WeeklyRollupEntity>>

    @Query("SELECT * FROM weekly_rollups WHERE weekKey = :weekKey LIMIT 1")
    suspend fun getWeeklyRollup(weekKey: String): WeeklyRollupEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertWeeklyRollup(rollup: WeeklyRollupEntity)

    @Query("SELECT * FROM timing_histogram_bins ORDER BY binIndex ASC")
    fun observeHistogramBins(): Flow<List<TimingHistogramBinEntity>>

    @Query("SELECT * FROM timing_histogram_bins WHERE binIndex = :idx LIMIT 1")
    suspend fun getHistogramBin(idx: Int): TimingHistogramBinEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertHistogramBins(bins: List<TimingHistogramBinEntity>)

    @Query("SELECT * FROM technique_stats ORDER BY sessionCount DESC")
    fun observeTechniqueStats(): Flow<List<TechniqueStatsEntity>>

    @Query("SELECT * FROM technique_stats WHERE key = :key LIMIT 1")
    suspend fun getTechniqueStat(key: String): TechniqueStatsEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTechniqueStat(stat: TechniqueStatsEntity)

    @Query("DELETE FROM daily_rollups")
    suspend fun clearDailyRollups()

    @Query("DELETE FROM weekly_rollups")
    suspend fun clearWeeklyRollups()

    @Query("DELETE FROM timing_histogram_bins")
    suspend fun clearHistogramBins()

    @Query("DELETE FROM technique_stats")
    suspend fun clearTechniqueStats()
}
