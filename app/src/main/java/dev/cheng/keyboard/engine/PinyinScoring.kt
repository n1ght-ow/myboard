package dev.cheng.keyboard.engine

import kotlin.math.ln

internal data class Scored(
    val text: String,
    val syllables: String,
    val freq: Int,
    /** Normalized linear-per-syllable log-score: `score = totalAvgScore * k^2 + FRAGMENT_PENALTY * (pieces - 1)`. */
    val score: Double,
    val preedit: String,
    val typo: Boolean,
    val consumed: Int,
    val pieces: Int = 1,
    val opened: Boolean = false,
    val untyped: Int = 0,
    val shatteredTail: Boolean = false,
)

internal data class Piece(
    val text: String,
    val syllables: String,
    val freq: Int,
    val score: Double,
    val pieces: Int = 1,
    val lastWord: String = "",
    val prevWord: String = "",
    val words: List<String> = emptyList(),
    val lastWordId: Int = -1,
    val prevWordId: Int = -1,
)

/**
 * Unified scoring constants and helpers shared by [PinyinDecoder] and typo/fuzzy modules.
 *
 * All candidates compete in a single linear per-syllable log-probability space:
 *   effective = consumed * CONSUMED_WEIGHT + perSyllableLogScore + userBoost - penalties
 */
internal object PinyinScoring {
    const val SINGLE_SYLLABLE_LIMIT = 200
    const val FULL_WORD_BONUS = 50.0
    const val FRAGMENT_PENALTY = 10.0
    const val CONSUMED_WEIGHT = 25.0
    const val SPLIT_PENALTY = 5.5
    const val SINGLE_SYLLABLE_SPLIT_PENALTY = 8.5
    const val ZERO_INITIAL_DUAL_MIN_FREQ = 10_000
    const val OPENED_PENALTY = 3.0
    const val EXACT_MIN_FREQ = 5_000
    const val EXACT_ROW_MIN_FREQ = 300
    const val EXACT_DOMINANCE_RATIO = 20

    val fuzzySyllablePairs = setOf(
        "nei" to "na", "na" to "nei",
        "zhei" to "zhe", "zhe" to "zhei",
    )

    val umlautSyllablePairs = setOf(
        "lu" to "lv", "lv" to "lu",
        "nu" to "nv", "nv" to "nu",
    )

    fun syllableCount(item: Scored): Int = if (item.syllables.isBlank()) {
        item.text.codePointCount(0, item.text.length).coerceAtLeast(1)
    } else {
        item.syllables.count { it == ' ' } + 1
    }

    /** Per-syllable log-score converted to unified internal score units (`k^2 * avgPerSyl`). */
    fun wordScore(text: String, freq: Int): Double {
        val count = text.codePointCount(0, text.length).coerceAtLeast(1)
        return count * count * ln(freq.coerceAtLeast(1).toDouble())
    }

    /** Extracts the normalized linear per-syllable log-score from a [Scored] candidate. */
    fun perSyllableScore(item: Scored): Double {
        val k = syllableCount(item).coerceAtLeast(1)
        return (item.score - FRAGMENT_PENALTY * (item.pieces - 1).coerceAtLeast(0)) / (k.toDouble() * k)
    }

    /** Adds a linear per-syllable delta (e.g. context/grammar/penalty) to a [Scored] candidate. */
    fun adjustLinear(item: Scored, deltaPerSyl: Double): Scored {
        val k = syllableCount(item).coerceAtLeast(1)
        return item.copy(score = item.score + deltaPerSyl * k * k)
    }

    /** Combines two piece scores cleanly in linear per-syllable log space. */
    fun combinePiecesScore(
        leftScore: Double,
        leftSyls: Int,
        leftPieces: Int,
        rightScore: Double,
        rightSyls: Int,
        rightPieces: Int,
        stepPen: Double = 2.8,
    ): Double {
        if (leftSyls <= 0) return rightScore
        val rSyl = rightSyls.coerceAtLeast(1)
        val leftPerSyl = (leftScore - FRAGMENT_PENALTY * (leftPieces - 1).coerceAtLeast(0)) / (leftSyls.toDouble() * leftSyls)
        val rightPerSyl = (rightScore - FRAGMENT_PENALTY * (rightPieces - 1).coerceAtLeast(0)) / (rSyl.toDouble() * rSyl)
        val total = leftSyls + rSyl
        val totalPieces = leftPieces + rightPieces
        val avg = (leftSyls * leftPerSyl + rSyl * rightPerSyl - stepPen) / total.toDouble()
        return total.toDouble() * total * avg + FRAGMENT_PENALTY * (totalPieces - 1).coerceAtLeast(0)
    }

    fun effective(
        item: Scored,
        minFullSyllables: Int,
        fullLength: Int,
        userBoosts: Map<String, Double>,
    ): Double {
        val k = syllableCount(item).coerceAtLeast(1)
        val boostKey = if (item.syllables.isBlank()) "" else {
            UserLearningPolicy.key(item.text, item.syllables.replace(" ", ""))
        }
        val userBoost = if (boostKey.isEmpty()) 0.0 else (userBoosts[boostKey] ?: 0.0)
        val perSyl = perSyllableScore(item) + userBoost
        val minSyl = if (item.consumed == fullLength) minFullSyllables else Int.MAX_VALUE
        val extraSplits = if (minSyl < Int.MAX_VALUE && k > minSyl) k - minSyl else 0
        val singleWholeDualWord = minSyl == 1 &&
            k == 2 &&
            item.pieces == 1 &&
            !item.opened &&
            !item.typo &&
            item.freq >= ZERO_INITIAL_DUAL_MIN_FREQ
        val splitUnit = when {
            singleWholeDualWord -> 2.8
            minSyl == 1 -> SINGLE_SYLLABLE_SPLIT_PENALTY
            else -> SPLIT_PENALTY
        }
        val openPenalty = if (item.opened) {
            OPENED_PENALTY +
                0.08 * (item.untyped - 1).coerceAtLeast(0) +
                0.9 * (item.pieces - 1).coerceAtLeast(0)
        } else {
            0.0
        }
        val shatterPenalty = if (item.shatteredTail) SPLIT_PENALTY + OPENED_PENALTY else 0.0
        return item.consumed * CONSUMED_WEIGHT + perSyl - splitUnit * extraSplits - openPenalty - shatterPenalty
    }

    /** True if [item] is an exact two-syllable zero-initial whole word (e.g. 西安/企鹅/饥饿/酷爱/提案). */
    fun isZeroInitialDualWord(item: Scored, letters: String): Boolean {
        if (item.typo || item.opened || item.shatteredTail || item.pieces != 1) return false
        if (item.consumed != letters.length || item.freq < ZERO_INITIAL_DUAL_MIN_FREQ) return false
        val space = item.syllables.indexOf(' ')
        if (space <= 0 || item.syllables.indexOf(' ', space + 1) >= 0) return false
        if (space + 1 >= item.syllables.length) return false
        if (item.syllables[space + 1] !in "aeo") return false
        return item.syllables.replace(" ", "") == letters
    }

    /**
     * Ensures a high-frequency exact zero-initial two-syllable word (e.g. `xian` -> 西安,
     * `qie` -> 企鹅, `jie` -> 饥饿, `kuai` -> 酷爱, `tian` -> 提案) stays reachable in Top 5
     * without displacing the highest-frequency single character from rank #1.
     */
    fun surfaceZeroInitialDualWord(items: List<Scored>, letters: String): List<Scored> {
        if (items.size < 2) return items
        val bestIdx = items.indices
            .filter { isZeroInitialDualWord(items[it], letters) }
            .maxByOrNull { items[it].freq }
            ?: return items
        if (bestIdx in 1..4) return items
        if (bestIdx == 0) return items
        val candidate = items[bestIdx]
        val next = items.toMutableList()
        next.removeAt(bestIdx)
        val insertAt = minOf(4, next.size)
        next.add(insertAt, candidate)
        return next
    }
}
