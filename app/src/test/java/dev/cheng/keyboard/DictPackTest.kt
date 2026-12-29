package dev.cheng.keyboard

import dev.cheng.keyboard.engine.CompositeLexicon
import dev.cheng.keyboard.engine.DictPackCodec
import dev.cheng.keyboard.engine.PinyinDecoder
import dev.cheng.keyboard.model.LexRow
import dev.cheng.keyboard.model.MemoryLexicon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets

class DictPackTest {
    private fun resolveAssets(): File {
        val direct = File("src/main/assets/dict")
        if (direct.isDirectory) return direct
        val fromRoot = File("app/src/main/assets/dict")
        if (fromRoot.isDirectory) return fromRoot
        error("dict assets not found (cwd=${File(".").absolutePath})")
    }

    @Test
    fun parseAndEncodeRoundTrip() {
        val raw = """
            # id=demo
            # name=示例词包
            # description=测试用
            # version=2
            # source=unit
            内卷	nei juan	120000
            张伟	zhang wei
        """.trimIndent()
        val parsed = DictPackCodec.parse(raw, fallbackId = "fallback")
        assertNull(parsed.error)
        val pack = parsed.pack!!
        assertEquals("demo", pack.id)
        assertEquals("示例词包", pack.name)
        assertEquals("测试用", pack.description)
        assertEquals(2, pack.version)
        assertEquals(2, pack.rows.size)
        val byText = pack.rows.associateBy { it.text }
        assertEquals("nei juan", byText.getValue("内卷").syllables)
        assertEquals("neijuan", byText.getValue("内卷").letters)
        assertEquals(DictPackCodec.DEFAULT_FREQ, byText.getValue("张伟").freq)

        val reparsed = DictPackCodec.parse(DictPackCodec.encode(pack), fallbackId = "fallback").pack!!
        assertEquals(pack.id, reparsed.id)
        assertEquals(pack.name, reparsed.name)
        assertEquals(pack.description, reparsed.description)
        assertEquals(pack.rows.toSet(), reparsed.rows.toSet())
    }

    @Test
    fun parseRejectsMalformedRowsAndTraversalIds() {
        val validSyllables = setOf("nei", "juan", "zhang", "wei")
        assertNotNull(DictPackCodec.parse("内卷\tnei juan", "x").pack)
        assertNotNull(DictPackCodec.parse("内卷\tnei juan\t1\textra", "x", validSyllables = validSyllables).pack)
        assertNotNull(DictPackCodec.parse("内卷\tnei juan\t120000\n\n", "x", validSyllables = validSyllables).pack)
        assertNotNull(DictPackCodec.parse("内卷\tnei juan\t0", "x").error)
        assertNotNull(DictPackCodec.parse("内卷\tnei juan\t2000001", "x").error)
        assertNotNull(DictPackCodec.parse("内卷\tnei", "x").error)
        assertNotNull(DictPackCodec.parse("test\ttest", "x").error)
        assertNotNull(DictPackCodec.parse("内卷\tnei juan", "x", validSyllables = validSyllables).pack)
        assertNotNull(DictPackCodec.parse("内卷\tnay juan", "x", validSyllables = validSyllables).error)
        assertNotNull(DictPackCodec.parse("# name=empty", "x").error)
        val tooMany = "一\tyi\t10\n二\ter\t10\n三\tsan\t10"
        assertNotNull(DictPackCodec.parse(tooMany, "x", maxRows = 2).error)
        assertEquals("user_hot", DictPackCodec.userImportId("hot"))
        assertEquals("user_pack", DictPackCodec.userImportId("../../"))
        assertFalse(DictPackCodec.sanitizeId("../../hot").contains('/'))
    }

    @Test
    fun compositeLexiconMergesEveryLookupPath() {
        val base = MemoryLexicon(
            listOf(
                LexRow("感觉", "gan jue", "ganjue", 500_000),
                LexRow("感", "gan", "gan", 10_000),
                LexRow("感谢", "gan xie", "ganxie", 300_000),
            ),
        )
        val extras = listOf(
            LexRow("感觉", "gan jue", "ganjue", 10),
            LexRow("内卷", "nei juan", "neijuan", 120_000),
            LexRow("张伟", "zhang wei", "zhangwei", 70_000),
            LexRow("卷", "juan", "juan", 50_000),
            LexRow("感受器", "gan shou qi", "ganshouqi", 40_000),
        )
        val lex = CompositeLexicon(base, extras)
        assertEquals(5, lex.extraRows.size)
        assertEquals("感觉", lex.exact("ganjue", 5).first().text)
        assertEquals(500_000, lex.exact("ganjue", 5).first().freq)
        assertTrue(lex.exact("nei", 5).isEmpty())
        assertTrue(lex.spelling("nei juan", 5).any { it.text == "内卷" })
        assertTrue(lex.spellingStarting("gan shou", 3, 5).any { it.text == "感受器" })
        assertTrue(lex.prefixed("nei", 5).any { it.text == "内卷" })
        assertTrue(lex.prefixed("neij", 5).any { it.text == "内卷" })
        assertTrue(lex.prefixed("n", 5).any { it.text == "内卷" })
        assertTrue(lex.charsStarting("juan", 5).any { it.text == "卷" })
        assertTrue(lex.phrasesStarting("内", 5).any { it.text == "内卷" })
        assertTrue(lex.phrasesStarting("感受", 5).any { it.text == "感受器" })
        assertEquals(120_000, lex.phraseFreqs(listOf("内卷", "感觉")).getValue("内卷"))
        assertEquals(500_000, lex.phraseFreqs(listOf("内卷", "感觉")).getValue("感觉"))
        assertTrue(lex.byInitials("zw", 5, exactOnly = true).any { it.text == "张伟" })
        assertTrue(lex.byInitials("nj", 5, exactOnly = true).any { it.text == "内卷" })
        assertTrue(lex.byInitials("z", 5, exactOnly = false).any { it.text == "张伟" })
        assertEquals(listOf("张伟"), lex.exact("zhangwei", 5).map { it.text })
    }

    @Test
    fun packDuplicatePromotesOnlyWhenHigherFrequency() {
        val base = MemoryLexicon(
            listOf(
                LexRow("感觉", "gan jue", "ganjue", 500_000),
                LexRow("感", "gan", "gan", 10_000),
            ),
        )
        val lex = CompositeLexicon(
            base,
            listOf(
                LexRow("感觉", "gan jue", "ganjue", 900_000),
                LexRow("内卷", "nei juan", "neijuan", 120_000),
            ),
        )
        assertEquals(900_000, lex.exact("ganjue", 5).first { it.text == "感觉" }.freq)
        assertEquals(900_000, lex.prefixed("gan", 5).first { it.text == "感觉" }.freq)
        assertEquals(900_000, lex.spelling("gan jue", 5).first { it.text == "感觉" }.freq)
        assertEquals(900_000, lex.spellingStarting("gan", 2, 5).first { it.text == "感觉" }.freq)
        assertEquals(900_000, lex.byInitials("gj", 5, exactOnly = true).first { it.text == "感觉" }.freq)
        val freqs = lex.phraseFreqs(listOf("感觉", "内卷"))
        assertEquals(900_000, freqs.getValue("感觉"))
        assertEquals(120_000, freqs.getValue("内卷"))
        assertEquals(10_000, lex.charsStarting("gan", 5).first { it.text == "感" && it.syllables == "gan" }.freq)
    }

    @Test
    fun bundledPacksAreValidAndComplete() {
        val dict = resolveAssets()
        val syllables = File(dict, "syllables.txt").readLines(StandardCharsets.UTF_8)
            .map { it.replace("\uFEFF", "").trim().lowercase() }
            .filter { it.isNotEmpty() && it.all { c -> c in 'a'..'z' } }
            .toSet()
        val dir = File(dict, "packs")
        val files = dir.listFiles { file -> file.isFile && file.name.endsWith(".tsv") }?.sortedBy { it.name }.orEmpty()
        assertTrue("expected at least 7 built-in packs, got ${files.size}", files.size >= 7)
        val ids = LinkedHashSet<String>()
        var totalRows = 0
        for (file in files) {
            val result = DictPackCodec.parse(
                text = file.readText(StandardCharsets.UTF_8),
                fallbackId = file.name.removeSuffix(".tsv"),
                builtin = true,
                validSyllables = syllables,
            )
            assertNull("${file.name} must parse: ${result.error}", result.error)
            val pack = result.pack!!
            assertTrue("${file.name} id must match file", pack.id == file.name.removeSuffix(".tsv"))
            assertTrue(pack.name.isNotBlank())
            assertTrue(pack.description.isNotBlank())
            assertTrue(pack.rows.isNotEmpty())
            assertTrue("${file.name} should be substantial, got ${pack.rows.size}", pack.rows.size >= 800)
            assertTrue("${file.name} exceeds per-pack limit", pack.rows.size <= DictPackCodec.MAX_ROWS)
            ids += pack.id
            totalRows += pack.rows.size
        }
        assertTrue(ids.containsAll(setOf("sports", "names", "office", "tech", "medical", "legal", "finance")))
        assertFalse("built-in hot pack should be removed", ids.contains("hot"))
        assertTrue("built-in packs should add substantial coverage, got $totalRows", totalRows in 7_000..14_000)
    }

    private fun resolveExtendedPacks(): File {
        val direct = File("../extended-packs")
        if (direct.isDirectory) return direct
        val fromRoot = File("extended-packs")
        if (fromRoot.isDirectory) return fromRoot
        error("extended-packs not found (cwd=${File("").absolutePath})")
    }

    @Test
    fun officialExtendedPacksAreValidAndComplete() {
        val dict = resolveAssets()
        val syllables = File(dict, "syllables.txt").readLines(StandardCharsets.UTF_8)
            .map { it.replace("\uFEFF", "").trim().lowercase() }
            .filter { it.isNotEmpty() && it.all { c -> c in 'a'..'z' } }
            .toSet()
        val dir = resolveExtendedPacks()
        val files = dir.listFiles { file -> file.isFile && file.name.endsWith(".tsv") }?.sortedBy { it.name }.orEmpty()
        val bases = listOf("finance", "hot", "legal", "medical", "names", "office", "tech")
        assertEquals("expected 7 official extended packs", bases, files.map { it.name.removeSuffix(".tsv") })
        val expectedIds = mapOf(
            "finance" to "finance_ext",
            "hot" to "hot_ext",
            "legal" to "legal_ext",
            "medical" to "medical_ext",
            "names" to "names_ext",
            "office" to "office_ext",
            "tech" to "tech_ext",
        )
        var totalRows = 0
        for (file in files) {
            val base = file.name.removeSuffix(".tsv")
            val result = DictPackCodec.parse(
                text = file.readText(StandardCharsets.UTF_8),
                fallbackId = base,
                builtin = false,
                validSyllables = syllables,
            )
            assertNull("${file.name} must parse: ${result.error}", result.error)
            val pack = result.pack!!
            assertEquals("${file.name} id", expectedIds[base], pack.id)
            assertTrue("${file.name} name", pack.name.isNotBlank())
            assertTrue("${file.name} description", pack.description.isNotBlank())
            assertTrue("${file.name} source", pack.source.isNotBlank())
            assertTrue("${file.name} rows=${pack.rows.size}", pack.rows.size in 1_500..DictPackCodec.MAX_ROWS)
            assertEquals(
                "${file.name} duplicate texts",
                pack.rows.size,
                pack.rows.map { it.text }.toSet().size,
            )
            totalRows += pack.rows.size
        }
        assertTrue("extended packs should add substantial coverage, got $totalRows", totalRows >= 20_000)
    }

    @Test
    fun enabledPackRowsFeedPinyinDecoding() {
        val dict = resolveAssets()
        val syllables = File(dict, "syllables.txt").readLines(StandardCharsets.UTF_8)
            .map { it.replace("\uFEFF", "").trim().lowercase() }
            .filter { it.isNotEmpty() && it.all { c -> c in 'a'..'z' } }
            .toSet()
        val packs = File(dict, "packs").listFiles { file -> file.isFile && file.name.endsWith(".tsv") }!!
            .mapNotNull { file ->
                DictPackCodec.parse(
                    file.readText(StandardCharsets.UTF_8),
                    file.name.removeSuffix(".tsv"),
                    builtin = true,
                    validSyllables = syllables,
                ).pack
            }
        val rows = packs.filter { it.id == "sports" || it.id == "names" }.flatMap { it.rows }
        val decoder = PinyinDecoder(syllables).apply {
            lexicon = CompositeLexicon(MemoryLexicon(emptyList()), rows)
        }
        assertEquals("张伟", decoder.decode("zhangwei", fuzzy = false).candidates.first().text)
        assertEquals("姆巴佩", decoder.decode("mubapei", fuzzy = false).candidates.first().text)
        assertEquals("哈兰德", decoder.decode("halande", fuzzy = false).candidates.first().text)
        assertEquals("约基奇", decoder.decode("yuejiqi", fuzzy = false).candidates.first().text)
        assertEquals("皇马", decoder.decode("huangma", fuzzy = false).candidates.first().text)
        assertEquals("欧冠", decoder.decode("ouguan", fuzzy = false).candidates.first().text)
    }

    @Test
    fun sportsPackDecodesInternationalStarsClubsAndEvents() {
        val env = LexiconTestEnv.shared
        val dict = resolveAssets()
        val packs = File(dict, "packs").listFiles { file -> file.isFile && file.name.endsWith(".tsv") }!!
            .mapNotNull { file ->
                DictPackCodec.parse(
                    file.readText(StandardCharsets.UTF_8),
                    file.name.removeSuffix(".tsv"),
                    builtin = true,
                    validSyllables = env.syllables,
                ).pack
            }
        val rows = packs.flatMap { it.rows }
        val decoder = PinyinDecoder(env.syllables).apply {
            lexicon = CompositeLexicon(env.lexicon, rows)
            latin = env.latin
            lm = env.lm
        }
        val expectedTop3 = listOf(
            "mubapei" to "姆巴佩",
            "halande" to "哈兰德",
            "weinixiusi" to "维尼修斯",
            "yamaer" to "亚马尔",
            "huangma" to "皇马",
            "ouguan" to "欧冠",
            "bairen" to "拜仁",
            "yuejiqi" to "约基奇",
            "dongqiqi" to "东契奇",
            "zimuge" to "字母哥",
            "wenbanyama" to "文班亚马",
            "kaierteren" to "凯尔特人",
            "deyuekeweiqi" to "德约科维奇",
            "aerkalasi" to "阿尔卡拉斯",
            "zhengqinwen" to "郑钦文",
            "damanguan" to "大满贯",
            "weisitapan" to "维斯塔潘",
            "lekelaier" to "勒克莱尔",
            "piyasiteli" to "皮亚斯特里",
            "aoshaliwen" to "奥沙利文",
            "sunyingsha" to "孙颖莎",
            "panzhanle" to "潘展乐",
            "quanhongchan" to "全红婵",
        )
        for ((raw, expected) in expectedTop3) {
            val top3 = decoder.decode(raw, fuzzy = false).candidates.take(3).map { it.text }
            assertTrue("Expected $expected in Top3 for '$raw', got $top3", expected in top3)
        }
    }
}
