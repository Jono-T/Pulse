package com.example.engine

import kotlinx.serialization.Serializable

@Serializable
data class DeckCard(val title: String, val instruction: String)

/**
 * Challenge Deck drawn without replacement: a SecureRandom Fisher-Yates shuffle, reshuffled
 * when the pile runs out, and never the same card twice in a row across a reshuffle.
 */
class ChallengeDeck(
    val cards: List<DeckCard>,
    private val random: RandomSource,
    initialPile: List<DeckCard> = emptyList()
) {
    private val pile = ArrayDeque(initialPile)
    private var last: DeckCard? = null

    fun draw(): DeckCard? {
        if (cards.isEmpty()) return null
        if (pile.isEmpty()) refill()
        return pile.removeFirst().also { last = it }
    }

    /** Undrawn cards in order, persisted in the session checkpoint. */
    fun remaining(): List<DeckCard> = pile.toList()

    private fun refill() {
        val shuffled = cards.toMutableList()
        for (i in shuffled.lastIndex downTo 1) {
            val j = random.nextInt(i + 1)
            val tmp = shuffled[i]
            shuffled[i] = shuffled[j]
            shuffled[j] = tmp
        }
        if (shuffled.size > 1 && shuffled[0] == last) {
            val tmp = shuffled[0]
            shuffled[0] = shuffled[1]
            shuffled[1] = tmp
        }
        pile.addAll(shuffled)
    }
}

/**
 * Finish Decision, locked at session start: the SecureRandom roll happens when the session
 * begins (and is saved in the checkpoint), so nothing done during the session can change it.
 */
object FinishDecision {
    fun lockRoll(random: RandomSource): Int = random.nextInt(100)

    fun outcome(roll: Int?, oddsPercent: Int): FinishOutcome = when {
        oddsPercent < 0 || roll == null -> FinishOutcome.NOT_USED
        roll < oddsPercent.coerceIn(0, 100) -> FinishOutcome.ALLOWED
        else -> FinishOutcome.DENIED
    }
}
