package dev.cheng.keyboard.engine

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets
import kotlin.math.ln

/**
 * Memory-mapped, zero-copy real-corpus Chinese 1/2/3-gram language model (MBLM v1 and v2).
 *
 * MBLM v2 compacts bigrams to 4 bytes/entry (18-bit id2 + 7-bit p2 codebook + 7-bit b2 codebook)
 * and trigrams to CSR 4 bytes/entry indexed by parent bigram index (18-bit id3 + 8-bit p3 codebook).
 * All lookups use absolute indexed reads on [ByteBuffer] (thread-safe, zero String allocation
 * during binary search). Out-of-vocabulary words return `0.0` gain so custom dictionary packs
 * and user-learned words are never penalized.
 */
class BinaryLM private constructor(
    private val buf: ByteBuffer?,
    private val channel: FileChannel?,
    private val raf: RandomAccessFile?,
) : Closeable {

    val formatVersion: Int
    val vocabCount: Int
    val bigramCount: Int
    val trigramCount: Int
    val triParentCount: Int
    private val wordOffsetsOff: Int
    private val wordBlobOff: Int
    private val uniProbOff: Int
    private val uniBoOff: Int
    private val bigramOffsetsOff: Int
    private val bigramEntriesOff: Int
    // v1 offsets
    private val triKeysOff: Int
    private val triProbsOff: Int
    // v2 offsets & codebooks
    private val triParentsOff: Int
    private val triOffsetsOff: Int
    private val triEntriesOff: Int
    private val biProbCb: FloatArray
    private val biBoCb: FloatArray
    private val triProbCb: FloatArray

    val isEmpty: Boolean get() = vocabCount == 0 || buf == null

    init {
        if (buf == null) {
            formatVersion = 0
            vocabCount = 0
            bigramCount = 0
            trigramCount = 0
            triParentCount = 0
            wordOffsetsOff = 0
            wordBlobOff = 0
            uniProbOff = 0
            uniBoOff = 0
            bigramOffsetsOff = 0
            bigramEntriesOff = 0
            triKeysOff = 0
            triProbsOff = 0
            triParentsOff = 0
            triOffsetsOff = 0
            triEntriesOff = 0
            biProbCb = EMPTY_FLOATS
            biBoCb = EMPTY_FLOATS
            triProbCb = EMPTY_FLOATS
        } else {
            buf.order(ByteOrder.LITTLE_ENDIAN)
            require(buf.capacity() >= HEADER_SIZE_V1) { "BinaryLM truncated: ${buf.capacity()}" }
            require(
                buf.get(0) == 'M'.code.toByte() &&
                    buf.get(1) == 'B'.code.toByte() &&
                    buf.get(2) == 'L'.code.toByte() &&
                    buf.get(3) == 'M'.code.toByte(),
            ) { "Invalid BinaryLM magic" }
            val version = buf.getInt(4)
            formatVersion = version
            when (version) {
                FORMAT_VERSION_V1 -> {
                    vocabCount = buf.getInt(8)
                    bigramCount = buf.getInt(12)
                    trigramCount = buf.getInt(16)
                    triParentCount = 0
                    wordOffsetsOff = buf.getInt(20)
                    wordBlobOff = buf.getInt(24)
                    uniProbOff = buf.getInt(28)
                    uniBoOff = buf.getInt(32)
                    bigramOffsetsOff = buf.getInt(36)
                    bigramEntriesOff = buf.getInt(40)
                    triKeysOff = buf.getInt(44)
                    triProbsOff = buf.getInt(48)
                    triParentsOff = 0
                    triOffsetsOff = 0
                    triEntriesOff = 0
                    biProbCb = EMPTY_FLOATS
                    biBoCb = EMPTY_FLOATS
                    triProbCb = EMPTY_FLOATS
                    require(triProbsOff + trigramCount * 2 <= buf.capacity()) { "BinaryLM v1 data truncated" }
                }
                FORMAT_VERSION_V2 -> {
                    require(buf.capacity() >= HEADER_SIZE_V2) { "BinaryLM v2 header truncated: ${buf.capacity()}" }
                    vocabCount = buf.getInt(8)
                    bigramCount = buf.getInt(12)
                    trigramCount = buf.getInt(16)
                    triParentCount = buf.getInt(20)
                    wordOffsetsOff = buf.getInt(24)
                    wordBlobOff = buf.getInt(28)
                    uniProbOff = buf.getInt(32)
                    uniBoOff = buf.getInt(36)
                    bigramOffsetsOff = buf.getInt(40)
                    bigramEntriesOff = buf.getInt(44)
                    triKeysOff = 0
                    triProbsOff = 0
                    triParentsOff = buf.getInt(48)
                    triOffsetsOff = buf.getInt(52)
                    triEntriesOff = buf.getInt(56)
                    val codebooksOff = buf.getInt(60)
                    require(codebooksOff + CODEBOOKS_BYTES <= buf.capacity()) { "BinaryLM v2 data truncated" }
                    biProbCb = FloatArray(128) { buf.getFloat(codebooksOff + it * 4) }
                    biBoCb = FloatArray(128) { buf.getFloat(codebooksOff + 512 + it * 4) }
                    triProbCb = FloatArray(256) { buf.getFloat(codebooksOff + 1024 + it * 4) }
                }
                else -> throw IllegalArgumentException("Unsupported BinaryLM version: $version")
            }
        }
    }

    override fun close() {
        runCatching { channel?.close() }
        runCatching { raf?.close() }
    }

    fun wordId(word: String): Int {
        val b = buf ?: return -1
        if (vocabCount == 0 || word.isEmpty()) return -1
        val key = word.toByteArray(StandardCharsets.UTF_8)
        var lo = 0
        var hi = vocabCount - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val cmp = compareWordUtf8(b, mid, key)
            when {
                cmp < 0 -> lo = mid + 1
                cmp > 0 -> hi = mid - 1
                else -> return mid
            }
        }
        return -1
    }

    /**
     * Conditional log-probability gain (in natural-log units, aligned with `ln(freq)`):
     *   gain = clamp((log10 P(word | prev2, prev1) - log10 P(word)) * ln(10), -1.2, 5.6)
     *
     * Returns `0.0` if [word] or [prev1] is OOV so pack/user words are never penalized.
     */
    fun conditionalGain(prev2: String?, prev1: String?, word: String): Double {
        if (isEmpty || prev1.isNullOrEmpty() || word.isEmpty()) return 0.0
        val idW = wordId(word)
        if (idW < 0) return 0.0
        val id1 = wordId(prev1)
        if (id1 < 0) return 0.0
        val id2 = if (!prev2.isNullOrEmpty()) wordId(prev2) else -1
        return conditionalGainById(id2, id1, idW)
    }

    /** Fast path when callers cache [wordId] per decode pass. */
    fun conditionalGainById(id2: Int, id1: Int, idW: Int): Double {
        val b = buf ?: return 0.0
        if (id1 < 0 || idW < 0) return 0.0
        val p1W = uniProb(b, idW)
        val parentBiIdx = if (id2 >= 0) findBigramIndex(b, id2, id1) else -1

        // 1. Try 3-gram (id2, id1, idW)
        if (id2 >= 0 && trigramCount > 0) {
            val p3 = if (formatVersion == FORMAT_VERSION_V2) {
                if (parentBiIdx >= 0) findTrigramProbV2(b, parentBiIdx, idW) else Double.NaN
            } else {
                findTrigramProbV1(b, id2, id1, idW)
            }
            if (!p3.isNaN()) {
                return ((p3 - p1W) * LN10).coerceIn(MIN_GAIN, MAX_GAIN)
            }
        }

        // 2. Backoff to 2-gram (id1, idW), adding bo2(id2, id1) if present
        val biIdx = findBigramIndex(b, id1, idW)
        if (biIdx >= 0) {
            val bo2 = if (parentBiIdx >= 0) bigramBoAt(b, parentBiIdx) else 0.0
            val p2 = bigramProbAt(b, biIdx)
            return ((bo2 + p2 - p1W) * LN10).coerceIn(MIN_GAIN, MAX_GAIN)
        }

        // 3. Backoff to 1-gram: log10 P(w | id1) = bo1(id1) + p1(idW)
        val bo1 = uniBo(b, id1)
        return (bo1 * LN10).coerceIn(MIN_GAIN, 0.0)
    }

    /**
     * Best 2-gram conditional gain across trailing suffixes (length 4..1) of [prev] followed by [next].
     * Returns `0.0` when unseen or out of vocabulary.
     */
    fun bigramGain(prev: String, next: String): Double {
        if (isEmpty || prev.isEmpty() || next.isEmpty()) return 0.0
        val idW = wordId(next)
        if (idW < 0) return 0.0
        val ctx = extractTrailingCjk(prev, maxChars = 4)
        if (ctx.isEmpty()) return 0.0
        val b = buf!!
        val p1W = uniProb(b, idW)
        for (len in minOf(4, ctx.length) downTo 1) {
            val id1 = wordId(ctx.takeLast(len))
            if (id1 < 0) continue
            val biIdx = findBigramIndex(b, id1, idW)
            if (biIdx >= 0) {
                val p2 = bigramProbAt(b, biIdx)
                return ((p2 - p1W) * LN10).coerceIn(MIN_GAIN, MAX_GAIN)
            }
        }
        return 0.0
    }

    /** Ranked real-corpus continuations for the trailing context of [context]. */
    fun nextWords(context: String, limit: Int): List<String> {
        if (isEmpty || context.isEmpty() || limit <= 0) return emptyList()
        val ctx = extractTrailingCjk(context.trim(), maxChars = 4)
        if (ctx.isEmpty()) return emptyList()
        val b = buf!!
        val out = ArrayList<String>(limit)
        val seen = HashSet<String>()
        for (len in minOf(4, ctx.length) downTo 1) {
            val suffix = ctx.takeLast(len)
            val id1 = wordId(suffix)
            if (id1 < 0) continue
            val start = b.getInt(bigramOffsetsOff + id1 * 4)
            val end = b.getInt(bigramOffsetsOff + (id1 + 1) * 4)
            if (start >= end) continue
            val candidates = ArrayList<Int>(end - start)
            for (idx in start until end) candidates += idx
            if (formatVersion == FORMAT_VERSION_V2) {
                candidates.sortByDescending { (b.getInt(bigramEntriesOff + it * 4) ushr 18) and 0x7F }
            } else {
                candidates.sortByDescending { b.getShort(bigramEntriesOff + it * 8 + 4) }
            }
            for (idx in candidates) {
                val id2 = if (formatVersion == FORMAT_VERSION_V2) {
                    b.getInt(bigramEntriesOff + idx * 4) and ID_MASK_V2
                } else {
                    b.getInt(bigramEntriesOff + idx * 8)
                }
                val word = readWord(b, id2)
                if (word.isNotEmpty() && word != suffix && seen.add(word)) {
                    out += word
                    if (out.size >= limit) return out
                }
            }
        }
        return out
    }

    private fun uniProb(b: ByteBuffer, id: Int): Double =
        b.getShort(uniProbOff + id * 2) / UNI_QUANT_SCALE

    private fun uniBo(b: ByteBuffer, id: Int): Double =
        b.getShort(uniBoOff + id * 2) / UNI_QUANT_SCALE

    private fun bigramProbAt(b: ByteBuffer, idx: Int): Double =
        if (formatVersion == FORMAT_VERSION_V2) {
            biProbCb[(b.getInt(bigramEntriesOff + idx * 4) ushr 18) and 0x7F].toDouble()
        } else {
            b.getShort(bigramEntriesOff + idx * 8 + 4) / UNI_QUANT_SCALE
        }

    private fun bigramBoAt(b: ByteBuffer, idx: Int): Double =
        if (formatVersion == FORMAT_VERSION_V2) {
            biBoCb[(b.getInt(bigramEntriesOff + idx * 4) ushr 25) and 0x7F].toDouble()
        } else {
            b.getShort(bigramEntriesOff + idx * 8 + 6) / UNI_QUANT_SCALE
        }

    private fun findBigramIndex(b: ByteBuffer, id1: Int, id2: Int): Int {
        var lo = b.getInt(bigramOffsetsOff + id1 * 4)
        var hi = b.getInt(bigramOffsetsOff + (id1 + 1) * 4) - 1
        if (formatVersion == FORMAT_VERSION_V2) {
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val cur = b.getInt(bigramEntriesOff + mid * 4) and ID_MASK_V2
                when {
                    cur < id2 -> lo = mid + 1
                    cur > id2 -> hi = mid - 1
                    else -> return mid
                }
            }
        } else {
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val cur = b.getInt(bigramEntriesOff + mid * 8)
                when {
                    cur < id2 -> lo = mid + 1
                    cur > id2 -> hi = mid - 1
                    else -> return mid
                }
            }
        }
        return -1
    }

    private fun findTrigramProbV1(b: ByteBuffer, id1: Int, id2: Int, id3: Int): Double {
        val target = (id1.toLong() shl 40) or (id2.toLong() shl 20) or id3.toLong()
        var lo = 0
        var hi = trigramCount - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val cur = b.getLong(triKeysOff + mid * 8)
            when {
                cur < target -> lo = mid + 1
                cur > target -> hi = mid - 1
                else -> return b.getShort(triProbsOff + mid * 2) / UNI_QUANT_SCALE
            }
        }
        return Double.NaN
    }

    private fun findTrigramProbV2(b: ByteBuffer, parentBiIdx: Int, id3: Int): Double {
        if (triParentCount == 0) return Double.NaN
        var pLo = 0
        var pHi = triParentCount - 1
        var pIdx = -1
        while (pLo <= pHi) {
            val mid = (pLo + pHi) ushr 1
            val cur = b.getInt(triParentsOff + mid * 4)
            when {
                cur < parentBiIdx -> pLo = mid + 1
                cur > parentBiIdx -> pHi = mid - 1
                else -> {
                    pIdx = mid
                    break
                }
            }
        }
        if (pIdx < 0) return Double.NaN
        var lo = b.getInt(triOffsetsOff + pIdx * 4)
        var hi = b.getInt(triOffsetsOff + (pIdx + 1) * 4) - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val entry = b.getInt(triEntriesOff + mid * 4)
            val cur = entry and ID_MASK_V2
            when {
                cur < id3 -> lo = mid + 1
                cur > id3 -> hi = mid - 1
                else -> return triProbCb[(entry ushr 18) and 0xFF].toDouble()
            }
        }
        return Double.NaN
    }

    private fun compareWordUtf8(b: ByteBuffer, id: Int, key: ByteArray): Int {
        val start = wordBlobOff + b.getInt(wordOffsetsOff + id * 4)
        val end = wordBlobOff + b.getInt(wordOffsetsOff + (id + 1) * 4)
        val wordLen = end - start
        val common = minOf(wordLen, key.size)
        for (i in 0 until common) {
            val a = b.get(start + i).toInt() and 0xFF
            val c = key[i].toInt() and 0xFF
            if (a != c) return a - c
        }
        return wordLen - key.size
    }

    private fun readWord(b: ByteBuffer, id: Int): String {
        val start = wordBlobOff + b.getInt(wordOffsetsOff + id * 4)
        val end = wordBlobOff + b.getInt(wordOffsetsOff + (id + 1) * 4)
        val len = end - start
        val bytes = ByteArray(len)
        for (i in 0 until len) bytes[i] = b.get(start + i)
        return String(bytes, StandardCharsets.UTF_8)
    }

    companion object {
        const val HEADER_SIZE_V1 = 56
        const val HEADER_SIZE_V2 = 72
        const val FORMAT_VERSION_V1 = 1
        const val FORMAT_VERSION_V2 = 2
        private const val CODEBOOKS_BYTES = (128 + 128 + 256) * 4
        private const val ID_MASK_V2 = 0x3FFFF
        private const val UNI_QUANT_SCALE = 1000.0
        private const val MIN_GAIN = -1.2
        private const val MAX_GAIN = 5.6
        private val LN10 = ln(10.0)
        private val EMPTY_FLOATS = FloatArray(0)

        val Empty = BinaryLM(null, null, null)

        fun open(file: File): BinaryLM {
            val raf = RandomAccessFile(file, "r")
            val channel = raf.channel
            val mapped = channel.map(FileChannel.MapMode.READ_ONLY, 0L, channel.size())
            return BinaryLM(mapped, channel, raf)
        }

        fun fromBytes(bytes: ByteArray): BinaryLM =
            BinaryLM(ByteBuffer.wrap(bytes), null, null)
    }
}
