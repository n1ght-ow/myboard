package dev.cheng.keyboard.engine

/**
 * Local statistical continuation table mined from bundled multi-word dictionary phrases.
 * Each row maps a preceding word to likely following words with a log-strength weight.
 * The table is small, deterministic and fully offline.
 */
class ChineseNgram private constructor(
    private val forward: Map<String, Map<String, Double>>,
    private val ranked: Map<String, List<Entry>>,
    val size: Int,
) {
    data class Entry(val next: String, val weight: Double)

    /** Raw statistical weight for [prev] followed by [next], or 0 when unseen. */
    fun weight(prev: String, next: String): Double = forward[prev]?.get(next) ?: 0.0

    /** Best weight over trailing context suffixes of [prevText] (up to 4 CJK characters). */
    fun transition(prevText: String, nextText: String): Double {
        if (size == 0 || prevText.isEmpty() || nextText.isEmpty()) return 0.0
        val ctx = extractTrailingCjk(prevText, maxChars = 4)
        if (ctx.isEmpty()) return 0.0
        var best = 0.0
        for (len in minOf(4, ctx.length) downTo 1) {
            val found = forward[ctx.takeLast(len)]?.get(nextText) ?: continue
            if (found > best) best = found
        }
        return best
    }

    /** Ranked data-driven continuations for the trailing context of [context]. */
    fun nextWords(context: String, limit: Int): List<String> {
        if (size == 0 || context.isEmpty() || limit <= 0) return emptyList()
        val ctx = extractTrailingCjk(context.trim(), maxChars = 4)
        if (ctx.isEmpty()) return emptyList()
        val out = ArrayList<String>(limit)
        val seen = HashSet<String>()
        for (len in minOf(4, ctx.length) downTo 1) {
            val entries = ranked[ctx.takeLast(len)] ?: continue
            for (entry in entries) {
                if (entry.next.isNotEmpty() && seen.add(entry.next)) {
                    out += entry.next
                    if (out.size >= limit) return out
                }
            }
        }
        return out
    }

    companion object {
        val Empty = ChineseNgram(emptyMap(), emptyMap(), 0)

        fun parse(lines: Sequence<String>): ChineseNgram {
            val forward = HashMap<String, HashMap<String, Double>>()
            for (line in lines) {
                if (line.isEmpty() || line[0] == '#') continue
                val first = line.indexOf('\t')
                if (first <= 0) continue
                val second = line.indexOf('\t', first + 1)
                if (second <= first + 1) continue
                val prev = line.substring(0, first)
                val next = line.substring(first + 1, second)
                val weight = line.substring(second + 1).trim().toDoubleOrNull() ?: continue
                if (weight <= 0.0) continue
                val bucket = forward.getOrPut(prev) { HashMap() }
                if (weight > (bucket[next] ?: 0.0)) bucket[next] = weight
            }
            val ranked = HashMap<String, List<Entry>>(forward.size)
            for ((prev, bucket) in forward) {
                ranked[prev] = bucket.entries
                    .sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
                    .map { Entry(it.key, it.value) }
            }
            var total = 0
            for (bucket in forward.values) total += bucket.size
            return ChineseNgram(forward, ranked, total)
        }
    }
}
