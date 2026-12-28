package dev.cheng.keyboard.engine

import java.util.ArrayDeque

data class Seg(val parts: List<String>, val partial: Boolean)

/** Granular fuzzy-pinyin confusion groups that users can toggle individually. */
enum class FuzzyPair(val id: String, val label: String) {
    ZH_Z("zh_z", "z/zh"),
    CH_C("ch_c", "c/ch"),
    SH_S("sh_s", "s/sh"),
    N_L("n_l", "n/l"),
    L_R("l_r", "l/r"),
    F_H("f_h", "f/h"),
    AN_ANG("an_ang", "an/ang"),
    EN_ENG("en_eng", "en/eng"),
    IN_ING("in_ing", "in/ing"),
    IAN_IANG("ian_iang", "ian/iang"),
    UAN_UANG("uan_uang", "uan/uang"),
    ENG_ONG("eng_ong", "eng/ong");

    companion object {
        fun fromId(id: String): FuzzyPair? = entries.firstOrNull { it.id == id }
    }
}

/** Selected fuzzy-pinyin rules, serializable to DataStore preferences. */
data class FuzzyConfig(val enabled: Set<FuzzyPair> = emptySet()) {
    val isEmpty: Boolean get() = enabled.isEmpty()

    operator fun contains(pair: FuzzyPair): Boolean = pair in enabled

    fun toggle(pair: FuzzyPair): FuzzyConfig =
        if (pair in enabled) FuzzyConfig(enabled - pair) else FuzzyConfig(enabled + pair)

    fun encode(): String = enabled.map { it.id }.sorted().joinToString(",")

    companion object {
        val None = FuzzyConfig(emptySet())
        val All = FuzzyConfig(FuzzyPair.entries.toSet())

        fun of(vararg pairs: FuzzyPair): FuzzyConfig = FuzzyConfig(pairs.toSet())

        /**
         * Decodes persisted preference string.
         * A `null` raw value (legacy users before per-pair settings existed) defaults to [All].
         */
        fun decode(raw: String?): FuzzyConfig {
            if (raw == null) return All
            if (raw.isBlank()) return None
            val set = raw.split(',')
                .mapNotNull { FuzzyPair.fromId(it.trim()) }
                .toSet()
            return FuzzyConfig(set)
        }
    }
}

class SylTrie(
    words: Collection<String>,
    extraAliases: List<Pair<String, String>> = emptyList(),
) {
    private class Node {
        val next = arrayOfNulls<Node>(26)
        var canonical: String? = null
    }

    private val root = Node()

    init {
        val cleaned = words.filter { word -> word.isNotEmpty() && word.all { it in 'a'..'z' } }.toSet()
        cleaned.forEach { insert(it, it) }
        for ((alias, target) in buildSyllableAliases(cleaned)) {
            insert(alias, target)
        }
        for ((alias, target) in extraAliases) {
            if (alias !in cleaned && target in cleaned) {
                insert(alias, target)
            }
        }
    }

    private fun insert(word: String, canonicalTarget: String) {
        var node = root
        for (ch in word) {
            if (ch !in 'a'..'z') return
            val index = ch - 'a'
            val child = node.next[index] ?: Node().also { node.next[index] = it }
            node = child
        }
        if (word.isNotEmpty() && node.canonical == null) {
            node.canonical = canonicalTarget
        }
    }

    fun endings(text: String, start: Int): List<Int> {
        val out = ArrayList<Int>(4)
        var node = root
        for (index in start until text.length) {
            val ch = text[index]
            if (ch !in 'a'..'z') break
            node = node.next[ch - 'a'] ?: break
            if (node.canonical != null) out += index + 1
        }
        return out
    }

    fun canonicalEndings(text: String, start: Int): List<Pair<Int, String>> {
        val out = ArrayList<Pair<Int, String>>(4)
        var node = root
        for (index in start until text.length) {
            val ch = text[index]
            if (ch !in 'a'..'z') break
            node = node.next[ch - 'a'] ?: break
            val target = node.canonical
            if (target != null) out += (index + 1) to target
        }
        return out
    }

    fun hasExtension(text: String): Boolean {
        var node = root
        for (ch in text) {
            if (ch !in 'a'..'z') return false
            node = node.next[ch - 'a'] ?: return false
        }
        return node.next.any { it != null }
    }

    fun hasPrefix(text: String, start: Int): Boolean {
        if (start >= text.length) return false
        var node = root
        for (index in start until text.length) {
            val ch = text[index]
            if (ch !in 'a'..'z') return false
            node = node.next[ch - 'a'] ?: return false
        }
        return true
    }

    fun isWord(text: String): Boolean = canonicalOf(text) != null

    fun canonicalOf(text: String): String? {
        var node = root
        if (text.isEmpty()) return null
        for (ch in text) {
            if (ch !in 'a'..'z') return null
            node = node.next[ch - 'a'] ?: return null
        }
        return node.canonical
    }

    fun continuationLetters(prefix: String): Set<Char> {
        if (prefix.isEmpty()) return emptySet()
        var node = root
        for (ch in prefix) {
            if (ch !in 'a'..'z') return emptySet()
            node = node.next[ch - 'a'] ?: return emptySet()
        }
        return buildSet {
            for (i in 0..25) if (node.next[i] != null) add('a' + i)
        }
    }

    fun initialLetters(): Set<Char> = buildSet {
        for (i in 0..25) {
            if (root.next[i] != null) {
                val ch = 'a' + i
                if (ch !in "iuv") add(ch)
            }
        }
    }
}

private fun buildSyllableAliases(words: Set<String>): Map<String, String> {
    val candidates = listOf(
        "nue" to "nve",
        "lue" to "lve",
        "nve" to "nue",
        "lve" to "lue",
        "jv" to "ju",
        "jve" to "jue",
        "jvan" to "juan",
        "jvn" to "jun",
        "qv" to "qu",
        "qve" to "que",
        "qvan" to "quan",
        "qvn" to "qun",
        "xv" to "xu",
        "xve" to "xue",
        "xvan" to "xuan",
        "xvn" to "xun",
        "yv" to "yu",
        "yve" to "yue",
        "yvan" to "yuan",
        "yvn" to "yun",
    )
    val out = LinkedHashMap<String, String>()
    for ((alias, target) in candidates) {
        if (alias.length == target.length && alias !in words && target in words) {
            out[alias] = target
        }
    }
    return out
}

internal fun fuzzyExtraAliases(config: FuzzyConfig): List<Pair<String, String>> {
    if (config.isEmpty) return emptyList()
    val out = ArrayList<Pair<String, String>>(6)
    if (FuzzyPair.IN_ING in config) {
        out += "tin" to "ting"
        out += "din" to "ding"
    }
    if (FuzzyPair.EN_ENG in config) {
        out += "len" to "leng"
    }
    if (FuzzyPair.SH_S in config) out += "suang" to "shuang"
    if (FuzzyPair.ZH_Z in config) out += "zuang" to "zhuang"
    if (FuzzyPair.CH_C in config) out += "cuang" to "chuang"
    return out
}

internal data class LatticePath(val parts: List<String>, val score: Int)

internal val pinyinInitials = setOf(
    "b", "p", "m", "f", "d", "t", "n", "l", "g", "k", "h", "j", "q", "x",
    "zh", "ch", "sh", "r", "z", "c", "s", "y", "w",
)

internal fun isFullLatticeSyllable(syllable: String): Boolean {
    return syllable.length >= 2 || (syllable.length == 1 && syllable[0] in "aeo")
}

internal fun buildLattice(text: String, trie: SylTrie): Array<ArrayList<LatticePath>> {
    val size = text.length
    val paths = Array(size + 1) { ArrayList<LatticePath>(4) }
    paths[0].add(LatticePath(emptyList(), 0))
    for (start in 0 until size) {
        val from = paths[start]
        if (from.isEmpty()) continue
        val endings = ArrayList<Pair<Int, String>>(5)
        for ((end, canonical) in trie.canonicalEndings(text, start)) {
            if (isFullLatticeSyllable(canonical)) {
                endings += end to canonical
            }
        }
        // Mid-sentence erhua ('r' followed by non-vowel consonant, e.g. "niqunarle", "yidianrdoubu")
        if (start > 0 && start + 1 < size && text[start] == 'r' && text[start + 1] !in "aeiouv" && endings.none { it.first == start + 1 }) {
            endings += (start + 1) to "r"
        }
        for ((end, syllable) in endings) {
            val len = end - start
            val dest = paths[end]
            for (path in from) {
                val prev = path.parts.lastOrNull()
                // Avoid shattering a diphthong into two adjacent 1-letter vowels inside multi-letter strings (e.g. "xiao" -> "xi'a'o")
                if (size > 2 && len == 1 && prev != null && prev.length == 1 && trie.canonicalOf(prev + syllable) != null) {
                    continue
                }
                val stealsCoda = len == 1 && (
                    syllable == "r" ||
                        (prev != null && trie.canonicalOf(prev + syllable) != null)
                    )
                val bonus = if (stealsCoda) 0 else len * len
                dest.add(LatticePath(path.parts + syllable, path.score + bonus))
            }
            if (dest.size > 32) {
                dest.sortByDescending { it.score }
                val best = dest.first().score
                val kept = ArrayList<LatticePath>(18)
                val tails = HashSet<String>()
                for (option in dest) {
                    if (kept.size >= 18) break
                    val tail = option.parts.last()
                    val close = option.score + 12 >= best
                    if (!close && tail in tails && kept.size >= 8) continue
                    kept += option
                    tails += tail
                }
                dest.clear()
                dest.addAll(kept)
            }
        }
    }
    return paths
}

internal fun hasCleanSyllablePath(text: String, trie: SylTrie): Boolean {
    val paths = buildLattice(text, trie)
    return paths[text.length].any { path ->
        path.parts.size >= 2 && path.parts.all { it.length >= 2 }
    }
}

internal fun hasAnyFullSyllablePath(text: String, trie: SylTrie): Boolean {
    val paths = buildLattice(text, trie)
    return paths[text.length].isNotEmpty()
}

internal fun isParasiticPartialTail(headParts: List<String>, tail: String, trie: SylTrie): Boolean {
    if (headParts.isEmpty()) return false
    val merged1 = headParts.last() + tail
    if (trie.canonicalOf(merged1) != null) return true
    if (tail.length == 1 && trie.hasPrefix(merged1, 0)) return true
    if (headParts.size >= 2) {
        val merged2 = headParts[headParts.lastIndex - 1] + merged1
        if (trie.canonicalOf(merged2) != null) return true
    }
    return false
}

internal fun shattersIncompleteTail(parts: List<String>, trie: SylTrie): Boolean {
    if (parts.size < 2) return false
    val tail = parts.last()
    if (tail.length != 1) return false
    val merged = parts[parts.lastIndex - 1] + tail
    return trie.canonicalOf(merged) == null && trie.hasPrefix(merged, 0)
}

internal fun isPronounAh(text: String): Boolean {
    if (text.codePointCount(0, text.length) != 2) return false
    if (text.codePointAt(text.offsetByCodePoints(0, 1)) != '啊'.code) return false
    return text.codePointAt(0) in intArrayOf('你'.code, '我'.code, '他'.code, '她'.code, '它'.code, '您'.code)
}

internal fun segmentChunk(chunk: String, trie: SylTrie, allowPartial: Boolean): List<Seg> {
    val text = chunk.filter { it in 'a'..'z' }
    if (text.isEmpty()) return emptyList()
    val size = text.length
    val paths = buildLattice(text, trie)
    val full = paths[size].map { Seg(it.parts, partial = false) }
    val hasComplete = full.isNotEmpty()
    val partials = ArrayList<Seg>()
    if (allowPartial) {
        for (start in maxOf(0, size - 6) until size) {
            if (paths[start].isEmpty()) continue
            val rest = text.substring(start)
            if (rest.isEmpty() || !trie.hasPrefix(text, start)) continue
            val canonicalRest = trie.canonicalOf(rest) ?: rest
            val ranked = paths[start].sortedByDescending { it.score }.take(3)
            for (path in ranked) {
                // Never rip the coda off an already-valid complete syllable (e.g. "shang" -> "shan'g", "maofan" -> "mao'fa'n")
                if (hasComplete && isParasiticPartialTail(path.parts, canonicalRest, trie)) continue
                partials.add(Seg(path.parts + canonicalRest, partial = true))
            }
        }
    }
    val topFull = full.distinctBy { it.parts }.sortedByDescending { segScore(it) }.take(16)
    val topPartials = partials.distinctBy { it.parts }.sortedByDescending { segScore(it) }.take(8)
    return topFull + topPartials
}

fun segmentPinyin(raw: String, trie: SylTrie): List<Seg> {
    if ('\'' in raw) {
        val trimmed = raw.lowercase().filter { it in 'a'..'z' || it == '\'' }.trim('\'')
        if (trimmed.isNotEmpty() && '\'' in trimmed) {
            return segmentSeparated(trimmed, trie)
        }
    }
    val text = raw.lowercase().filter { it in 'a'..'z' }
    return segmentChunk(text, trie, allowPartial = true)
}

private fun segmentSeparated(trimmed: String, trie: SylTrie): List<Seg> {
    val chunks = trimmed.split('\'').filter { it.isNotEmpty() }
    if (chunks.isEmpty()) return emptyList()
    var combined = listOf(Seg(emptyList(), partial = false))
    for ((index, chunk) in chunks.withIndex()) {
        val isLast = index == chunks.lastIndex
        val options = segmentChunk(chunk, trie, allowPartial = isLast).let { segs ->
            if (isLast) segs else segs.filter { !it.partial }
        }.take(4)
        if (options.isEmpty()) return combined.filter { it.parts.isNotEmpty() }
        val next = ArrayList<Seg>(combined.size * options.size)
        for (prefix in combined) {
            for (opt in options) {
                next += Seg(prefix.parts + opt.parts, partial = opt.partial)
            }
        }
        combined = next.sortedByDescending { segScore(it) }.take(12)
    }
    return combined
}

internal fun longestPrefixSegments(text: String, trie: SylTrie): List<Seg> {
    if (text.isEmpty()) return emptyList()
    val paths = buildLattice(text, trie)
    val out = ArrayList<Seg>(6)
    for (start in text.length - 1 downTo 0) {
        val base = paths[start]
        if (base.isEmpty()) continue
        val ranked = base.sortedByDescending { it.score }.take(2)
        val maxTail = minOf(5, text.length - start)
        for (tailLen in maxTail downTo 1) {
            val sub = text.substring(start, start + tailLen)
            if (trie.hasPrefix(sub, 0)) {
                val canonicalSub = trie.canonicalOf(sub) ?: sub
                for (path in ranked) {
                    out += Seg(path.parts + canonicalSub, partial = !trie.isWord(canonicalSub))
                }
                break
            }
        }
        if (start > 0) {
            for (path in ranked) {
                out += Seg(path.parts, partial = false)
            }
        }
        if (out.size >= 6) break
    }
    return out.distinctBy { it.parts to it.partial }.take(6)
}

fun expandSyllable(input: String): List<String> = expandSyllable(input, FuzzyConfig.All)

fun expandSyllable(input: String, config: FuzzyConfig): List<String> {
    val seen = LinkedHashSet<String>()
    val queue = ArrayDeque<String>()
    queue.add(input)
    while (queue.isNotEmpty() && seen.size < 16) {
        val current = queue.removeFirst()
        if (!seen.add(current)) continue
        swapInitials(current, config).forEach(queue::add)
        swapFinals(current, config).forEach(queue::add)
    }
    return seen.toList()
}

private fun swapInitials(syllable: String, config: FuzzyConfig): List<String> {
    val out = ArrayList<String>(2)
    when {
        syllable.startsWith("zh") -> if (FuzzyPair.ZH_Z in config) out += "z" + syllable.removePrefix("zh")
        syllable.startsWith("ch") -> if (FuzzyPair.CH_C in config) out += "c" + syllable.removePrefix("ch")
        syllable.startsWith("sh") -> if (FuzzyPair.SH_S in config) out += "s" + syllable.removePrefix("sh")
        syllable.startsWith("z") -> if (FuzzyPair.ZH_Z in config) out += "zh" + syllable.removePrefix("z")
        syllable.startsWith("c") -> if (FuzzyPair.CH_C in config) out += "ch" + syllable.removePrefix("c")
        syllable.startsWith("s") -> if (FuzzyPair.SH_S in config) out += "sh" + syllable.removePrefix("s")
        syllable.startsWith("n") -> if (FuzzyPair.N_L in config) out += "l" + syllable.removePrefix("n")
        syllable.startsWith("l") -> {
            if (FuzzyPair.N_L in config) out += "n" + syllable.removePrefix("l")
            if (FuzzyPair.L_R in config) out += "r" + syllable.removePrefix("l")
        }
        syllable.startsWith("r") -> if (FuzzyPair.L_R in config) out += "l" + syllable.removePrefix("r")
        syllable.startsWith("f") -> if (FuzzyPair.F_H in config) out += "h" + syllable.removePrefix("f")
        syllable.startsWith("h") -> if (FuzzyPair.F_H in config) out += "f" + syllable.removePrefix("h")
    }
    return out
}

private fun swapFinals(syllable: String, config: FuzzyConfig): List<String> {
    val out = ArrayList<String>(2)
    val pairs = listOf(
        Triple("iang", "ian", FuzzyPair.IAN_IANG),
        Triple("uang", "uan", FuzzyPair.UAN_UANG),
        Triple("ian", "iang", FuzzyPair.IAN_IANG),
        Triple("uan", "uang", FuzzyPair.UAN_UANG),
        Triple("ang", "an", FuzzyPair.AN_ANG),
        Triple("eng", "en", FuzzyPair.EN_ENG),
        Triple("ing", "in", FuzzyPair.IN_ING),
        Triple("an", "ang", FuzzyPair.AN_ANG),
        Triple("en", "eng", FuzzyPair.EN_ENG),
        Triple("in", "ing", FuzzyPair.IN_ING),
    )
    for ((from, to, rule) in pairs) {
        if (syllable.endsWith(from)) {
            if (rule in config) out += syllable.dropLast(from.length) + to
            break
        }
    }
    if (FuzzyPair.ENG_ONG in config) {
        if (syllable.endsWith("eng")) {
            out += syllable.dropLast(3) + "ong"
        } else if (syllable.endsWith("ong") && !syllable.endsWith("iong")) {
            out += syllable.dropLast(3) + "eng"
        }
    }
    return out
}

internal fun expandSyllableWithCost(
    input: String,
    config: FuzzyConfig = FuzzyConfig.All,
): List<Pair<String, Int>> {
    val bestCost = LinkedHashMap<String, Int>()
    val queue = ArrayDeque<Pair<String, Int>>()
    bestCost[input] = 0
    queue.add(input to 0)
    while (queue.isNotEmpty() && bestCost.size < 16) {
        val (current, dist) = queue.removeFirst()
        if (dist >= 2) continue
        for (next in swapInitials(current, config) + swapFinals(current, config)) {
            if (next !in bestCost && bestCost.size < 16) {
                bestCost[next] = dist + 1
                queue.add(next to (dist + 1))
            }
        }
    }
    return bestCost.entries.map { it.key to it.value }
}

internal fun segScore(seg: Seg): Int {
    return seg.parts.withIndex().sumOf { (index, part) ->
        val complete = !(seg.partial && index == seg.parts.lastIndex)
        if (complete) part.length * part.length else part.length
    }
}
