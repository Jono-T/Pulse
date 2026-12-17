package com.example.data

import com.example.engine.HapticStyle
import com.example.engine.RoutineBlock
import com.example.engine.RoutineBlockType
import com.example.engine.TempoPattern
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Calendar
import java.util.Locale

object SeedData {
    val starterTags = listOf(
        TagEntity("tag_morning", "Morning", "#2DD4BF", true),
        TagEntity("tag_evening", "Evening", "#60A5FA", true),
        TagEntity("tag_solo", "Solo", "#34D399", true),
        TagEntity("tag_partnered", "Partnered", "#FB7185", true),
        TagEntity("tag_high_energy", "High Energy", "#F59E0B", true),
        TagEntity("tag_stress_relief", "Stress Relief", "#A78BFA", true),
        TagEntity("tag_rested", "Well Rested", "#38BDF8", true)
    )

    val builtInCards = listOf(
        ChallengeCardEntity("card_hold_45", "Steady Hold", "Hold steady for 45s at slow tempo without crossing threshold.", "{\"build\":45,\"hold\":45,\"tempo\":\"CONSTANT\"}", true, true),
        ChallengeCardEntity("card_two_builds", "Double Build & Rest", "Complete two quick 40s builds, then rest fully for 60s.", "{\"build\":40,\"rest\":60,\"tempo\":\"RAMP\"}", true, true),
        ChallengeCardEntity("card_ramp_60_120", "Tempo Ramp", "Tempo ramp: 60 → 120 BPM over 90s while staying below 8/10.", "{\"build\":90,\"tempo\":\"RAMP\"}", true, true),
        ChallengeCardEntity("card_tease_wave", "Tease Wave", "Follow short burst intervals with 15s full hands-off pauses.", "{\"build\":60,\"tempo\":\"TEASE\"}", true, true),
        ChallengeCardEntity("card_breath_reset", "Breath Reset", "Four 4s-in / 6s-out breathing cycles before resuming.", "{\"breathe\":40,\"tempo\":\"CONSTANT\"}", true, true)
    )

    val starterPrograms = listOf(
        ProgramProgressEntity("prog_l1", "Control Foundations", 1, "Reach 3 controlled edges in 15 min", 3, 15, 120, true, false, 0L, null),
        ProgramProgressEntity("prog_l2", "Pacing Awareness", 2, "Reach 4 edges in 18 min with <= 90s recovery", 4, 18, 90, false, false, null, null),
        ProgramProgressEntity("prog_l3", "Sustained Holds", 3, "Reach 4 edges in 22 min with 70+ Control Score", 4, 22, 90, false, false, null, null),
        ProgramProgressEntity("prog_l4", "Endurance Ladder", 4, "Reach 5 edges in 25 min with <= 75s recovery", 5, 25, 75, false, false, null, null),
        ProgramProgressEntity("prog_l5", "Mastery Cadence", 5, "Reach 6 edges in 30 min with <= 90s recovery & 80+ score", 6, 30, 90, false, false, null, null)
    )

    val starterAchievements = listOf(
        AchievementEntity("ach_first_session", "First Session", "Complete your first encrypted Edge Mode session", null),
        AchievementEntity("ach_first_program", "First Program Level", "Complete any Control Foundations program level", null),
        AchievementEntity("ach_streak_7", "7-Day Practice Streak", "Maintain a 7-day wellness/practice streak", null),
        AchievementEntity("ach_perfect_hold_10", "Clean Control x10", "Achieve 80+ Control Score across 10 sessions", null),
        AchievementEntity("ach_kegel_4", "Pelvic Floor Rhythm", "Complete 4 Kegel routines in one week", null)
    )

    val starterHistogramBins = listOf(
        TimingHistogramBinEntity(0, "0-2m", 0),
        TimingHistogramBinEntity(1, "2-4m", 0),
        TimingHistogramBinEntity(2, "4-6m", 0),
        TimingHistogramBinEntity(3, "6-8m", 0),
        TimingHistogramBinEntity(4, "8-10m", 0),
        TimingHistogramBinEntity(5, "10-15m", 0),
        TimingHistogramBinEntity(6, "15-20m", 0),
        TimingHistogramBinEntity(7, "20m+", 0)
    )

    fun starterRoutines(): List<RoutineTemplateEntity> {
        val json = Json
        val classicBlocks = listOf(
            RoutineBlock(
                id = "b_loop",
                type = RoutineBlockType.REPEAT_GROUP,
                repeatCount = 3,
                children = listOf(
                    RoutineBlock("b1", RoutineBlockType.BUILD, 60, 75, TempoPattern.WAVE.name, 65, HapticStyle.STANDARD.name),
                    RoutineBlock("b2", RoutineBlockType.HOLD, 15, 20, TempoPattern.CONSTANT.name, 65, HapticStyle.STRONG.name),
                    RoutineBlock("b3", RoutineBlockType.BREATHE, 30, 30, TempoPattern.CONSTANT.name, 60, HapticStyle.SUBTLE.name)
                )
            )
        )
        val pelvicBlocks = listOf(
            RoutineBlock("p1", RoutineBlockType.BUILD, 75, 90, TempoPattern.RAMP.name, 60, HapticStyle.STANDARD.name),
            RoutineBlock("p2", RoutineBlockType.KEGEL, 20, 20, TempoPattern.CONSTANT.name, 60, HapticStyle.STRONG.name),
            RoutineBlock("p3", RoutineBlockType.REST, 30, 40, TempoPattern.CONSTANT.name, 55, HapticStyle.SUBTLE.name)
        )
        return listOf(
            RoutineTemplateEntity(
                id = "rt_wave_control",
                name = "Wave & Breathe (3x)",
                description = "Three sinusoidal wave builds paired with 30s paced breathing resets.",
                blocksJson = json.encodeToString(classicBlocks),
                isPinned = true,
                isFavorite = true,
                createdAt = System.currentTimeMillis()
            ),
            RoutineTemplateEntity(
                id = "rt_pelvic_anchor",
                name = "Pelvic Anchor Flow",
                description = "Ramp build into 20s pelvic floor hold and calm recovery.",
                blocksJson = json.encodeToString(pelvicBlocks),
                isPinned = true,
                isFavorite = false,
                createdAt = System.currentTimeMillis() - 1000L
            )
        )
    }

    fun currentWeekKey(timeMillis: Long = System.currentTimeMillis()): String {
        val cal = Calendar.getInstance().apply {
            firstDayOfWeek = Calendar.MONDAY
            this.timeInMillis = timeMillis
        }
        return String.format(Locale.US, "%04d-W%02d", cal.get(Calendar.YEAR), cal.get(Calendar.WEEK_OF_YEAR))
    }

    fun currentDayKey(timeMillis: Long = System.currentTimeMillis()): String {
        val cal = Calendar.getInstance().apply { this.timeInMillis = timeMillis }
        return String.format(
            Locale.US,
            "%04d-%02d-%02d",
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH) + 1,
            cal.get(Calendar.DAY_OF_MONTH)
        )
    }

    fun starterQuests(weekKey: String = currentWeekKey()): List<QuestEntity> = listOf(
        QuestEntity("q_guided_$weekKey", weekKey, "Complete 3 Guided or Protocol sessions", "GUIDED_SESSIONS", 3, 0, null, null),
        QuestEntity("q_close_$weekKey", weekKey, "Log 6 Close Calls cleanly", "CLOSE_CALLS", 6, 0, null, null),
        QuestEntity("q_kegel_$weekKey", weekKey, "Finish 4 Kegel Trainer routines", "KEGEL_DAYS", 4, 0, "ach_kegel_4", null)
    )
}
