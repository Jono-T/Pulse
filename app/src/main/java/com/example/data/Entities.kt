package com.example.data

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Junction
import androidx.room.PrimaryKey
import androidx.room.Relation

@Entity(
    tableName = "pulse_entries",
    indices = [Index("timestampMillis"), Index("contextType")]
)
data class PulseEntryEntity(
    @PrimaryKey val id: String,
    val timestampMillis: Long,
    val durationMinutes: Int,
    val intensityScore: Int,
    val moodRating: Int,
    val energyLevel: Int,
    val contextType: String, // SOLO, PARTNERED, EDGE_SESSION, OTHER
    val notes: String,
    val createdAt: Long,
    val updatedAt: Long
)

@Entity(tableName = "tags")
data class TagEntity(
    @PrimaryKey val id: String,
    val name: String,
    val colorHex: String,
    val isBuiltIn: Boolean
)

@Entity(
    tableName = "entry_tags",
    primaryKeys = ["entryId", "tagId"],
    indices = [Index("entryId"), Index("tagId")]
)
data class EntryTagCrossRef(
    val entryId: String,
    val tagId: String
)

@Entity(
    tableName = "photo_attachments",
    indices = [Index("entryId")]
)
data class PhotoAttachmentEntity(
    @PrimaryKey val id: String,
    val entryId: String,
    val encryptedFileName: String,
    val encryptedThumbName: String,
    val wrappedDataKey: ByteArray,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val createdAt: Long
)

@Entity(
    tableName = "edge_sessions",
    indices = [Index("entryId"), Index("startedAt")]
)
data class EdgeSessionEntity(
    @PrimaryKey val id: String,
    val entryId: String,
    val mode: String, // FREE, GUIDED, PROTOCOL, DECK, PROGRAM, CUSTOM, PARTNER
    val protocolType: String?, // START_STOP, SQUEEZE, PELVIC_FLOOR, PACED_BREATHING
    val tempoPattern: String, // CONSTANT, RAMP, WAVE, STAIRCASE, RANDOM_WALK, TEASE
    val programLevelId: String?,
    val routineTemplateId: String?,
    val startedAt: Long,
    val endedAt: Long,
    val edgeCount: Int,
    val closeCallCount: Int,
    val avgTimeToEdgeSec: Int,
    val avgRecoverySec: Int,
    val controlScore: Int,
    val finishOutcome: String, // ALLOWED, DENIED, LOST_CONTROL, NOT_USED, ORGASM
    val oddsAtStart: Int,
    val oddsHidden: Boolean,
    val focusScore: Int?,
    val distractionLevel: Int?,
    val techniqueLabel: String?,
    val coachTakeaway: String?,
    val isCheckpointedActive: Boolean,
    val checkpointJson: String?
)

@Entity(
    tableName = "edge_events",
    indices = [Index("sessionId")]
)
data class EdgeEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val sessionId: String,
    val type: String, // EDGE, CLOSE_CALL, PAUSE, RESUME, PHASE_CHANGE, CARD_DRAWN, BREATH_CYCLE, KEGEL_HOLD, AROUSAL_SAMPLE, LOST_CONTROL, ORGASM
    val elapsedMillis: Long,
    val arousalLevel: Int?,
    val payload: String?
)

@Entity(tableName = "challenge_cards")
data class ChallengeCardEntity(
    @PrimaryKey val id: String,
    val title: String,
    val instructionText: String,
    val phaseSpecJson: String,
    val isBuiltIn: Boolean,
    val isEnabled: Boolean
)

@Entity(tableName = "program_progress")
data class ProgramProgressEntity(
    @PrimaryKey val levelId: String,
    val programName: String,
    val levelOrder: Int,
    val goalSummary: String,
    val targetEdges: Int,
    val targetDurationMin: Int,
    val maxRecoverySec: Int,
    val isUnlocked: Boolean,
    val isCompleted: Boolean,
    val unlockedAt: Long?,
    val completedAt: Long?
)

@Entity(tableName = "achievements")
data class AchievementEntity(
    @PrimaryKey val id: String,
    val title: String,
    val description: String,
    val unlockedAt: Long?
)

@Entity(tableName = "routine_templates")
data class RoutineTemplateEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String,
    val blocksJson: String,
    val isPinned: Boolean,
    val isFavorite: Boolean,
    val createdAt: Long
)

@Entity(tableName = "coach_model")
data class CoachModelEntity(
    @PrimaryKey val id: Int = 1,
    val medianTimeToEdgeSec: Int,
    val medianRecoverySec: Int,
    val spreadTimeToEdgeSec: Int,
    val sampleCount: Int,
    val suggestedBuildSec: Int,
    val updatedAt: Long
)

@Entity(tableName = "challenges")
data class ChallengeEntity(
    @PrimaryKey val id: String,
    val title: String,
    val description: String,
    val rulesJson: String,
    val isPartnerControlled: Boolean,
    val partnerPinSaltB64: String?,
    val partnerPinHashB64: String?,
    val startedAt: Long,
    val targetDays: Int,
    val completedSessions: Int,
    val targetSessions: Int,
    val currentOdds: Int,
    val lastFinishAllowedAt: Long?,
    val status: String // ACTIVE, COMPLETED, ENDED_EARLY
)

@Entity(tableName = "quests")
data class QuestEntity(
    @PrimaryKey val id: String,
    val weekKey: String,
    val title: String,
    val goalType: String, // GUIDED_SESSIONS, CLOSE_CALLS, KEGEL_DAYS, FREE_SESSIONS
    val targetCount: Int,
    val progressCount: Int,
    val rewardBadgeId: String?,
    val completedAt: Long?
)

@Entity(
    tableName = "kegel_sessions",
    indices = [Index("startedAt")]
)
data class KegelSessionEntity(
    @PrimaryKey val id: String,
    val routineName: String,
    val startedAt: Long,
    val durationSec: Int,
    val completedReps: Int
)

@Entity(tableName = "vault_feature_settings")
data class VaultFeatureSettingsEntity(
    @PrimaryKey val id: Int = 1,
    val isEdgeModeHidden: Boolean = false,
    val maxSessionMinutes: Int = 60,
    val enableBreakNudges: Boolean = true,
    val enableVolumeButtonInput: Boolean = false,
    val enableApproachCue: Boolean = true,
    val enablePacedBreathingDefault: Boolean = false,
    val allowRestDaysInStreak: Boolean = true,
    val blackoutByDefault: Boolean = false
)

// Incremental precomputed Insights rollups
@Entity(tableName = "daily_rollups")
data class DailyRollupEntity(
    @PrimaryKey val dayKey: String, // YYYY-MM-DD
    val entryCount: Int,
    val edgeSessionCount: Int,
    val totalEdges: Int,
    val totalCloseCalls: Int,
    val avgControlScore: Float,
    val kegelCount: Int
)

@Entity(tableName = "weekly_rollups")
data class WeeklyRollupEntity(
    @PrimaryKey val weekKey: String, // YYYY-Www
    val sessionCount: Int,
    val avgControlScore: Float,
    val avgTimeToEdgeSec: Int,
    val avgRecoverySec: Int,
    val allowedCount: Int,
    val deniedCount: Int,
    val lostCount: Int
)

@Entity(tableName = "timing_histogram_bins")
data class TimingHistogramBinEntity(
    @PrimaryKey val binIndex: Int,
    val label: String,
    val count: Int
)

@Entity(tableName = "technique_stats")
data class TechniqueStatsEntity(
    @PrimaryKey val key: String, // e.g. PROTOCOL:START_STOP or TEMPO:WAVE
    val label: String,
    val sessionCount: Int,
    val avgControlScore: Float
)

// Lightweight projection for Paged History list (avoids loading notes/routine JSON)
data class EntrySummaryProjection(
    val id: String,
    val timestampMillis: Long,
    val durationMinutes: Int,
    val intensityScore: Int,
    val moodRating: Int,
    val energyLevel: Int,
    val contextType: String,
    val hasNotes: Boolean,
    val photoCount: Int,
    val firstThumbId: String?,
    val firstThumbEntryId: String?,
    val firstThumbFile: String?,
    val firstThumbWrappedKey: ByteArray?,
    val edgeControlScore: Int?,
    val edgeCount: Int?
)

data class EntryWithDetails(
    @Embedded val entry: PulseEntryEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "id",
        associateBy = Junction(
            value = EntryTagCrossRef::class,
            parentColumn = "entryId",
            entityColumn = "tagId"
        )
    )
    val tags: List<TagEntity>,
    @Relation(
        parentColumn = "id",
        entityColumn = "entryId"
    )
    val photos: List<PhotoAttachmentEntity>,
    @Relation(
        parentColumn = "id",
        entityColumn = "entryId"
    )
    val edgeSession: EdgeSessionEntity?
)
