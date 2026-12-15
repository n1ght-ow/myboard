package dev.cheng.keyboard

import dev.cheng.keyboard.engine.ChineseLM
import dev.cheng.keyboard.engine.ChineseNgram
import dev.cheng.keyboard.engine.PinyinDecoder
import dev.cheng.keyboard.model.LexRow
import dev.cheng.keyboard.model.MemoryLexicon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChineseNgramTest {

    private val table = listOf(
        "电子\t邮件\t60.00",
        "电子\t邮箱\t30.00",
        "邮件\t发送\t25.00",
        "学习\t的\t120.00",
    ).joinToString("\n")

    private fun model(): ChineseNgram = ChineseNgram.parse(table.lineSequence())

    private fun decoder(ngram: ChineseNgram): PinyinDecoder =
        PinyinDecoder(setOf("dian", "zi", "you", "jian", "fa", "song", "de", "xue", "xi")).also {
            it.lexicon = MemoryLexicon(
                listOf(
                    LexRow("电子", "dian zi", "dianzi", 400_000),
                    LexRow("邮件", "you jian", "youjian", 120_000),
                    LexRow("油件", "you jian", "youjian", 180_000),
                    LexRow("发送", "fa song", "fasong", 300_000),
                    LexRow("的", "de", "de", 20_000_000),
                    LexRow("得", "de", "de", 12_000_000),
                    LexRow("学习", "xue xi", "xuexi", 200_000),
                ),
            )
            it.ngram = ngram
        }

    @Test
    fun parsesTableAndMatchesTrailingContextSuffixes() {
        val ngram = model()
        assertEquals(4, ngram.size)
        assertEquals(60.0, ngram.weight("电子", "邮件"), 0.0001)
        assertEquals(60.0, ngram.transition("我的电子", "邮件"), 0.0001)
        assertEquals(0.0, ngram.transition("电子", "发送"), 0.0001)
        assertEquals(listOf("邮件", "邮箱"), ngram.nextWords("电子", 5))
        assertEquals(0, ChineseNgram.parse(sequenceOf("bad line", "\t\t", "a\tb\tnotnum")).size)
    }

    @Test
    fun contextRankingUsesPhraseStatisticsWhenHandHintsAreAbsent() {
        val ngram = model()
        val d = decoder(ngram)
        assertEquals("油件", d.decode("youjian", fuzzy = false).candidates.first().text)
        assertEquals("邮件", d.decode("youjian", fuzzy = false, context = "电子").candidates.first().text)
        assertTrue(
            ChineseLM.contextBonus("电子", "邮件", ngram) >
                ChineseLM.contextBonus("电子", "邮件", ChineseNgram.Empty),
        )
    }

    @Test
    fun associationHintsAppendDataDrivenContinuations() {
        val d = decoder(model())
        val hints = d.associate("电子").map { it.text }
        assertTrue("邮件" in hints)
        assertTrue("邮箱" in hints)
    }

    @Test
    fun emptyModelKeepsExistingBehavior() {
        val d = decoder(ChineseNgram.Empty)
        assertEquals("油件", d.decode("youjian", fuzzy = false, context = "电子").candidates.first().text)
        assertEquals(0.0, ChineseLM.contextBonus("电子", "邮件", ChineseNgram.Empty), 0.0001)
        assertEquals(0, d.ngram.size)
    }
}
