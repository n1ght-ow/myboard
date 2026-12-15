package dev.cheng.keyboard

import dev.cheng.keyboard.engine.ChineseNgram
import dev.cheng.keyboard.engine.LatinDecoder
import dev.cheng.keyboard.model.LexRow
import dev.cheng.keyboard.model.Lexicon
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPInputStream

data class FullEntry(
    val row: LexRow,
    val initials: String,
    val nsy: Int,
)

/**
 * Pure-JVM indexed Lexicon backed directly by app/src/main/assets/dict/lexicon.db,
 * matching SqliteLexicon query semantics without requiring the Android SQLite runtime.
 */
class IndexedSqliteLexicon(entries: List<FullEntry>) : Lexicon {
    private val byLettersExact = HashMap<String, MutableList<LexRow>>(262_144)
    private val bySpelling = HashMap<String, MutableList<LexRow>>(327_680)
    private val byInitialsExact = HashMap<String, MutableList<LexRow>>(131_072)
    private val maxFreqByText = HashMap<String, Int>(600_000)

    private val sortedByLetters: Array<LexRow>
    private val sortedByText: Array<LexRow>
    private val sortedByInitials: Array<FullEntry>
    private val singleSylBySyl: Array<LexRow>
    private val byNsySortedBySyl = HashMap<Int, Array<LexRow>>()

    val allEntries: List<FullEntry> = entries

    init {
        val singleList = ArrayList<LexRow>(20_000)
        val nsyBuckets = HashMap<Int, MutableList<LexRow>>()
        for (e in entries) {
            val r = e.row
            byLettersExact.getOrPut(r.letters) { ArrayList(2) }.add(r)
            val sylCount = r.syllables.count { it == ' ' } + 1
            if (sylCount == e.nsy) {
                bySpelling.getOrPut(r.syllables) { ArrayList(2) }.add(r)
            }
            byInitialsExact.getOrPut(e.initials) { ArrayList(2) }.add(r)
            val prevMax = maxFreqByText[r.text] ?: Int.MIN_VALUE
            if (r.freq > prevMax) maxFreqByText[r.text] = r.freq
            if (e.nsy == 1) singleList += r
            nsyBuckets.getOrPut(e.nsy) { ArrayList() }.add(r)
        }
        val freqDesc = Comparator<LexRow> { a, b -> b.freq.compareTo(a.freq) }
        for (list in byLettersExact.values) if (list.size > 1) list.sortWith(freqDesc)
        for (list in bySpelling.values) if (list.size > 1) list.sortWith(freqDesc)
        for (list in byInitialsExact.values) if (list.size > 1) list.sortWith(freqDesc)

        sortedByLetters = Array(entries.size) { entries[it].row }
        sortedByLetters.sortWith { a, b ->
            val c = a.letters.compareTo(b.letters)
            if (c != 0) c else b.freq.compareTo(a.freq)
        }

        sortedByText = Array(entries.size) { entries[it].row }
        sortedByText.sortWith { a, b ->
            val c = a.text.compareTo(b.text)
            if (c != 0) c else b.freq.compareTo(a.freq)
        }

        sortedByInitials = entries.toTypedArray()
        sortedByInitials.sortWith { a, b ->
            val c = a.initials.compareTo(b.initials)
            if (c != 0) c else b.row.freq.compareTo(a.row.freq)
        }

        singleSylBySyl = singleList.toTypedArray()
        singleSylBySyl.sortWith { a, b ->
            val c = a.syllables.compareTo(b.syllables)
            if (c != 0) c else b.freq.compareTo(a.freq)
        }

        for ((nsy, list) in nsyBuckets) {
            val arr = list.toTypedArray()
            arr.sortWith { a, b ->
                val c = a.syllables.compareTo(b.syllables)
                if (c != 0) c else b.freq.compareTo(a.freq)
            }
            byNsySortedBySyl[nsy] = arr
        }
    }

    override fun exact(letters: String, limit: Int): List<LexRow> =
        byLettersExact[letters]?.take(limit).orEmpty()

    override fun prefixed(letters: String, limit: Int): List<LexRow> {
        if (letters.isEmpty() || limit <= 0) return emptyList()
        var lo = lowerBoundLetters(sortedByLetters, letters)
        val collected = ArrayList<LexRow>(64)
        while (lo < sortedByLetters.size) {
            val row = sortedByLetters[lo]
            if (!row.letters.startsWith(letters)) break
            if (row.letters.length > letters.length) collected += row
            lo++
        }
        collected.sortByDescending { it.freq }
        return collected.take(limit)
    }

    override fun charsStarting(syllablePrefix: String, limit: Int): List<LexRow> {
        if (syllablePrefix.isEmpty() || limit <= 0) return emptyList()
        var lo = lowerBoundSyl(singleSylBySyl, syllablePrefix)
        val collected = ArrayList<LexRow>(64)
        while (lo < singleSylBySyl.size) {
            val row = singleSylBySyl[lo]
            if (!row.syllables.startsWith(syllablePrefix)) break
            collected += row
            lo++
        }
        collected.sortByDescending { it.freq }
        return collected.take(limit)
    }

    override fun spelling(syllables: String, limit: Int): List<LexRow> {
        if (syllables.isBlank() || limit <= 0) return emptyList()
        return bySpelling[syllables]?.take(limit).orEmpty()
    }

    override fun spellingStarting(prefix: String, nsy: Int, limit: Int): List<LexRow> {
        if (prefix.isBlank() || nsy < 1 || limit <= 0) return emptyList()
        val arr = byNsySortedBySyl[nsy] ?: return emptyList()
        var lo = lowerBoundSyl(arr, prefix)
        val collected = ArrayList<LexRow>(64)
        while (lo < arr.size) {
            val row = arr[lo]
            if (!row.syllables.startsWith(prefix)) break
            collected += row
            lo++
        }
        collected.sortByDescending { it.freq }
        return collected.take(limit)
    }

    override fun byInitials(prefix: String, limit: Int, exactOnly: Boolean): List<LexRow> {
        if (prefix.isEmpty() || limit <= 0) return emptyList()
        val exact = byInitialsExact[prefix]?.take(limit).orEmpty().distinctBy { it.text }
        if (exactOnly || exact.size >= limit) return exact.take(limit)
        var lo = lowerBoundInit(sortedByInitials, prefix)
        val longer = ArrayList<LexRow>(128)
        while (lo < sortedByInitials.size) {
            val e = sortedByInitials[lo]
            if (!e.initials.startsWith(prefix)) break
            if (e.initials.length > prefix.length) longer += e.row
            lo++
        }
        longer.sortByDescending { it.freq }
        return (exact + longer.take(limit)).distinctBy { it.text }.take(limit)
    }

    override fun phrasesStarting(text: String, limit: Int): List<LexRow> {
        if (text.isEmpty() || limit <= 0) return emptyList()
        var lo = lowerBoundText(sortedByText, text)
        val collected = ArrayList<LexRow>(64)
        while (lo < sortedByText.size) {
            val row = sortedByText[lo]
            if (!row.text.startsWith(text)) break
            if (row.text.length > text.length) collected += row
            lo++
        }
        collected.sortByDescending { it.freq }
        return collected.take(limit)
    }

    override fun phraseFreqs(texts: Collection<String>): Map<String, Int> {
        if (texts.isEmpty()) return emptyMap()
        val out = HashMap<String, Int>(texts.size)
        for (t in texts) {
            if (t.isEmpty()) continue
            val f = maxFreqByText[t] ?: continue
            out[t] = f
        }
        return out
    }

    private fun lowerBoundLetters(arr: Array<LexRow>, key: String): Int {
        var l = 0
        var r = arr.size
        while (l < r) {
            val m = (l + r) ushr 1
            if (arr[m].letters < key) l = m + 1 else r = m
        }
        return l
    }

    private fun lowerBoundSyl(arr: Array<LexRow>, key: String): Int {
        var l = 0
        var r = arr.size
        while (l < r) {
            val m = (l + r) ushr 1
            if (arr[m].syllables < key) l = m + 1 else r = m
        }
        return l
    }

    private fun lowerBoundText(arr: Array<LexRow>, key: String): Int {
        var l = 0
        var r = arr.size
        while (l < r) {
            val m = (l + r) ushr 1
            if (arr[m].text < key) l = m + 1 else r = m
        }
        return l
    }

    private fun lowerBoundInit(arr: Array<FullEntry>, key: String): Int {
        var l = 0
        var r = arr.size
        while (l < r) {
            val m = (l + r) ushr 1
            if (arr[m].initials < key) l = m + 1 else r = m
        }
        return l
    }
}

class LexiconTestEnv(
    val syllables: Set<String>,
    val lexicon: IndexedSqliteLexicon,
    val latin: LatinDecoder,
    val ngram: ChineseNgram,
) {
    companion object {
        val shared: LexiconTestEnv by lazy { build() }

        private fun resolveAsset(relPath: String): File {
            val direct = File("src/main/assets/$relPath")
            if (direct.isFile) return direct
            val fromRoot = File("app/src/main/assets/$relPath")
            if (fromRoot.isFile) return fromRoot
            error("Asset not found: $relPath (cwd=${File(".").absolutePath})")
        }

        private fun readSqliteEntries(dbFile: File): List<FullEntry> {
            val data = dbFile.readBytes()
            val rawPageSize = ((data[16].toInt() and 0xFF) shl 8) or (data[17].toInt() and 0xFF)
            val pageSize = if (rawPageSize == 1) 65536 else rawPageSize
            val out = ArrayList<FullEntry>(700_000)

            var varintNextPos = 0
            fun readVarint(pos: Int): Long {
                var v = 0L
                for (i in 0 until 8) {
                    val b = data[pos + i].toInt() and 0xFF
                    v = (v shl 7) or (b and 0x7F).toLong()
                    if ((b and 0x80) == 0) {
                        varintNextPos = pos + i + 1
                        return v
                    }
                }
                val b = data[pos + 8].toInt() and 0xFF
                varintNextPos = pos + 9
                return (v shl 8) or b.toLong()
            }

            fun u16(pos: Int): Int = ((data[pos].toInt() and 0xFF) shl 8) or (data[pos + 1].toInt() and 0xFF)
            fun u32(pos: Int): Int =
                ((data[pos].toInt() and 0xFF) shl 24) or
                    ((data[pos + 1].toInt() and 0xFF) shl 16) or
                    ((data[pos + 2].toInt() and 0xFF) shl 8) or
                    (data[pos + 3].toInt() and 0xFF)

            fun readInt(pos: Int, serialType: Int): Pair<Int, Int> = when (serialType) {
                0, 8 -> 0 to pos
                9 -> 1 to pos
                1 -> data[pos].toInt() to (pos + 1)
                2 -> ((data[pos].toInt() shl 8) or (data[pos + 1].toInt() and 0xFF)) to (pos + 2)
                3 -> (
                    (data[pos].toInt() shl 16) or
                        ((data[pos + 1].toInt() and 0xFF) shl 8) or
                        (data[pos + 2].toInt() and 0xFF)
                    ) to (pos + 3)
                4 -> u32(pos) to (pos + 4)
                else -> error("Unsupported int serialType=$serialType")
            }

            fun visit(pageNo: Int) {
                val base = (pageNo - 1) * pageSize
                val hdr = if (pageNo == 1) base + 100 else base
                val pageType = data[hdr].toInt() and 0xFF
                val nCells = u16(hdr + 3)
                if (pageType == 0x05) {
                    val ptrBase = hdr + 12
                    for (i in 0 until nCells) {
                        val cellOff = base + u16(ptrBase + i * 2)
                        visit(u32(cellOff))
                    }
                    visit(u32(hdr + 8))
                } else if (pageType == 0x0D) {
                    val ptrBase = hdr + 8
                    val st = IntArray(6)
                    for (i in 0 until nCells) {
                        var p = base + u16(ptrBase + i * 2)
                        readVarint(p); p = varintNextPos
                        readVarint(p); p = varintNextPos
                        val hdrStart = p
                        val hdrLen = readVarint(p).toInt(); p = varintNextPos
                        val hdrEnd = hdrStart + hdrLen
                        var col = 0
                        while (p < hdrEnd && col < 6) {
                            st[col++] = readVarint(p).toInt()
                            p = varintNextPos
                        }
                        val textLen = (st[0] - 13) shr 1
                        val text = String(data, p, textLen, StandardCharsets.UTF_8); p += textLen
                        val sylLen = (st[1] - 13) shr 1
                        val syl = String(data, p, sylLen, StandardCharsets.US_ASCII); p += sylLen
                        val letLen = (st[2] - 13) shr 1
                        val letters = String(data, p, letLen, StandardCharsets.US_ASCII); p += letLen
                        val initLen = (st[3] - 13) shr 1
                        val initials = String(data, p, initLen, StandardCharsets.US_ASCII); p += initLen
                        val (freq, pAfterFreq) = readInt(p, st[4])
                        val (nsy, _) = readInt(pAfterFreq, st[5])
                        out += FullEntry(LexRow(text, syl, letters, freq), initials, nsy)
                    }
                } else {
                    error("Unexpected B-tree page type: $pageType")
                }
            }

            visit(2)
            return out
        }

        private fun build(): LexiconTestEnv {
            val syllables = resolveAsset("dict/syllables.txt").readLines(StandardCharsets.UTF_8)
                .map { it.replace("\uFEFF", "").trim().lowercase() }
                .filter { it.isNotEmpty() && it.all { c -> c in 'a'..'z' } }
                .toSet()
            val entries = readSqliteEntries(resolveAsset("dict/lexicon.db"))
            val lexicon = IndexedSqliteLexicon(entries)
            val latin = LatinDecoder()
            GZIPInputStream(resolveAsset("dict/english.tsv.gz").inputStream()).bufferedReader(StandardCharsets.UTF_8).use { reader ->
                latin.load(
                    reader.lineSequence().mapNotNull { line ->
                        val tab = line.indexOf('\t')
                        if (tab <= 0) return@mapNotNull null
                        val freq = line.substring(tab + 1).trim().toIntOrNull() ?: return@mapNotNull null
                        line.substring(0, tab) to freq
                    },
                )
            }
            val ngram = GZIPInputStream(resolveAsset("dict/ngrams.tsv.gz").inputStream()).bufferedReader(StandardCharsets.UTF_8).use { reader ->
                ChineseNgram.parse(reader.lineSequence())
            }
            return LexiconTestEnv(syllables, lexicon, latin, ngram)
        }
    }
}
