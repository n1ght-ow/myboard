package dev.cheng.keyboard

import dev.cheng.keyboard.engine.BinaryLM
import dev.cheng.keyboard.engine.ChineseLM
import dev.cheng.keyboard.engine.PinyinDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BinaryLMTest {

    @Test
    fun bundledModelLoadsExpectedCountsAndCollocations() {
        val lm = LexiconTestEnv.shared.lm
        assertTrue("expected >= 100k vocab, got ${lm.vocabCount}", lm.vocabCount >= 100_000)
        assertTrue("expected >= 250k bigrams, got ${lm.bigramCount}", lm.bigramCount >= 250_000)
        assertTrue("expected >= 40k trigrams, got ${lm.trigramCount}", lm.trigramCount >= 40_000)
        assertTrue(lm.wordId("我们") >= 0)
        assertTrue(lm.wordId("电子") >= 0)
        assertTrue(lm.wordId("邮件") >= 0)
        assertEquals(-1, lm.wordId("完全不存在的自定义造词"))

        // Real-corpus collocations should yield positive conditional gains.
        assertTrue("电子 -> 邮件 should have positive LM gain", lm.bigramGain("电子", "邮件") > 0.0)
        assertTrue("重新 -> 启动 should have positive LM gain", lm.bigramGain("重新", "启动") > 0.0)
        assertTrue("解决 -> 问题 should have positive LM gain", lm.bigramGain("解决", "问题") > 0.0)
        assertTrue("认真 -> 地 should have positive LM gain", lm.conditionalGain(null, "认真", "地") > 0.0)
    }

    @Test
    fun oovWordsReturnZeroGainToProtectPacksAndUserWords() {
        val lm = LexiconTestEnv.shared.lm
        assertEquals(0.0, lm.conditionalGain(null, "不存在的前文", "邮件"), 0.0001)
        assertEquals(0.0, lm.conditionalGain(null, "我们", "不存在的新词"), 0.0001)
        assertEquals(0.0, lm.bigramGain("不存在的前文", "我们"), 0.0001)
        assertEquals(0.0, BinaryLM.Empty.conditionalGain("我", "们", "的"), 0.0001)
    }

    @Test
    fun nextWordsReturnsRankedContinuations() {
        val lm = LexiconTestEnv.shared.lm
        val next = lm.nextWords("电子", 10)
        assertTrue("expected non-empty continuations for 电子: $next", next.isNotEmpty())
        assertTrue("expected 邮件 in continuations for 电子: $next", "邮件" in next)
    }

    @Test
    fun lmGuidesDecoderContextAndAssociations() {
        val env = LexiconTestEnv.shared
        val decoder = PinyinDecoder(env.syllables).also {
            it.lexicon = env.lexicon
            it.latin = env.latin
            it.lm = env.lm
        }
        assertTrue(
            ChineseLM.contextBonus("电子", "邮件", lm = env.lm) >
                ChineseLM.contextBonus("电子", "邮件", lm = BinaryLM.Empty),
        )
        assertEquals("邮件", decoder.decode("youjian", fuzzy = false, context = "电子").candidates.first().text)
        assertTrue("电子 association should include 邮件", decoder.associate("电子").any { it.text == "邮件" })
    }
}
