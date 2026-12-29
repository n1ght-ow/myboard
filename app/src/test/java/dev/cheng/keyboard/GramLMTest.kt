package dev.cheng.keyboard

import dev.cheng.keyboard.engine.GramEncoding
import dev.cheng.keyboard.engine.GramLM
import dev.cheng.keyboard.engine.PinyinDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ln

class GramLMTest {

    /**
     * Minimal Darts-clone DoubleArray builder for unit testing `Rime::Grammar/1.0` binaries.
     * Supports arbitrary non-zero byte keys and exact bit layout matching `darts-clone/include/darts.h`.
     */
    private class MiniTrieNode {
        val children = sortedMapOf<Int, MiniTrieNode>()
        var hasLeaf = false
        var leafValue = 0
    }

    private fun buildGramFile(entries: List<Pair<String, Double>>, file: File) {
        val root = MiniTrieNode()
        for ((keyStr, count) in entries) {
            val key = GramEncoding.encode(keyStr)
            var node = root
            for (b in key) {
                val label = b.toInt() and 0xFF
                node = node.children.getOrPut(label) { MiniTrieNode() }
            }
            node.hasLeaf = true
            node.leafValue = maxOf(0, (ln(count) * GramLM.VALUE_SCALE).toInt())
        }

        // Allocate flat unit array matching Darts-clone encoding.
        var units = IntArray(4096)
        var used = BooleanArray(4096)
        fun ensureCap(idx: Int) {
            if (idx < units.size) return
            var nextSize = units.size
            while (nextSize <= idx) nextSize *= 2
            units = units.copyOf(nextSize)
            used = used.copyOf(nextSize)
        }
        fun encodeBranch(label: Int, hasLeaf: Boolean, offset: Int): Int {
            // Keep offset <= 0x3FFFFF so shift-bit (bit 9) stays 0 for small test tries.
            return (label and 0xFF) or (if (hasLeaf) (1 shl 8) else 0) or (offset shl 10)
        }
        fun encodeLeaf(value: Int): Int = (1 shl 31) or (value and 0x7FFF_FFFF)

        var maxIdx = 1
        var cursor = 1
        fun findOffset(labels: List<Int>, needZero: Boolean): Int {
            var base = cursor
            while (true) {
                var ok = true
                if (needZero) {
                    ensureCap(base)
                    if (used[base]) ok = false
                }
                if (ok) {
                    for (lbl in labels) {
                        val slot = base xor lbl
                        ensureCap(slot)
                        if (slot == 0 || used[slot]) {
                            ok = false
                            break
                        }
                    }
                }
                if (ok) {
                    cursor = base + 1
                    return base
                }
                base++
            }
        }

        used[0] = true
        fun placeChildren(nodePos: Int, node: MiniTrieNode, nodeLabel: Int) {
            val childLabels = node.children.keys.toList()
            val base = findOffset(childLabels, node.hasLeaf)
            val relOffset = nodePos xor base
            ensureCap(nodePos)
            units[nodePos] = encodeBranch(nodeLabel, node.hasLeaf, relOffset)
            if (node.hasLeaf) {
                used[base] = true
                units[base] = encodeLeaf(node.leafValue)
                if (base > maxIdx) maxIdx = base
            }
            for (lbl in childLabels) {
                val slot = base xor lbl
                used[slot] = true
                if (slot > maxIdx) maxIdx = slot
            }
            for ((lbl, child) in node.children) {
                val slot = base xor lbl
                placeChildren(slot, child, lbl)
            }
        }
        placeChildren(0, root, 0)

        val daSize = maxIdx + 1
        // Force enough units to span >= 6 pages when testing LRU eviction.
        val finalSize = maxOf(daSize, GramLM.PAGE_UNITS * 6)
        val out = ByteBuffer.allocate(GramLM.HEADER_BYTES + finalSize * 4).order(ByteOrder.LITTLE_ENDIAN)
        val magic = "Rime::Grammar/1.0".toByteArray(Charsets.US_ASCII)
        out.put(magic)
        out.position(32)
        out.putInt(0) // checksum
        out.putInt(finalSize) // double_array_size
        out.putInt(4) // OffsetPtr relative to offset 40 -> array starts at byte 44
        for (i in 0 until daSize) {
            out.putInt(units[i])
        }
        file.writeBytes(out.array())
    }

    @Test
    fun gramEncodingHandlesZeroLowByteCjk() {
        // '一' is U+4E00 -> low byte is 0x00, must encode as [0xE1, 0x8E].
        val yi = GramEncoding.encode("一")
        assertEquals(2, yi.size)
        assertEquals(0xE1, yi[0].toInt() and 0xFF)
        assertEquals(0x4E + 0x40, yi[1].toInt() and 0xFF)
        assertEquals(1, GramEncoding.unicodeLength(yi, yi.size))

        // Normal CJK '电' (U+7535) -> [0x75 + 0x40, 0x35] = [0xB5, 0x35].
        val dian = GramEncoding.encode("电")
        assertEquals(2, dian.size)
        assertEquals(0xB5, dian[0].toInt() and 0xFF)
        assertEquals(0x35, dian[1].toInt() and 0xFF)
        assertEquals(1, GramEncoding.unicodeLength(dian, dian.size))
        assertEquals(2, GramEncoding.advance(dian, 0))
    }

    @Test
    fun validateFileRejectsCorruptAndTruncatedFiles() {
        val dir = kotlin.io.path.createTempDirectory("gram-val-test").toFile()
        try {
            val badMagic = File(dir, "bad.gram").apply { writeBytes(ByteArray(128)) }
            assertNotNull(GramLM.validateFile(badMagic))

            val valid = File(dir, "ok.gram")
            buildGramFile(listOf("一定" to 50_000.0), valid)
            assertNull(GramLM.validateFile(valid))

            val truncated = File(dir, "trunc.gram").apply {
                writeBytes(valid.readBytes().copyOf(valid.length().toInt() - 16))
            }
            assertNotNull(GramLM.validateFile(truncated))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun gramLmQueriesMultiCharZeroLowByteAndRearCollocations() {
        val dir = kotlin.io.path.createTempDirectory("gram-query-test").toFile()
        try {
            val file = File(dir, "test.gram")
            buildGramFile(
                listOf(
                    "一定" to 120_000.0,
                    "电子" to 80_000.0,
                    "电子邮件" to 300_000.0,
                    "邮件$" to 60_000.0,
                    "进行实施" to 250_000.0,
                ),
                file,
            )
            GramLM.open(file, maxCachePages = 2, pinnedRootPages = 1).use { lm ->
                assertFalse(lm.isEmpty)
                // '一' (U+4E00) low-byte-zero context lookup
                assertTrue("一 -> 定 should have positive gain", lm.collocationGain("一", "定") > 0.0)
                // Multi-char octagram match
                val mailGain = lm.collocationGain("电子", "邮件", isRear = true)
                assertTrue("电子 -> 邮件 should have strong gain, got $mailGain", mailGain > 2.0)
                // Unseen returns exact 0.0 so packs/user words are never penalized
                assertEquals(0.0, lm.collocationGain("完全陌生", "新造词"), 0.0001)
                // Sentence score
                val sGood = lm.scoreSentence(listOf("进行", "实施"))
                val sBad = lm.scoreSentence(listOf("进行", "事实"))
                assertTrue("进行实施 ($sGood) should outscore 进行事实 ($sBad)", sGood > sBad)

                // Verify bounded LRU cache ceiling
                val stats = lm.cacheStats()
                assertTrue("LRU cache exceeded bound: ${stats.cachedPages}/${stats.maxCachePages}", stats.cachedPages <= 2)
                assertTrue("RAM estimate should stay tiny: ${stats.estimatedRamBytes}", stats.estimatedRamBytes <= 16 * 1024)

                // End-to-end decoder integration with GramLM attached
                val env = LexiconTestEnv.shared
                val decoder = PinyinDecoder(env.syllables).also {
                    it.lexicon = env.lexicon
                    it.latin = env.latin
                    it.lm = env.lm
                    it.gramLm = lm
                }
                val top = decoder.decode("youjian", fuzzy = false, context = "电子").candidates.firstOrNull()?.text
                assertEquals("邮件", top)
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
