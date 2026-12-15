package dev.cheng.keyboard

import dev.cheng.keyboard.engine.ChineseLM
import dev.cheng.keyboard.engine.PinyinDecoder
import dev.cheng.keyboard.model.LexRow
import dev.cheng.keyboard.model.MemoryLexicon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Candidate-logic upgrades inspired by mainstream Chinese input methods:
 * chat shorthand, grammatical de/地/得 disambiguation, particle/pronoun context,
 * everyday collocation transitions, and user bigram-aware whole-sentence composition.
 */
class ChineseCandidateRevolutionTest {

    private fun decoder(syllables: Set<String>, rows: List<LexRow>): PinyinDecoder =
        PinyinDecoder(syllables).also { it.lexicon = MemoryLexicon(rows) }

    @Test
    fun chatShorthandQuickPhrasesAppearWithoutHijackingRealWords() {
        val decoder = decoder(
            setOf("ni", "hao", "shi", "jian"),
            listOf(
                LexRow("你好", "ni hao", "nihao", 800_000),
                LexRow("时间", "shi jian", "shijian", 600_000),
            ),
        )
        assertEquals("你好", decoder.decode("nihao", fuzzy = false).candidates.first().text)
        assertEquals("时间", decoder.decode("shijian", fuzzy = false).candidates.first().text)
        assertTrue(decoder.decode("hh", fuzzy = false).candidates.any { it.text == "哈哈" })
        assertTrue(decoder.decode("xswl", fuzzy = false).candidates.any { it.text == "笑死我了" })
        assertTrue(decoder.decode("yyds", fuzzy = false).candidates.any { it.text == "永远的神" })
        assertTrue(decoder.decode("dbq", fuzzy = false).candidates.any { it.text == "对不起" })
    }

    @Test
    fun sentenceGrammarChoosesDeDiDeByChineseGrammaticalPattern() {
        val decoder = decoder(
            setOf("man", "de", "xue", "xi", "pao", "hen", "kuai"),
            listOf(
                LexRow("慢慢", "man man", "manman", 90_000),
                LexRow("的", "de", "de", 30_000_000),
                LexRow("地", "de", "de", 2_000_000),
                LexRow("得", "de", "de", 1_800_000),
                LexRow("学习", "xue xi", "xuexi", 500_000),
                LexRow("跑", "pao", "pao", 1_000_000),
                LexRow("很", "hen", "hen", 1_000_000),
                LexRow("快", "kuai", "kuai", 500_000),
            ),
        )
        assertEquals("慢慢地学习", decoder.decode("manmandexuexi", fuzzy = false).candidates.first().text)
        assertEquals("跑得很快", decoder.decode("paodehenkuai", fuzzy = false).candidates.first().text)
        assertTrue(ChineseLM.grammarScore("慢慢地学习") > ChineseLM.grammarScore("慢慢的学习"))
        assertTrue(ChineseLM.grammarScore("跑得很快") > ChineseLM.grammarScore("跑的很快"))
    }

    @Test
    fun contextualCuesDisambiguateDePronounAndZai() {
        val decoder = decoder(
            setOf("de", "ta", "zai"),
            listOf(
                LexRow("的", "de", "de", 30_000_000),
                LexRow("地", "de", "de", 2_000_000),
                LexRow("得", "de", "de", 1_800_000),
                LexRow("他", "ta", "ta", 10_000_000),
                LexRow("她", "ta", "ta", 8_000_000),
                LexRow("在", "zai", "zai", 20_000_000),
                LexRow("再", "zai", "zai", 5_000_000),
            ),
        )
        assertEquals("地", decoder.decode("de", fuzzy = false, context = "认真").candidates.first().text)
        assertEquals("她", decoder.decode("ta", fuzzy = false, context = "妈妈").candidates.first().text)
        assertEquals("再", decoder.decode("zai", fuzzy = false, context = "一").candidates.first().text)
    }

    @Test
    fun chineseCollocationsAndAssociationHintsIntegrateIntoDecoding() {
        val decoder = decoder(
            setOf("jin", "tian", "qi"),
            listOf(
                LexRow("今天", "jin tian", "jintian", 800_000),
                LexRow("天气", "tian qi", "tianqi", 300_000),
                LexRow("田七", "tian qi", "tianqi", 500_000),
            ),
        )
        val decoded = decoder.decode("jintiantianqi", fuzzy = false)
        assertEquals("今天天气", decoded.candidates.first().text)
        assertTrue(decoder.associate("今天").any { it.text == "天气" })
        assertTrue(decoder.associate("今天").any { it.text == "晚上" })
        assertTrue(decoder.associate("谢谢").any { it.text == "你" })
    }

    @Test
    fun learnedUserBigramGuidesWholeSentenceComposition() {
        val decoder = decoder(
            setOf("jin", "tian", "qi"),
            listOf(
                LexRow("今天", "jin tian", "jintian", 800_000),
                LexRow("天气", "tian qi", "tianqi", 420_000),
                LexRow("田七", "tian qi", "tianqi", 300_000),
            ),
        )
        repeat(8) { decoder.learnBigram("今天", "田七") }
        val decoded = decoder.decode("jintiantianqi", fuzzy = false)
        assertEquals("今天田七", decoded.candidates.first().text)
        assertTrue(decoded.candidates.any { it.text == "今天天气" })
    }
}
