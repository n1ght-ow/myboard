package dev.cheng.keyboard.engine

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.concurrent.atomic.AtomicLong

/**
 * Exact byte encoder matching `lotem/librime-octagram`'s `src/gram_encoding.cc`.
 * Encodes Unicode code points into variable-length non-zero bytes safe for Darts Double-Array Tries.
 */
internal object GramEncoding {
    const val MAX_ENCODED_UNICODE = 8

    fun encode(text: String): ByteArray {
        if (text.isEmpty()) return EMPTY_BYTES
        val out = ByteArray(text.length * 4)
        var outPos = 0
        var i = 0
        while (i < text.length) {
            var u = Character.codePointAt(text, i)
            i += Character.charCount(u)
            when {
                u < 0x80 -> {
                    out[outPos++] = if (u == 0) 0xE0.toByte() else u.toByte()
                }
                u in 0x4000..0x9FFF -> {
                    // Low byte == 0x00 (e.g. '一' = U+4E00) is escaped with 0xE1 prefix.
                    if ((u and 0xFF) == 0) {
                        out[outPos++] = 0xE1.toByte()
                        out[outPos++] = ((u ushr 8) + 0x40).toByte()
                    } else {
                        out[outPos++] = ((u ushr 8) + 0x40).toByte()
                        out[outPos++] = (u and 0xFF).toByte()
                    }
                }
                else -> {
                    var bits = 32
                    while (bits > 0 && (u and 0xFE00_0000.toInt()) == 0) {
                        bits -= 7
                        u = u shl 7
                    }
                    var bytesToEncode = (bits + 6) / 7
                    out[outPos++] = (0xE0 or bytesToEncode).toByte()
                    while (bytesToEncode > 0) {
                        bytesToEncode--
                        out[outPos++] = (((u ushr 25) and 0x7F) or 0x80).toByte()
                        u = u shl 7
                    }
                }
            }
        }
        return if (outPos == out.size) out else out.copyOf(outPos)
    }

    /** Returns the next character boundary byte offset strictly after [pos]. */
    fun advance(bytes: ByteArray, pos: Int): Int {
        val b = bytes[pos].toInt() and 0xFF
        val step = when {
            (b and 0x80) == 0 -> 1
            (b and 0xF0) == 0xE0 -> (b and 0x0F) + 1
            else -> 2
        }
        return pos + step
    }

    fun unicodeLength(bytes: ByteArray, byteLen: Int): Int {
        var len = 0
        var pos = 0
        val limit = minOf(byteLen, bytes.size)
        while (pos < limit) {
            pos = advance(bytes, pos)
            len++
        }
        return len
    }

    private val EMPTY_BYTES = ByteArray(0)
}

/**
 * Pure-Kotlin, zero-JNI, strictly low-RAM reader for native `Rime::Grammar/1.0` (`.gram`) files
 * such as `wanxiang-lts-zh-hans.gram` (~366 MB on disk).
 *
 * Instead of `mmap` (which faults pages permanently into Android RSS/PSS and risks LMK kills),
 * all reads use positional `FileChannel.read` (`pread`) backed by:
 * - a small pinned root cache (default 128 × 4 KB = 512 KB), and
 * - a strictly bounded LRU page cache (default 2,048 × 4 KB = 8.0 MB).
 *
 * Total heap RAM ceiling is ~8.5 MB regardless of whether the `.gram` file is 100 MB or 2 GB.
 */
class GramLM private constructor(
    private val raf: RandomAccessFile?,
    private val channel: FileChannel?,
    private val arrayByteOffset: Long,
    val doubleArraySize: Long,
    private val maxCachePages: Int,
    private val pinnedPages: Array<IntArray>,
) : Closeable {

    data class CacheStats(
        val pinnedPages: Int,
        val cachedPages: Int,
        val maxCachePages: Int,
        val hits: Long,
        val misses: Long,
        val estimatedRamBytes: Long,
    )

    private val cacheLock = Any()
    private val lruCache = object : LinkedHashMap<Int, IntArray>(
        minOf(256, maxCachePages.coerceAtLeast(16)),
        0.75f,
        true,
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, IntArray>?): Boolean =
            size > maxCachePages
    }
    private val cacheHits = AtomicLong(0L)
    private val cacheMisses = AtomicLong(0L)

    @Volatile
    private var closed = false

    val isEmpty: Boolean get() = channel == null || doubleArraySize <= 0L

    override fun close() {
        closed = true
        synchronized(cacheLock) {
            lruCache.clear()
        }
        runCatching { channel?.close() }
        runCatching { raf?.close() }
    }

    fun cacheStats(): CacheStats {
        val cached = synchronized(cacheLock) { lruCache.size }
        val totalPages = pinnedPages.size + cached
        return CacheStats(
            pinnedPages = pinnedPages.size,
            cachedPages = cached,
            maxCachePages = maxCachePages,
            hits = cacheHits.get(),
            misses = cacheMisses.get(),
            estimatedRamBytes = totalPages.toLong() * PAGE_BYTES.toLong(),
        )
    }

    /**
     * Exact `octagram.cc` query over trailing context (up to 7 chars) and leading word (up to 7 chars).
     * Returns `Double.NaN` if no collocation matches, otherwise `ln(count) + penalty`.
     */
    fun rawQuery(
        context: String,
        word: String,
        isRear: Boolean = false,
        collocationMaxLength: Int = DEFAULT_COLLOCATION_MAX_LENGTH,
        collocationMinLength: Int = DEFAULT_COLLOCATION_MIN_LENGTH,
        collocationPenalty: Double = DEFAULT_COLLOCATION_PENALTY,
        weakCollocationPenalty: Double = DEFAULT_WEAK_COLLOCATION_PENALTY,
        rearPenalty: Double = DEFAULT_REAR_PENALTY,
    ): Double {
        if (isEmpty || closed || context.isEmpty() || word.isEmpty()) return Double.NaN
        val maxSpan = minOf(GramEncoding.MAX_ENCODED_UNICODE, (collocationMaxLength - 1).coerceAtLeast(1))
        val ctxTail = takeLastCodePoints(context, maxSpan)
        val wordHead = takeFirstCodePoints(word, maxSpan)
        if (ctxTail.isEmpty() || wordHead.isEmpty()) return Double.NaN

        val ctxBytes = GramEncoding.encode(ctxTail)
        val wordBytes = GramEncoding.encode(wordHead)
        var ctxLen = GramEncoding.unicodeLength(ctxBytes, ctxBytes.size)
        val wordHeadCpCount = codePointCount(wordHead)

        var matched = false
        var best = Double.NEGATIVE_INFINITY
        val outValues = IntArray(MAX_RESULTS)
        val outLengths = IntArray(MAX_RESULTS)

        var ctxOff = 0
        while (ctxLen > 0 && ctxOff < ctxBytes.size) {
            val node = traverse(ctxBytes, ctxOff, ctxBytes.size - ctxOff, 0L)
            if (node >= 0L) {
                val found = commonPrefixSearch(wordBytes, 0, wordBytes.size, node, outValues, outLengths, MAX_RESULTS)
                for (i in 0 until found) {
                    val rawVal = outValues[i]
                    val scaled = if (rawVal >= 0) rawVal.toDouble() / VALUE_SCALE else -1.0
                    val matchLen = GramEncoding.unicodeLength(wordBytes, outLengths[i])
                    val colLen = ctxLen + matchLen
                    val matchesWhole = ctxOff == 0 && outLengths[i] == wordBytes.size
                    val pen = if (colLen >= collocationMinLength || matchesWhole) {
                        collocationPenalty
                    } else {
                        weakCollocationPenalty
                    }
                    val score = scaled + pen
                    if (!matched || score > best) {
                        matched = true
                        best = score
                    }
                }
            }
            ctxOff = GramEncoding.advance(ctxBytes, ctxOff)
            ctxLen--
        }

        if (isRear && wordHeadCpCount == codePointCount(word)) {
            val node = traverse(wordBytes, 0, wordBytes.size, 0L)
            if (node >= 0L) {
                val found = commonPrefixSearch(REAR_MARKER, 0, 1, node, outValues, outLengths, 1)
                if (found > 0) {
                    val rawVal = outValues[0]
                    val scaled = if (rawVal >= 0) rawVal.toDouble() / VALUE_SCALE else -1.0
                    val score = scaled + rearPenalty
                    if (!matched || score > best) {
                        matched = true
                        best = score
                    }
                }
            }
        }

        return if (matched) best else Double.NaN
    }

    /**
     * Calibrated non-negative natural-log collocation gain aligned with the Pinyin decoder.
     * Returns `0.0` when unseen or empty so custom dictionary packs and user words are never penalized.
     */
    fun collocationGain(context: String, word: String, isRear: Boolean = false): Double {
        if (isEmpty || closed || context.isEmpty() || word.isEmpty()) return 0.0
        val raw = rawQuery(context, word, isRear = isRear)
        if (raw.isNaN()) return 0.0
        return ((raw - DEFAULT_COLLOCATION_PENALTY) * GAIN_SCALE).coerceIn(0.0, MAX_GAIN)
    }

    /**
     * Scores a complete candidate word sequence given optional preceding [editorContext].
     * Uses up to 7 trailing CJK characters of rolling context across the full candidate path.
     */
    fun scoreSentence(words: List<String>, editorContext: String = ""): Double {
        if (isEmpty || closed || words.isEmpty()) return 0.0
        val sb = StringBuilder(16)
        if (editorContext.isNotEmpty()) {
            sb.append(extractTrailingCjk(editorContext, maxChars = MAX_CONTEXT_CHARS))
        }
        var total = 0.0
        val lastIdx = words.lastIndex
        for (idx in words.indices) {
            val word = words[idx]
            if (word.isEmpty()) continue
            if (sb.isNotEmpty()) {
                val ctx = if (sb.length > MAX_CONTEXT_CHARS) sb.substring(sb.length - MAX_CONTEXT_CHARS) else sb.toString()
                total += collocationGain(ctx, word, isRear = (idx == lastIdx))
            }
            sb.append(word)
            if (sb.length > MAX_CONTEXT_CHARS * 2) {
                sb.delete(0, sb.length - MAX_CONTEXT_CHARS)
            }
        }
        return total
    }

    internal fun traverse(key: ByteArray, start: Int, len: Int, initNodePos: Long): Long {
        if (initNodePos !in 0L until doubleArraySize) return -1L
        var id = initNodePos
        var unit = readUnit(id)
        for (i in 0 until len) {
            val ch = key[start + i].toInt() and 0xFF
            id = id xor offset(unit) xor ch.toLong()
            if (id !in 0L until doubleArraySize) return -1L
            unit = readUnit(id)
            if (label(unit) != ch) return -1L
        }
        return id
    }

    internal fun commonPrefixSearch(
        key: ByteArray,
        start: Int,
        len: Int,
        startNodePos: Long,
        outValues: IntArray,
        outLengths: IntArray,
        maxResults: Int = MAX_RESULTS,
    ): Int {
        if (startNodePos !in 0L until doubleArraySize || maxResults <= 0) return 0
        var numResults = 0
        var nodePos = startNodePos
        var unit = readUnit(nodePos)
        nodePos = nodePos xor offset(unit)
        for (i in 0 until len) {
            val ch = key[start + i].toInt() and 0xFF
            nodePos = nodePos xor ch.toLong()
            if (nodePos !in 0L until doubleArraySize) return minOf(numResults, maxResults)
            unit = readUnit(nodePos)
            if (label(unit) != ch) return minOf(numResults, maxResults)
            nodePos = nodePos xor offset(unit)
            if (hasLeaf(unit)) {
                if (numResults < maxResults && nodePos in 0L until doubleArraySize) {
                    outValues[numResults] = value(readUnit(nodePos))
                    outLengths[numResults] = i + 1
                }
                numResults++
            }
        }
        return minOf(numResults, maxResults)
    }

    private fun readUnit(index: Long): Int {
        val pageIndex = (index ushr PAGE_SHIFT).toInt()
        val offsetInPage = (index and PAGE_MASK).toInt()
        if (pageIndex in pinnedPages.indices) {
            cacheHits.incrementAndGet()
            return pinnedPages[pageIndex][offsetInPage]
        }
        val cached = synchronized(cacheLock) { lruCache[pageIndex] }
        if (cached != null) {
            cacheHits.incrementAndGet()
            return cached[offsetInPage]
        }
        cacheMisses.incrementAndGet()
        val page = loadPage(pageIndex) ?: return 0
        synchronized(cacheLock) {
            if (!closed) {
                lruCache[pageIndex] = page
            }
        }
        return page[offsetInPage]
    }

    private fun loadPage(pageIndex: Int): IntArray? {
        val ch = channel ?: return null
        if (closed) return null
        val filePos = arrayByteOffset + pageIndex.toLong() * PAGE_BYTES.toLong()
        val remainingUnits = doubleArraySize - pageIndex.toLong() * PAGE_UNITS.toLong()
        if (remainingUnits <= 0L) return null
        val bytesToRead = minOf(PAGE_BYTES.toLong(), remainingUnits * 4L).toInt()
        val bytes = ByteArray(PAGE_BYTES)
        val bb = ByteBuffer.wrap(bytes, 0, bytesToRead).order(ByteOrder.LITTLE_ENDIAN)
        return try {
            var totalRead = 0
            while (totalRead < bytesToRead) {
                val r = ch.read(bb, filePos + totalRead)
                if (r < 0) break
                totalRead += r
            }
            val ints = IntArray(PAGE_UNITS)
            ByteBuffer.wrap(bytes, 0, PAGE_BYTES).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(ints)
            ints
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        const val FORMAT_PREFIX = "Rime::Grammar/"
        const val HEADER_BYTES = 44
        const val PAGE_SHIFT = 10 // 1024 units = 4096 bytes per page
        const val PAGE_UNITS = 1 shl PAGE_SHIFT
        const val PAGE_MASK = (PAGE_UNITS - 1).toLong()
        const val PAGE_BYTES = PAGE_UNITS * 4
        const val PINNED_ROOT_PAGES = 128 // 512 KB
        const val DEFAULT_MAX_CACHE_PAGES = 2048 // 8.0 MB strict LRU ceiling
        const val VALUE_SCALE = 10_000.0
        const val MAX_RESULTS = 8
        const val MAX_CONTEXT_CHARS = 7

        private const val DEFAULT_COLLOCATION_MAX_LENGTH = 8
        private const val DEFAULT_COLLOCATION_MIN_LENGTH = 2
        private const val DEFAULT_COLLOCATION_PENALTY = -12.0
        private const val DEFAULT_WEAK_COLLOCATION_PENALTY = -24.0
        private const val DEFAULT_REAR_PENALTY = -18.0
        private const val GAIN_SCALE = 0.42
        private const val MAX_GAIN = 6.8
        private val REAR_MARKER = byteArrayOf('$'.code.toByte())

        val Empty = GramLM(null, null, 0L, 0L, 0, emptyArray())

        // Exact Darts-clone DoubleArrayUnit bit operations (unsigned shifts preserved).
        internal fun hasLeaf(u: Int): Boolean = ((u ushr 8) and 1) != 0
        internal fun value(u: Int): Int = u and 0x7FFF_FFFF
        internal fun label(u: Int): Int = u and (0x8000_0000.toInt() or 0xFF)
        internal fun offset(u: Int): Long =
            ((u ushr 10).toLong() and 0x3F_FFFFL) shl ((u and (1 shl 9)) ushr 6)

        /** Checks whether the first bytes match the `Rime::Grammar/` magic header prefix. */
        fun hasGrammarHeader(bytes: ByteArray, length: Int): Boolean {
            val prefixBytes = FORMAT_PREFIX.toByteArray(Charsets.US_ASCII)
            if (length < prefixBytes.size) return false
            for (i in prefixBytes.indices) {
                if (bytes[i] != prefixBytes[i]) return false
            }
            return true
        }

        /** Validates a `.gram` file header and root unit invariant. Returns null if valid, or error message. */
        fun validateFile(file: File): String? {
            if (!file.isFile) return "模型文件不存在"
            val fileSize = file.length()
            if (fileSize < HEADER_BYTES + 4L) return "模型文件过小或已损坏"
            return try {
                RandomAccessFile(file, "r").use { raf ->
                    val header = ByteArray(HEADER_BYTES)
                    raf.readFully(header)
                    if (!hasGrammarHeader(header, header.size)) {
                        return@use "不是有效的 Rime::Grammar (.gram) 文法模型"
                    }
                    val bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
                    val daSize = bb.getInt(36).toLong() and 0xFFFF_FFFFL
                    val relOff = bb.getInt(40)
                    val arrayOff = 40L + relOff.toLong()
                    if (arrayOff < HEADER_BYTES.toLong() || daSize <= 0L) {
                        return@use "文法模型头部元数据无效"
                    }
                    if (arrayOff + daSize * 4L > fileSize) {
                        return@use "文法模型文件不完整或已截断"
                    }
                    val rootBytes = ByteArray(4)
                    raf.seek(arrayOff)
                    raf.readFully(rootBytes)
                    val u0 = ByteBuffer.wrap(rootBytes).order(ByteOrder.LITTLE_ENDIAN).getInt(0)
                    val rootOff = offset(u0)
                    if (label(u0) != 0 || hasLeaf(u0) || rootOff !in 1L..511L) {
                        return@use "文法模型 Trie 根节点校验失败"
                    }
                    null
                }
            } catch (e: Exception) {
                "读取模型文件失败：${e.message ?: "IO 错误"}"
            }
        }

        fun open(
            file: File,
            maxCachePages: Int = DEFAULT_MAX_CACHE_PAGES,
            pinnedRootPages: Int = PINNED_ROOT_PAGES,
        ): GramLM {
            val validationError = validateFile(file)
            require(validationError == null) { validationError ?: "Invalid .gram file" }
            val raf = RandomAccessFile(file, "r")
            val channel = raf.channel
            try {
                val header = ByteArray(HEADER_BYTES)
                val hb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
                var read = 0
                while (read < HEADER_BYTES) {
                    val r = channel.read(hb, read.toLong())
                    if (r < 0) error("Unexpected EOF reading .gram header")
                    read += r
                }
                hb.flip()
                val daSize = hb.getInt(36).toLong() and 0xFFFF_FFFFL
                val relOff = hb.getInt(40)
                val arrayOff = 40L + relOff.toLong()
                val totalPages = ((daSize + PAGE_UNITS - 1) / PAGE_UNITS).toInt().coerceAtLeast(1)
                val pinCount = minOf(totalPages, pinnedRootPages.coerceAtLeast(1))
                val pinned = Array(pinCount) { IntArray(PAGE_UNITS) }
                val pageBytes = ByteArray(PAGE_BYTES)
                for (p in 0 until pinCount) {
                    val remUnits = daSize - p.toLong() * PAGE_UNITS.toLong()
                    val toRead = minOf(PAGE_BYTES.toLong(), remUnits * 4L).toInt()
                    val bb = ByteBuffer.wrap(pageBytes, 0, toRead).order(ByteOrder.LITTLE_ENDIAN)
                    var got = 0
                    while (got < toRead) {
                        val r = channel.read(bb, arrayOff + p.toLong() * PAGE_BYTES.toLong() + got)
                        if (r < 0) break
                        got += r
                    }
                    if (toRead < PAGE_BYTES) {
                        java.util.Arrays.fill(pageBytes, toRead, PAGE_BYTES, 0.toByte())
                    }
                    ByteBuffer.wrap(pageBytes, 0, PAGE_BYTES).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(pinned[p])
                }
                return GramLM(
                    raf = raf,
                    channel = channel,
                    arrayByteOffset = arrayOff,
                    doubleArraySize = daSize,
                    maxCachePages = maxCachePages.coerceAtLeast(1),
                    pinnedPages = pinned,
                )
            } catch (e: Exception) {
                runCatching { channel.close() }
                runCatching { raf.close() }
                throw e
            }
        }

        private fun codePointCount(text: String): Int =
            text.codePointCount(0, text.length)

        private fun takeFirstCodePoints(text: String, maxCount: Int): String {
            if (maxCount <= 0 || text.isEmpty()) return ""
            var i = 0
            var count = 0
            while (i < text.length && count < maxCount) {
                i += Character.charCount(Character.codePointAt(text, i))
                count++
            }
            return if (i >= text.length) text else text.substring(0, i)
        }

        private fun takeLastCodePoints(text: String, maxCount: Int): String {
            if (maxCount <= 0 || text.isEmpty()) return ""
            var i = text.length
            var count = 0
            while (i > 0 && count < maxCount) {
                i -= Character.charCount(Character.codePointBefore(text, i))
                count++
            }
            return if (i <= 0) text else text.substring(i)
        }
    }
}
