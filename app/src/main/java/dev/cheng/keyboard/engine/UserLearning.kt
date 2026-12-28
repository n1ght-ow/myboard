package dev.cheng.keyboard.engine

import dev.cheng.keyboard.model.LexRow
import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.pow

data class UserWordRecord(
    val text: String,
    val syllables: String,
    val letters: String,
    val evidence: Int,
    val updatedAt: Long = 0L,
)

/**
 * Bounded, evidence-based user learning policy.
 *
 * Corpus frequency (lexicon rows) and user evidence stay separate: evidence only contributes a
 * capped additive boost when ranking, and decays when a word is not reinforced.
 */
object UserLearningPolicy {
    const val MAX_EVIDENCE = 40
    const val MAX_WORDS = 2_000
    const val MAX_BIGRAM_COUNT = 40
    const val MAX_BIGRAM_NEXT_PER_KEY = 12
    const val MAX_BIGRAM_KEYS = 4096
    const val DECAY_HALF_LIFE_MS = 90L * 24L * 60L * 60L * 1000L
    const val EXPIRE_EVIDENCE = 0.2
    const val BOOST_BASE = 3.3
    const val BOOST_LOG_WEIGHT = 0.85
    const val BOOST_MAX = 6.0
    const val USER_BASE_FREQ = 60_000
    const val LEGACY_AUTO_FREQ = 1_000_000_000

    fun normalizeSyllables(syllables: String): String =
        syllables.trim().replace("'", " ")
            .split(' ').filter { it.isNotEmpty() }.joinToString(" ")

    fun lettersOf(syllables: String): String = syllables.replace(" ", "")

    fun key(text: String, letters: String): String = "$text\u0000$letters"

    fun effectiveEvidence(evidence: Int, updatedAt: Long, nowMs: Long): Double {
        if (evidence <= 0) return 0.0
        val age = (nowMs - updatedAt).coerceAtLeast(0L)
        val factor = if (age == 0L) 1.0 else 0.5.pow(age.toDouble() / DECAY_HALF_LIFE_MS)
        return evidence * factor
    }

    fun boost(evidence: Int, updatedAt: Long, nowMs: Long): Double {
        val effective = effectiveEvidence(evidence, updatedAt, nowMs)
        if (effective < EXPIRE_EVIDENCE) return 0.0
        return minOf(BOOST_MAX, BOOST_BASE + BOOST_LOG_WEIGHT * ln(1.0 + effective))
    }

    fun normalize(record: UserWordRecord): UserWordRecord? {
        val text = record.text.trim()
        val syllables = normalizeSyllables(record.syllables)
        val letters = lettersOf(syllables)
        if (text.isEmpty() || syllables.isEmpty() || letters.isEmpty()) return null
        if (letters.any { it !in 'a'..'z' }) return null
        return record.copy(
            text = text,
            syllables = syllables,
            letters = letters,
            evidence = record.evidence.coerceIn(0, MAX_EVIDENCE),
        )
    }

    fun reinforce(current: UserWordRecord?, text: String, syllables: String, nowMs: Long): UserWordRecord? {
        val cleanedText = text.trim()
        val normalized = normalizeSyllables(syllables)
        val letters = lettersOf(normalized)
        if (cleanedText.isEmpty() || normalized.isEmpty() || letters.isEmpty()) return null
        if (letters.any { it !in 'a'..'z' }) return null
        if (current == null || current.evidence <= 0) {
            return UserWordRecord(cleanedText, normalized, letters, 1, nowMs)
        }
        val decayed = effectiveEvidence(current.evidence, current.updatedAt, nowMs)
        val next = (ceil(decayed).toInt().coerceAtLeast(1) + 1).coerceAtMost(MAX_EVIDENCE)
        return UserWordRecord(cleanedText, normalized, letters, next, nowMs)
    }

    fun prune(
        records: Collection<UserWordRecord>,
        nowMs: Long,
        maxWords: Int = MAX_WORDS,
    ): List<UserWordRecord> {
        if (records.isEmpty()) return emptyList()
        val deduped = LinkedHashMap<String, UserWordRecord>()
        for (raw in records) {
            val record = normalize(raw) ?: continue
            val id = key(record.text, record.letters)
            val existing = deduped[id]
            if (
                existing == null ||
                record.evidence > existing.evidence ||
                (record.evidence == existing.evidence && record.updatedAt > existing.updatedAt)
            ) {
                deduped[id] = record
            }
        }
        val explicit = deduped.values.asSequence()
            .filter { it.evidence > 0 && effectiveEvidence(it.evidence, it.updatedAt, nowMs) >= EXPIRE_EVIDENCE }
            .sortedWith(
                compareByDescending<UserWordRecord> { effectiveEvidence(it.evidence, it.updatedAt, nowMs) }
                    .thenByDescending { it.updatedAt }
                    .thenBy { it.text },
            )
        val neutral = deduped.values.asSequence()
            .filter { it.evidence <= 0 }
            .sortedWith(compareByDescending<UserWordRecord> { it.updatedAt }.thenBy { it.text })
        return (explicit + neutral).take(maxWords.coerceAtLeast(0)).toList()
    }

    fun fromLegacyRow(row: LexRow): UserWordRecord? {
        val normalized = normalizeSyllables(row.syllables)
        val letters = row.letters.ifBlank { lettersOf(normalized) }
        if (row.text.isBlank() || normalized.isEmpty() || letters.isEmpty()) return null
        if (letters.any { it !in 'a'..'z' }) return null
        // Rows written by the old auto-learn scheme (freq starting at 1.2B) carry no evidence.
        return UserWordRecord(row.text.trim(), normalized, letters, evidence = 0, updatedAt = 0L)
    }

    fun isExplicitLearning(act: EngineAct, state: EngineState): Boolean {
        if (state.partialText.isNotEmpty()) return true
        return act is EngineAct.Pick && act.index > 0
    }

    fun cappedBigramCount(existing: Int): Int =
        minOf(MAX_BIGRAM_COUNT, existing.coerceAtLeast(0) + 1)

    fun trimBigrams(bigrams: MutableMap<String, MutableMap<String, Int>>) {
        val iterator = bigrams.entries.iterator()
        while (iterator.hasNext()) {
            val bucket = iterator.next().value
            if (bucket.size > MAX_BIGRAM_NEXT_PER_KEY) {
                val keep = bucket.entries
                    .sortedWith(compareByDescending<MutableMap.MutableEntry<String, Int>> { it.value }.thenBy { it.key })
                    .take(MAX_BIGRAM_NEXT_PER_KEY)
                bucket.clear()
                for (entry in keep) bucket[entry.key] = entry.value
            }
            if (bucket.isEmpty()) iterator.remove()
        }
        if (bigrams.size > MAX_BIGRAM_KEYS) {
            val keep = bigrams.entries
                .sortedWith(
                    compareByDescending<MutableMap.MutableEntry<String, MutableMap<String, Int>>> { entry ->
                        entry.value.values.sum()
                    }.thenBy { it.key },
                )
                .take(MAX_BIGRAM_KEYS)
            bigrams.clear()
            for (entry in keep) bigrams[entry.key] = entry.value
        }
    }
}
