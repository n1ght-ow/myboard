package dev.cheng.keyboard.engine

import dev.cheng.keyboard.model.LexRow
import dev.cheng.keyboard.model.Lexicon
import java.util.LinkedHashMap

/**
 * Thread-safe LRU cache wrapper for hot cross-keystroke lexicon lookups.
 *
 * Continuous typing (`j` -> `ji` -> `jin` -> `jintian`) repeatedly queries the same prefix
 * syllables and initials; caching them eliminates redundant index scans.
 */
class CachingLexicon(
    private val delegate: Lexicon,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) : Lexicon {

    private val lock = Any()
    private val cache = object : LinkedHashMap<String, List<LexRow>>(maxEntries / 2, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<LexRow>>?): Boolean =
            size > maxEntries
    }

    private fun cached(key: String, loader: () -> List<LexRow>): List<LexRow> {
        synchronized(lock) {
            cache[key]?.let { return it }
        }
        val loaded = loader()
        synchronized(lock) {
            cache[key] = loaded
        }
        return loaded
    }

    fun clear() {
        synchronized(lock) { cache.clear() }
    }

    override fun exact(letters: String, limit: Int): List<LexRow> {
        if (letters.isEmpty() || limit <= 0) return emptyList()
        return cached("e:$limit:$letters") { delegate.exact(letters, limit) }
    }

    override fun prefixed(letters: String, limit: Int): List<LexRow> =
        delegate.prefixed(letters, limit)

    override fun charsStarting(syllablePrefix: String, limit: Int): List<LexRow> {
        if (syllablePrefix.isEmpty() || limit <= 0) return emptyList()
        return cached("c:$limit:$syllablePrefix") { delegate.charsStarting(syllablePrefix, limit) }
    }

    override fun phrasesStarting(text: String, limit: Int): List<LexRow> =
        delegate.phrasesStarting(text, limit)

    override fun phraseFreqs(texts: Collection<String>): Map<String, Int> =
        delegate.phraseFreqs(texts)

    override fun byInitials(prefix: String, limit: Int, exactOnly: Boolean): List<LexRow> {
        if (prefix.isEmpty() || limit <= 0) return emptyList()
        return cached("i:$exactOnly:$limit:$prefix") { delegate.byInitials(prefix, limit, exactOnly) }
    }

    override fun spelling(syllables: String, limit: Int): List<LexRow> {
        if (syllables.isBlank() || limit <= 0) return emptyList()
        return cached("s:$limit:$syllables") { delegate.spelling(syllables, limit) }
    }

    override fun spellingStarting(prefix: String, nsy: Int, limit: Int): List<LexRow> {
        if (prefix.isBlank() || nsy < 1 || limit <= 0) return emptyList()
        return cached("p:$nsy:$limit:$prefix") { delegate.spellingStarting(prefix, nsy, limit) }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 2_048
    }
}
