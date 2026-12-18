package com.example.engine

/**
 * Expands a Custom Session Builder block tree (loops, random picks, random duration ranges)
 * into the linear step list the [SessionEngine] runs. Pure and deterministic for a given
 * [RandomSource], so it is unit-tested with a fixed source.
 *
 * Limits keep imported `.pulseroutine` files from expanding into huge timelines:
 * nesting deeper than [MAX_DEPTH] is ignored and output stops at [MAX_STEPS].
 */
object RoutineGraph {
    const val MAX_DEPTH = 4
    const val MAX_STEPS = 400
    const val MAX_REPEAT = 20
    const val MIN_BLOCK_SEC = 5
    const val MAX_BLOCK_SEC = 30 * 60
    const val DECISION_STEP_MS = 30_000L

    /** Human-readable problems with a routine; empty when it is runnable as-is. */
    fun validate(blocks: List<RoutineBlock>): List<String> {
        val issues = mutableListOf<String>()
        if (blocks.isEmpty()) issues += "Routine has no blocks"
        fun walk(list: List<RoutineBlock>, depth: Int) {
            for (b in list) {
                if (depth > MAX_DEPTH) {
                    issues += "Block ${b.id} is nested deeper than $MAX_DEPTH levels"
                    continue
                }
                when (b.type) {
                    RoutineBlockType.REPEAT_GROUP, RoutineBlockType.RANDOM_PICK -> {
                        if (b.children.isEmpty()) issues += "${b.type.label} ${b.id} has no children"
                        if (b.type == RoutineBlockType.REPEAT_GROUP && b.repeatCount !in 1..MAX_REPEAT) {
                            issues += "Loop ${b.id} repeats ${b.repeatCount}x (allowed 1-$MAX_REPEAT)"
                        }
                        walk(b.children, depth + 1)
                    }
                    else -> if (b.maxDurationSec < b.minDurationSec) {
                        issues += "Block ${b.id} has max duration below min"
                    }
                }
            }
        }
        walk(blocks, 1)
        if (countSteps(blocks, 1) > MAX_STEPS) issues += "Routine expands to more than $MAX_STEPS steps"
        return issues
    }

    const val MAX_NAME_CHARS = 60
    const val MAX_DESCRIPTION_CHARS = 280
    const val MAX_ROUTINE_FILE_BYTES = 256 * 1024

    /**
     * Checks a routine coming from a `.pulseroutine` file or the Custom Builder before it is
     * saved. Names are trimmed and length-capped; a routine that fails [validate] is refused
     * with its problems, so nothing unrunnable reaches the routine list.
     */
    fun sanitize(payload: RoutineExportPayload): Result<RoutineExportPayload> {
        val issues = validate(payload.blocks)
        if (issues.isNotEmpty()) return Result.failure(IllegalArgumentException(issues.joinToString("; ")))
        val name = payload.name.trim().take(MAX_NAME_CHARS).ifBlank { "Imported routine" }
        return Result.success(
            payload.copy(name = name, description = payload.description.trim().take(MAX_DESCRIPTION_CHARS))
        )
    }

    fun flatten(blocks: List<RoutineBlock>, random: RandomSource): List<FlattenedStep> {
        val out = ArrayList<FlattenedStep>()
        expand(blocks, random, depth = 1, out = out)
        return out
    }

    private fun expand(blocks: List<RoutineBlock>, random: RandomSource, depth: Int, out: MutableList<FlattenedStep>) {
        if (depth > MAX_DEPTH) return
        for (b in blocks) {
            if (out.size >= MAX_STEPS) return
            when (b.type) {
                RoutineBlockType.REPEAT_GROUP -> repeat(b.repeatCount.coerceIn(1, MAX_REPEAT)) {
                    expand(b.children, random, depth + 1, out)
                }
                RoutineBlockType.RANDOM_PICK -> if (b.children.isNotEmpty()) {
                    expand(listOf(b.children[random.nextInt(b.children.size)]), random, depth + 1, out)
                }
                RoutineBlockType.DECISION, RoutineBlockType.CARD_DRAW -> out += FlattenedStep(
                    phase = if (b.type == RoutineBlockType.DECISION) SessionPhase.DECISION else SessionPhase.BUILD,
                    durationMillis = DECISION_STEP_MS,
                    tempoPattern = TempoPattern.CONSTANT,
                    baseBpm = b.baseBpm,
                    maxBpm = b.baseBpm,
                    hapticStyle = HapticStyle.STANDARD
                )
                else -> {
                    val minSec = b.minDurationSec.coerceIn(MIN_BLOCK_SEC, MAX_BLOCK_SEC)
                    val maxSec = b.maxDurationSec.coerceIn(minSec, MAX_BLOCK_SEC)
                    val sec = random.nextInt(minSec, maxSec)
                    val phase = when (b.type) {
                        RoutineBlockType.HOLD -> SessionPhase.HOLD
                        RoutineBlockType.REST -> SessionPhase.REST
                        RoutineBlockType.BREATHE -> SessionPhase.BREATHE
                        RoutineBlockType.KEGEL -> SessionPhase.KEGEL
                        else -> SessionPhase.BUILD
                    }
                    val tempo = runCatching { TempoPattern.valueOf(b.tempoPattern) }.getOrDefault(TempoPattern.CONSTANT)
                    val style = runCatching { HapticStyle.valueOf(b.hapticStyle) }.getOrDefault(HapticStyle.STANDARD)
                    out += FlattenedStep(phase, sec * 1000L, tempo, b.baseBpm, (b.baseBpm + 35).coerceAtMost(150), style)
                }
            }
        }
    }

    private fun countSteps(blocks: List<RoutineBlock>, depth: Int): Long {
        if (depth > MAX_DEPTH) return 0
        var total = 0L
        for (b in blocks) {
            total += when (b.type) {
                RoutineBlockType.REPEAT_GROUP -> b.repeatCount.coerceIn(1, MAX_REPEAT) * countSteps(b.children, depth + 1)
                RoutineBlockType.RANDOM_PICK -> b.children.maxOfOrNull { countSteps(listOf(it), depth + 1) } ?: 0
                else -> 1
            }
            if (total > MAX_STEPS) return total
        }
        return total
    }
}
