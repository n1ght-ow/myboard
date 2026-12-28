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
 * Memory-mapped, zero-copy real-corpus Chinese 1/2/3-gram language model (format MBLM v1).
 *
 * Pruned by information gain and quantized (int16 log10 * 1000) from fcitx/libime `lm_sc.arpa`.
 * All lookups use absolute indexed reads on [ByteBuffer] (thread-safe, zero String allocation
 * during binary search). Out-of-vocabulary words return `0.0` gain so custom dictionary packs
 * and user-learned words are never penalized.
 */
class BinaryLM private constructor(
    private val buf: ByteBuffer?,
    private val channel: FileChannel?,
    private val raf: RandomAccessFile?,
) : Closeable {

    val vocabCount: Int
    val bigramCount: Int
    val trigramCount: Int
    private val wordOffsetsOff: Int
    private val wordBlobOff: Int
    private val uniProbOff: Int
    private val uniBoOff: Int
    private val bigramOffsetsOff: Int
    private val bigramEntriesOff: Int
    private val triKeysOff: Int
    private val triProbsOff: Int

    val isEmpty: Boolean get() = vocabCount == 0 || buf == null

    init {
        if (buf == null) {
            vocabCount = 0
            bigramCount = 0
            trigramCount = 0
            wordOffsetsOff = 0
            wordBlobOff = 0
            uniProbOff = 0
            uniBoOff = 0
            bigramOffsetsOff = 0
            bigramEntriesOff = 0
            triKeysOff = 0
            triProbsOff = 0
        } else {
            buf.order(ByteOrder.LITTLE_ENDIAN)
            require(buf.capacity() >= HEADER_SIZE) { "BinaryLM truncated: ${buf.capacity()}" }
            require(
                buf.get(0) == 'M'.code.toByte() &&
                    buf.get(1) == 'B'.code.toByte() &&
                    buf.get(2) == 'L'.code.toByte() &&
                    buf.get(3) == 'M'.code.toByte(),
            ) { "Invalid BinaryLM magic" }
            val version = buf.getInt(4)
            require(version == FORMAT_VERSION) { "Unsupported BinaryLM version: $version" }
            vocabCount = buf.getInt(8)
            bigramCount = buf.getInt(12)
            trigramCount = buf.getInt(16)
            wordOffsetsOff = buf.getInt(20)
            wordBlobOff = buf.getInt(24)
            uniProbOff = buf.getInt(28)
            uniBoOff = buf.getInt(32)
            bigramOffsetsOff = buf.getInt(36)
            bigramEntriesOff = buf.getInt(40)
            triKeysOff = buf.getInt(44)
            triProbsOff = buf.getInt(48)
            require(triProbsOff + trigramCount * 2 <= buf.capacity()) { "BinaryLM data truncated" }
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
     *   gain = clamp((log10 P(word | prev2, prev1) - log10 P(word)) * ln(10), -1.0, 4.2)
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
        val b = buf!!
        val p1W = uniProb(b, idW)

        // 1. Try 3-gram (id2, id1, idW)
        if (id2 >= 0 && trigramCount > 0) {
            val p3 = findTrigramProb(b, id2, id1, idW)
            if (!p3.isNaN()) {
                return ((p3 - p1W) * LN10).coerceIn(MIN_GAIN, MAX_GAIN)
            }
        }

        // 2. Backoff to 2-gram (id1, idW), adding bo2(id2, id1) if present
        val biIdx = findBigramIndex(b, id1, idW)
        if (biIdx >= 0) {
            val bo2 = if (id2 >= 0) findBigramBo(b, id2, id1) else 0.0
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
            candidates.sortByDescending { b.getShort(bigramEntriesOff + it * 8 + 4) }
            for (idx in candidates) {
                val id2 = b.getInt(bigramEntriesOff + idx * 8)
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
        b.getShort(uniProbOff + id * 2) / QUANT_SCALE

    private fun uniBo(b: ByteBuffer, id: Int): Double =
        b.getShort(uniBoOff + id * 2) / QUANT_SCALE

    private fun bigramProbAt(b: ByteBuffer, idx: Int): Double =
        b.getShort(bigramEntriesOff + idx * 8 + 4) / QUANT_SCALE

    private fun bigramBoAt(b: ByteBuffer, idx: Int): Double =
        b.getShort(bigramEntriesOff + idx * 8 + 6) / QUANT_SCALE

    private fun findBigramIndex(b: ByteBuffer, id1: Int, id2: Int): Int {
        var lo = b.getInt(bigramOffsetsOff + id1 * 4)
        var hi = b.getInt(bigramOffsetsOff + (id1 + 1) * 4) - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val cur = b.getInt(bigramEntriesOff + mid * 8)
            when {
                cur < id2 -> lo = mid + 1
                cur > id2 -> hi = mid - 1
                else -> return mid
            }
        }
        return -1
    }

    private fun findBigramBo(b: ByteBuffer, id1: Int, id2: Int): Double {
        val idx = findBigramIndex(b, id1, id2)
        return if (idx >= 0) bigramBoAt(b, idx) else 0.0
    }

    private fun findTrigramProb(b: ByteBuffer, id1: Int, id2: Int, id3: Int): Double {
        val target = (id1.toLong() shl 40) or (id2.toLong() shl 20) or id3.toLong()
        var lo = 0
        var hi = trigramCount - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val cur = b.getLong(triKeysOff + mid * 8)
            when {
                cur < target -> lo = mid + 1
                cur > target -> hi = mid - 1
                else -> return b.getShort(triProbsOff + mid * 2) / QUANT_SCALE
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
        const val HEADER_SIZE = 56
        const val FORMAT_VERSION = 1
        private const val QUANT_SCALE = 1000.0
        private const val MIN_GAIN = -1.0
        private const val MAX_GAIN = 4.2
        private val LN10 = ln(10.0)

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
