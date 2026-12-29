package dev.cheng.keyboard.engine

import dev.cheng.keyboard.model.LexRow
import dev.cheng.keyboard.model.Lexicon
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets

/**
 * Memory-mapped, zero-copy read-only binary lexicon (format MBLX v1).
 *
 * All binary-search comparisons run directly over the backing [ByteBuffer] using absolute indexed
 * reads (thread-safe, zero String allocation). [LexRow] instances are materialized only for the
 * winning Top-K results.
 */
class BinaryLexicon private constructor(
    private val buf: ByteBuffer,
    private val channel: FileChannel?,
    private val raf: RandomAccessFile?,
) : Lexicon, Closeable {

    val entryCount: Int
    val syllableCount: Int
    private val nsyOffsets = IntArray(NSY_OFFSETS_LEN)
    private val syllables: Array<String>
    private val syllableBytes: Array<ByteArray>
    private val freqsOffset: Int
    private val recordOffsetsOffset: Int
    private val idxLettersOffset: Int
    private val idxInitialsOffset: Int
    private val idxTextOffset: Int
    private val blobOffset: Int

    init {
        buf.order(ByteOrder.LITTLE_ENDIAN)
        require(buf.capacity() >= HEADER_SIZE) { "Binary lexicon truncated: ${buf.capacity()}" }
        require(
            buf.get(0) == 'M'.code.toByte() &&
                buf.get(1) == 'B'.code.toByte() &&
                buf.get(2) == 'L'.code.toByte() &&
                buf.get(3) == 'X'.code.toByte(),
        ) { "Invalid binary lexicon magic" }
        val version = buf.getInt(4)
        require(version == FORMAT_VERSION) { "Unsupported binary lexicon version: $version" }
        entryCount = buf.getInt(8)
        syllableCount = buf.getInt(12)
        for (i in 0 until NSY_OFFSETS_LEN) {
            nsyOffsets[i] = buf.getInt(16 + i * 4)
        }
        var pos = HEADER_SIZE
        syllables = Array(syllableCount) { "" }
        syllableBytes = Array(syllableCount) { EMPTY_BYTES }
        for (i in 0 until syllableCount) {
            val len = buf.get(pos).toInt() and 0xFF
            pos++
            val bytes = ByteArray(len)
            for (j in 0 until len) {
                bytes[j] = buf.get(pos + j)
            }
            pos += len
            syllableBytes[i] = bytes
            syllables[i] = String(bytes, StandardCharsets.US_ASCII)
        }
        val aligned = (pos + 3) and 3.inv()
        freqsOffset = aligned
        recordOffsetsOffset = freqsOffset + entryCount * 4
        idxLettersOffset = recordOffsetsOffset + entryCount * 4
        idxInitialsOffset = idxLettersOffset + entryCount * 4
        idxTextOffset = idxInitialsOffset + entryCount * 4
        blobOffset = idxTextOffset + entryCount * 4
        require(blobOffset <= buf.capacity()) { "Binary lexicon truncated before record blob" }
    }

    override fun close() {
        runCatching { channel?.close() }
        runCatching { raf?.close() }
    }

    override fun exact(letters: String, limit: Int): List<LexRow> {
        if (letters.isEmpty() || limit <= 0 || entryCount == 0) return emptyList()
        val key = asciiBytes(letters) ?: return emptyList()
        var pos = lowerBoundLetters(key)
        val out = ArrayList<LexRow>(minOf(limit, 16))
        while (pos < entryCount && out.size < limit) {
            val id = idxLetters(pos)
            if (compareLetters(id, key, prefixOnly = false) != 0) break
            out += readRow(id)
            pos++
        }
        return out
    }

    override fun prefixed(letters: String, limit: Int): List<LexRow> {
        if (letters.isEmpty() || limit <= 0 || entryCount == 0) return emptyList()
        val key = asciiBytes(letters) ?: return emptyList()
        var pos = lowerBoundLetters(key)
        val top = TopK(limit)
        while (pos < entryCount) {
            val id = idxLetters(pos)
            val prefixCmp = compareLetters(id, key, prefixOnly = true)
            if (prefixCmp != 0) break
            if (lettersLength(id) > key.size) {
                top.offer(id, freqOf(id))
            }
            pos++
        }
        return top.toRows()
    }

    override fun charsStarting(syllablePrefix: String, limit: Int): List<LexRow> {
        if (syllablePrefix.isEmpty() || limit <= 0 || entryCount == 0) return emptyList()
        val key = asciiBytes(syllablePrefix) ?: return emptyList()
        val start = nsyOffsets[1]
        val end = nsyOffsets[2]
        if (start >= end) return emptyList()
        var pos = lowerBoundSyllables(start, end, key)
        val top = TopK(limit)
        while (pos < end) {
            if (compareSyllables(pos, key, prefixOnly = true) != 0) break
            top.offer(pos, freqOf(pos))
            pos++
        }
        return top.toRows()
    }

    override fun spelling(syllables: String, limit: Int): List<LexRow> {
        if (syllables.isBlank() || limit <= 0 || entryCount == 0) return emptyList()
        val count = syllables.count { it == ' ' } + 1
        if (count !in 1..MAX_NSY) return emptyList()
        val key = asciiBytes(syllables) ?: return emptyList()
        val start = nsyOffsets[count]
        val end = nsyOffsets[count + 1]
        if (start >= end) return emptyList()
        var pos = lowerBoundSyllables(start, end, key)
        val out = ArrayList<LexRow>(minOf(limit, 16))
        while (pos < end && out.size < limit) {
            if (compareSyllables(pos, key, prefixOnly = false) != 0) break
            out += readRow(pos)
            pos++
        }
        return out
    }

    override fun spellingStarting(prefix: String, nsy: Int, limit: Int): List<LexRow> {
        if (prefix.isBlank() || nsy !in 1..MAX_NSY || limit <= 0 || entryCount == 0) return emptyList()
        val key = asciiBytes(prefix) ?: return emptyList()
        val start = nsyOffsets[nsy]
        val end = nsyOffsets[nsy + 1]
        if (start >= end) return emptyList()
        var pos = lowerBoundSyllables(start, end, key)
        val top = TopK(limit)
        while (pos < end) {
            if (compareSyllables(pos, key, prefixOnly = true) != 0) break
            top.offer(pos, freqOf(pos))
            pos++
        }
        return top.toRows()
    }

    override fun byInitials(prefix: String, limit: Int, exactOnly: Boolean): List<LexRow> {
        if (prefix.isEmpty() || limit <= 0 || entryCount == 0) return emptyList()
        val key = asciiBytes(prefix) ?: return emptyList()
        var pos = lowerBoundInitials(key)
        val exact = ArrayList<LexRow>(minOf(limit, 32))
        val exactSeen = HashSet<String>()
        val longerTop = if (exactOnly) null else TopK(limit * 2)
        while (pos < entryCount) {
            val id = idxInitials(pos)
            val prefixCmp = compareInitials(id, key, prefixOnly = true)
            if (prefixCmp != 0) break
            val nsy = nsyOf(id)
            if (nsy == key.size) {
                if (exact.size < limit) {
                    val row = readRow(id)
                    if (exactSeen.add(row.text)) exact += row
                }
            } else if (longerTop != null && nsy > key.size) {
                longerTop.offer(id, freqOf(id))
            }
            pos++
        }
        if (exactOnly || exact.size >= limit || longerTop == null) {
            return exact
        }
        for (row in longerTop.toRows()) {
            if (exact.size >= limit) break
            if (exactSeen.add(row.text)) exact += row
        }
        return exact
    }

    override fun phrasesStarting(text: String, limit: Int): List<LexRow> {
        if (text.isEmpty() || limit <= 0 || entryCount == 0) return emptyList()
        val key = text.toByteArray(StandardCharsets.UTF_8)
        var pos = lowerBoundText(key)
        val top = TopK(limit)
        while (pos < entryCount) {
            val id = idxText(pos)
            if (compareTextUtf8(id, key, prefixOnly = true) != 0) break
            if (textByteLen(id) > key.size) {
                top.offer(id, freqOf(id))
            }
            pos++
        }
        return top.toRows()
    }

    override fun phraseFreqs(texts: Collection<String>): Map<String, Int> {
        if (texts.isEmpty() || entryCount == 0) return emptyMap()
        val out = HashMap<String, Int>(texts.size)
        for (text in texts) {
            if (text.isEmpty() || out.containsKey(text)) continue
            val key = text.toByteArray(StandardCharsets.UTF_8)
            val pos = lowerBoundText(key)
            if (pos < entryCount) {
                val id = idxText(pos)
                if (compareTextUtf8(id, key, prefixOnly = false) == 0) {
                    out[text] = freqOf(id)
                }
            }
        }
        return out
    }

    /** Iterates every entry in primary table order (used by offline tests and mining tools). */
    fun forEachEntry(action: (row: LexRow, initials: String, nsy: Int) -> Unit) {
        for (id in 0 until entryCount) {
            val row = readRow(id)
            val nsy = nsyOf(id)
            val initials = initialsOfEntry(id)
            action(row, initials, nsy)
        }
    }

    fun allRows(): List<LexRow> {
        val out = ArrayList<LexRow>(entryCount)
        for (id in 0 until entryCount) out += readRow(id)
        return out
    }

    /**
     * Collects top-frequency pinyin letter strings (1–4 syllables) directly from the mmap index
     * without allocating text strings, for fast frequency-weighted Glide Typing decoding.
     */
    fun topGlidePinyinVocab(limit: Int = 8_000): List<Pair<String, Int>> {
        if (entryCount == 0 || limit <= 0) return emptyList()
        val start = nsyOffsets[1].coerceIn(0, entryCount)
        val end = nsyOffsets[5].coerceIn(start, entryCount)
        val byLetters = HashMap<String, Int>(limit * 2)
        val sb = StringBuilder(24)
        for (id in start until end) {
            val freq = freqOf(id)
            if (freq <= 0) continue
            val rec = recordPos(id)
            val textLen = buf.get(rec).toInt() and 0xFF
            val nsyPos = rec + 1 + textLen
            val nsy = buf.get(nsyPos).toInt() and 0xFF
            if (nsy !in 1..4) continue
            sb.setLength(0)
            var p = nsyPos + 1
            for (i in 0 until nsy) {
                val sid = buf.getShort(p).toInt() and 0xFFFF
                p += 2
                sb.append(syllables[sid])
            }
            if (sb.length < 2) continue
            val letters = sb.toString()
            val prev = byLetters[letters]
            if (prev == null || freq > prev) byLetters[letters] = freq
        }
        return byLetters.entries
            .sortedByDescending { it.value }
            .take(limit)
            .map { it.key to it.value }
    }

    fun initialsOfEntry(id: Int): String {
        val rec = recordPos(id)
        val textLen = buf.get(rec).toInt() and 0xFF
        val nsyPos = rec + 1 + textLen
        val nsy = buf.get(nsyPos).toInt() and 0xFF
        val chars = CharArray(nsy)
        var p = nsyPos + 1
        for (i in 0 until nsy) {
            val sid = buf.getShort(p).toInt() and 0xFFFF
            p += 2
            chars[i] = syllableBytes[sid][0].toInt().toChar()
        }
        return String(chars)
    }

    fun readRow(id: Int): LexRow {
        val rec = recordPos(id)
        val textLen = buf.get(rec).toInt() and 0xFF
        val textBytes = ByteArray(textLen)
        val textStart = rec + 1
        for (i in 0 until textLen) {
            textBytes[i] = buf.get(textStart + i)
        }
        val text = String(textBytes, StandardCharsets.UTF_8)
        val nsyPos = textStart + textLen
        val nsy = buf.get(nsyPos).toInt() and 0xFF
        val freq = freqOf(id)
        if (nsy == 1) {
            val sid = buf.getShort(nsyPos + 1).toInt() and 0xFFFF
            val syl = syllables[sid]
            return LexRow(text, syl, syl, freq)
        }
        var totalLetters = 0
        var p = nsyPos + 1
        val syls = arrayOfNulls<String>(nsy)
        for (i in 0 until nsy) {
            val sid = buf.getShort(p).toInt() and 0xFFFF
            p += 2
            val s = syllables[sid]
            syls[i] = s
            totalLetters += s.length
        }
        val sylSb = StringBuilder(totalLetters + nsy - 1)
        val letSb = StringBuilder(totalLetters)
        for (i in 0 until nsy) {
            if (i > 0) sylSb.append(' ')
            val s = syls[i]!!
            sylSb.append(s)
            letSb.append(s)
        }
        return LexRow(text, sylSb.toString(), letSb.toString(), freq)
    }

    private fun freqOf(id: Int): Int = buf.getInt(freqsOffset + id * 4)

    private fun recordPos(id: Int): Int = blobOffset + buf.getInt(recordOffsetsOffset + id * 4)

    private fun idxLetters(pos: Int): Int = buf.getInt(idxLettersOffset + pos * 4)

    private fun idxInitials(pos: Int): Int = buf.getInt(idxInitialsOffset + pos * 4)

    private fun idxText(pos: Int): Int = buf.getInt(idxTextOffset + pos * 4)

    private fun textByteLen(id: Int): Int = buf.get(recordPos(id)).toInt() and 0xFF

    private fun nsyOf(id: Int): Int {
        val rec = recordPos(id)
        val textLen = buf.get(rec).toInt() and 0xFF
        return buf.get(rec + 1 + textLen).toInt() and 0xFF
    }

    private fun lettersLength(id: Int): Int {
        val rec = recordPos(id)
        val textLen = buf.get(rec).toInt() and 0xFF
        val nsyPos = rec + 1 + textLen
        val nsy = buf.get(nsyPos).toInt() and 0xFF
        var len = 0
        var p = nsyPos + 1
        for (i in 0 until nsy) {
            val sid = buf.getShort(p).toInt() and 0xFFFF
            p += 2
            len += syllableBytes[sid].size
        }
        return len
    }

    private fun lowerBoundLetters(key: ByteArray): Int {
        var lo = 0
        var hi = entryCount
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (compareLetters(idxLetters(mid), key, prefixOnly = false) < 0) {
                lo = mid + 1
            } else {
                hi = mid
            }
        }
        return lo
    }

    private fun lowerBoundInitials(key: ByteArray): Int {
        var lo = 0
        var hi = entryCount
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (compareInitials(idxInitials(mid), key, prefixOnly = false) < 0) {
                lo = mid + 1
            } else {
                hi = mid
            }
        }
        return lo
    }

    private fun lowerBoundSyllables(start: Int, end: Int, key: ByteArray): Int {
        var lo = start
        var hi = end
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (compareSyllables(mid, key, prefixOnly = false) < 0) {
                lo = mid + 1
            } else {
                hi = mid
            }
        }
        return lo
    }

    private fun lowerBoundText(key: ByteArray): Int {
        var lo = 0
        var hi = entryCount
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (compareTextUtf8(idxText(mid), key, prefixOnly = false) < 0) {
                lo = mid + 1
            } else {
                hi = mid
            }
        }
        return lo
    }

    private fun compareLetters(id: Int, key: ByteArray, prefixOnly: Boolean): Int {
        val rec = recordPos(id)
        val textLen = buf.get(rec).toInt() and 0xFF
        val nsyPos = rec + 1 + textLen
        val nsy = buf.get(nsyPos).toInt() and 0xFF
        var p = nsyPos + 1
        var k = 0
        val kLen = key.size
        for (i in 0 until nsy) {
            val sid = buf.getShort(p).toInt() and 0xFFFF
            p += 2
            val sb = syllableBytes[sid]
            for (j in sb.indices) {
                if (k == kLen) return if (prefixOnly) 0 else 1
                val a = sb[j].toInt() and 0xFF
                val b = key[k].toInt() and 0xFF
                if (a != b) return a - b
                k++
            }
        }
        return if (k == kLen) 0 else -1
    }

    private fun compareInitials(id: Int, key: ByteArray, prefixOnly: Boolean): Int {
        val rec = recordPos(id)
        val textLen = buf.get(rec).toInt() and 0xFF
        val nsyPos = rec + 1 + textLen
        val nsy = buf.get(nsyPos).toInt() and 0xFF
        var p = nsyPos + 1
        val kLen = key.size
        val common = minOf(nsy, kLen)
        for (i in 0 until common) {
            val sid = buf.getShort(p).toInt() and 0xFFFF
            p += 2
            val a = syllableBytes[sid][0].toInt() and 0xFF
            val b = key[i].toInt() and 0xFF
            if (a != b) return a - b
        }
        return when {
            nsy == kLen -> 0
            nsy > kLen -> if (prefixOnly) 0 else 1
            else -> -1
        }
    }

    private fun compareSyllables(id: Int, key: ByteArray, prefixOnly: Boolean): Int {
        val rec = recordPos(id)
        val textLen = buf.get(rec).toInt() and 0xFF
        val nsyPos = rec + 1 + textLen
        val nsy = buf.get(nsyPos).toInt() and 0xFF
        var p = nsyPos + 1
        var k = 0
        val kLen = key.size
        for (i in 0 until nsy) {
            if (i > 0) {
                if (k == kLen) return if (prefixOnly) 0 else 1
                val b = key[k].toInt() and 0xFF
                if (SPACE_BYTE != b) return SPACE_BYTE - b
                k++
            }
            val sid = buf.getShort(p).toInt() and 0xFFFF
            p += 2
            val sb = syllableBytes[sid]
            for (j in sb.indices) {
                if (k == kLen) return if (prefixOnly) 0 else 1
                val a = sb[j].toInt() and 0xFF
                val b = key[k].toInt() and 0xFF
                if (a != b) return a - b
                k++
            }
        }
        return if (k == kLen) 0 else -1
    }

    private fun compareTextUtf8(id: Int, key: ByteArray, prefixOnly: Boolean): Int {
        val rec = recordPos(id)
        val textLen = buf.get(rec).toInt() and 0xFF
        val textStart = rec + 1
        val kLen = key.size
        val common = minOf(textLen, kLen)
        for (i in 0 until common) {
            val a = buf.get(textStart + i).toInt() and 0xFF
            val b = key[i].toInt() and 0xFF
            if (a != b) return a - b
        }
        return when {
            textLen == kLen -> 0
            textLen > kLen -> if (prefixOnly) 0 else 1
            else -> -1
        }
    }

    private inner class TopK(private val capacity: Int) {
        private val ids = IntArray(capacity)
        private val freqs = IntArray(capacity)
        private var size = 0
        private var minIdx = 0
        private var minFreq = Int.MAX_VALUE

        fun offer(id: Int, freq: Int) {
            if (capacity <= 0) return
            if (size < capacity) {
                ids[size] = id
                freqs[size] = freq
                if (freq < minFreq) {
                    minFreq = freq
                    minIdx = size
                }
                size++
            } else if (freq > minFreq) {
                ids[minIdx] = id
                freqs[minIdx] = freq
                var nextMinFreq = freqs[0]
                var nextMinIdx = 0
                for (i in 1 until size) {
                    if (freqs[i] < nextMinFreq) {
                        nextMinFreq = freqs[i]
                        nextMinIdx = i
                    }
                }
                minFreq = nextMinFreq
                minIdx = nextMinIdx
            }
        }

        fun toRows(): List<LexRow> {
            if (size == 0) return emptyList()
            val out = ArrayList<LexRow>(size)
            for (i in 0 until size) out += readRow(ids[i])
            if (out.size > 1) out.sortByDescending { it.freq }
            return out
        }
    }

    companion object {
        const val HEADER_SIZE = 88
        const val FORMAT_VERSION = 1
        const val MAX_NSY = 16
        const val NSY_OFFSETS_LEN = 18
        private const val SPACE_BYTE = ' '.code
        private val EMPTY_BYTES = ByteArray(0)

        fun open(file: File): BinaryLexicon {
            val raf = RandomAccessFile(file, "r")
            val channel = raf.channel
            val mapped = channel.map(FileChannel.MapMode.READ_ONLY, 0L, channel.size())
            return BinaryLexicon(mapped, channel, raf)
        }

        fun fromBytes(bytes: ByteArray): BinaryLexicon =
            BinaryLexicon(ByteBuffer.wrap(bytes), null, null)

        private fun asciiBytes(text: String): ByteArray? {
            val out = ByteArray(text.length)
            for (i in text.indices) {
                val c = text[i].code
                if (c > 127) return null
                out[i] = c.toByte()
            }
            return out
        }
    }
}
