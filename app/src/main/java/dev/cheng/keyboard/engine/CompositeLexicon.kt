package dev.cheng.keyboard.engine

import dev.cheng.keyboard.model.LexRow
import dev.cheng.keyboard.model.Lexicon
import dev.cheng.keyboard.model.initialsOf

/**
 * Read-only view that layers offline dictionary packs over the base lexicon without copying or
 * mutating the bundled database. Query semantics mirror MemoryLexicon/SqliteLexicon while
 * preserving extra rows in every lookup path.
 */
class CompositeLexicon(
    private val base: Lexicon,
    rows: List<LexRow>,
) : Lexicon {
    private data class IndexedRow(val key: String, val row: LexRow)

    val extraRows: List<LexRow> = rows
        .filter { it.text.isNotEmpty() && it.letters.isNotEmpty() && it.syllables.isNotEmpty() && it.freq > 0 }
        .distinctBy { it.text + "\u0000" + it.letters }
        .sortedWith(compareByDescending<LexRow> { it.freq }.thenBy { it.text })

    private val byLettersExact: Map<String, List<LexRow>> = extraRows.groupBy { it.letters }
    private val bySpelling: Map<String, List<LexRow>> = extraRows.groupBy { it.syllables }
    private val extraMaxFreqByText: Map<String, Int> = buildMap {
        for (row in extraRows) {
            val previous = this[row.text] ?: 0
            if (row.freq > previous) put(row.text, row.freq)
        }
    }
    private val lettersIndex: Array<IndexedRow> = buildIndex(extraRows) { it.letters }
    private val textIndex: Array<IndexedRow> = buildIndex(extraRows) { it.text }
    private val initialsIndex: Array<IndexedRow> = buildIndex(extraRows) { initialsOf(it.syllables) }
    private val singleIndex: Array<IndexedRow> =
        buildIndex(extraRows.filter { it.syllables.indexOf(' ') < 0 }) { it.syllables }
    private val byNsy: Map<Int, Array<IndexedRow>> = extraRows
        .groupBy { it.syllables.count { ch -> ch == ' ' } + 1 }
        .mapValues { (_, list) -> buildIndex(list) { it.syllables } }

    override fun exact(letters: String, limit: Int): List<LexRow> {
        if (limit <= 0) return emptyList()
        val extra = capExtra(byLettersExact[letters].orEmpty(), limit)
        val baseRows = if (extra.isEmpty()) base.exact(letters, limit) else base.exact(letters, limit + extra.size)
        return merge(baseRows, extra, limit)
    }

    override fun prefixed(letters: String, limit: Int): List<LexRow> {
        if (letters.isEmpty() || limit <= 0) return emptyList()
        val extra = capExtra(prefixMatches(lettersIndex, letters, requireLonger = true), limit)
        val baseRows = if (extra.isEmpty()) {
            base.prefixed(letters, limit)
        } else {
            base.prefixed(letters, limit + extra.size)
        }
        return merge(baseRows, extra, limit)
    }

    override fun charsStarting(syllablePrefix: String, limit: Int): List<LexRow> {
        if (syllablePrefix.isEmpty() || limit <= 0) return emptyList()
        val extra = capExtra(prefixMatches(singleIndex, syllablePrefix, requireLonger = false), limit)
        val baseRows = if (extra.isEmpty()) {
            base.charsStarting(syllablePrefix, limit)
        } else {
            base.charsStarting(syllablePrefix, limit + extra.size)
        }
        return merge(baseRows, extra, limit)
    }

    override fun phrasesStarting(text: String, limit: Int): List<LexRow> {
        if (text.isEmpty() || limit <= 0) return emptyList()
        val extra = capExtra(prefixMatches(textIndex, text, requireLonger = true), limit)
        val baseRows = if (extra.isEmpty()) {
            base.phrasesStarting(text, limit)
        } else {
            base.phrasesStarting(text, limit + extra.size)
        }
        return merge(baseRows, extra, limit)
    }

    override fun phraseFreqs(texts: Collection<String>): Map<String, Int> {
        val baseFreqs = base.phraseFreqs(texts)
        if (extraMaxFreqByText.isEmpty() || texts.isEmpty()) return baseFreqs
        var changed = false
        val out = HashMap<String, Int>(baseFreqs.size + 4)
        out.putAll(baseFreqs)
        for (text in texts) {
            val extra = extraMaxFreqByText[text] ?: continue
            val previous = out[text] ?: 0
            if (extra > previous) {
                out[text] = extra
                changed = true
            }
        }
        return if (changed) out else baseFreqs
    }

    override fun byInitials(prefix: String, limit: Int, exactOnly: Boolean): List<LexRow> {
        if (prefix.isEmpty() || limit <= 0) return emptyList()
        val extra = capExtra(
            prefixMatches(initialsIndex, prefix, requireLonger = false)
                .filter { !exactOnly || initialsOf(it.syllables) == prefix },
            limit,
        )
        if (extra.isEmpty()) return base.byInitials(prefix, limit, exactOnly = exactOnly)
        val primary = base.byInitials(prefix, limit + extra.size, exactOnly = exactOnly)
        val merged = dedupePreferringHigherFreq(primary, extra)
        merged.sortWith(
            compareByDescending<LexRow> { initialsOf(it.syllables) == prefix }
                .thenByDescending { it.freq }
                .thenBy { it.text },
        )
        return merged.take(limit)
    }

    override fun spelling(syllables: String, limit: Int): List<LexRow> {
        if (syllables.isBlank() || limit <= 0) return emptyList()
        val extra = capExtra(bySpelling[syllables].orEmpty(), limit)
        val baseRows = if (extra.isEmpty()) base.spelling(syllables, limit) else base.spelling(syllables, limit + extra.size)
        return merge(baseRows, extra, limit)
    }

    override fun spellingStarting(prefix: String, nsy: Int, limit: Int): List<LexRow> {
        if (prefix.isBlank() || nsy < 1 || limit <= 0) return emptyList()
        val bucket = byNsy[nsy] ?: return base.spellingStarting(prefix, nsy, limit)
        val extra = capExtra(prefixMatches(bucket, prefix, requireLonger = true), limit)
        val baseRows = if (extra.isEmpty()) {
            base.spellingStarting(prefix, nsy, limit)
        } else {
            base.spellingStarting(prefix, nsy, limit + extra.size)
        }
        return merge(baseRows, extra, limit)
    }

    private fun buildIndex(rows: List<LexRow>, keyOf: (LexRow) -> String): Array<IndexedRow> =
        rows.map { IndexedRow(keyOf(it), it) }
            .sortedWith(compareBy<IndexedRow> { it.key }.thenByDescending { it.row.freq })
            .toTypedArray()

    private fun prefixMatches(index: Array<IndexedRow>, prefix: String, requireLonger: Boolean): List<LexRow> {
        if (index.isEmpty()) return emptyList()
        var lo = 0
        var hi = index.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (index[mid].key < prefix) lo = mid + 1 else hi = mid
        }
        val out = ArrayList<LexRow>()
        while (lo < index.size) {
            val item = index[lo]
            if (!item.key.startsWith(prefix)) break
            if (!requireLonger || item.key.length > prefix.length) out += item.row
            lo++
        }
        return out
    }

    private fun capExtra(rows: List<LexRow>, limit: Int): List<LexRow> {
        if (rows.isEmpty()) return emptyList()
        val sorted = rows.sortedWith(compareByDescending<LexRow> { it.freq }.thenBy { it.text })
        return if (sorted.size <= limit) sorted else sorted.subList(0, limit)
    }

    private fun merge(primary: List<LexRow>, extra: List<LexRow>, limit: Int): List<LexRow> {
        if (extra.isEmpty()) return if (primary.size <= limit) primary else primary.take(limit)
        val all = dedupePreferringHigherFreq(primary, extra)
        all.sortWith(compareByDescending<LexRow> { it.freq }.thenBy { it.text })
        return if (all.size <= limit) all else all.take(limit)
    }

    /**
     * Duplicate rows are identified by text + letters. Base rows win ties so bundled corpus rows
     * stay stable, while a deliberately higher-frequency pack row can promote an existing word.
     * phraseFreqs() applies the same max-frequency policy.
     */
    private fun dedupePreferringHigherFreq(primary: List<LexRow>, extra: List<LexRow>): MutableList<LexRow> {
        val byKey = LinkedHashMap<String, LexRow>(primary.size + extra.size)
        for (row in primary) {
            byKey[row.text + "\u0000" + row.letters] = row
        }
        for (row in extra) {
            val key = row.text + "\u0000" + row.letters
            val previous = byKey[key]
            if (previous == null || row.freq > previous.freq) byKey[key] = row
        }
        return byKey.values.toMutableList()
    }
}
