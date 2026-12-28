package dev.cheng.keyboard

import dev.cheng.keyboard.engine.EngineAct
import dev.cheng.keyboard.engine.EngineState
import dev.cheng.keyboard.engine.PinyinDecoder
import dev.cheng.keyboard.engine.UserLearningPolicy
import dev.cheng.keyboard.engine.UserWordRecord
import dev.cheng.keyboard.model.EnterKind
import dev.cheng.keyboard.model.LexRow
import dev.cheng.keyboard.model.MemoryLexicon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class UserLearningTest {
    private val base = LocalDateTime.of(2026, 1, 1, 12, 0)

    @Test
    fun explicitLearningOnlyForNonTopPicksOrManualComposition() {
        val idle = EngineState()
        assertFalse(UserLearningPolicy.isExplicitLearning(EngineAct.Pick(0), idle))
        assertTrue(UserLearningPolicy.isExplicitLearning(EngineAct.Pick(1), idle))
        assertFalse(UserLearningPolicy.isExplicitLearning(EngineAct.Space, idle))
        assertFalse(UserLearningPolicy.isExplicitLearning(EngineAct.Paste("你好"), idle))
        val composing = EngineState(partialText = "有", partialSyllables = "you")
        assertTrue(UserLearningPolicy.isExplicitLearning(EngineAct.Pick(0), composing))
        assertTrue(UserLearningPolicy.isExplicitLearning(EngineAct.Space, composing))
    }

    @Test
    fun implicitObservationOnlyUpdatesBoundedContextStats() {
        val decoder = PinyinDecoder(setOf("hao", "wo", "men")).apply {
            nowProvider = { base }
            lexicon = MemoryLexicon(listOf(LexRow("好", "hao", "hao", 7_000_000)))
        }
        repeat(100) { decoder.observeWord("好", "hao", "我们") }
        assertTrue("implicit commits must not learn user words", decoder.userWordRecords().isEmpty())
        val linked = decoder.associate("我们").firstOrNull { it.text == "好" }
        assertTrue("context association should still be observed", linked != null)
        val count = decoder.bigramEntriesFor("我们", "好").maxOfOrNull { it.third } ?: 0
        assertEquals(UserLearningPolicy.MAX_BIGRAM_COUNT, count)
    }

    @Test
    fun explicitEvidenceIsCappedAndDecaysBackToCorpusRanking() {
        val decoder = PinyinDecoder(setOf("hao")).apply {
            nowProvider = { base }
            lexicon = MemoryLexicon(
                listOf(
                    LexRow("好", "hao", "hao", 7_000_000),
                    LexRow("号", "hao", "hao", 500_000),
                ),
            )
        }
        decoder.learn("号", "hao")
        assertEquals("号", decoder.decode("hao", fuzzy = false).candidates.first().text)
        val first = decoder.userWordRecords().single()
        assertEquals(1, first.evidence)

        repeat(120) { decoder.learn("号", "hao") }
        val capped = decoder.userWordRecords().single()
        assertEquals(UserLearningPolicy.MAX_EVIDENCE, capped.evidence)
        val boost = UserLearningPolicy.boost(capped.evidence, capped.updatedAt, capped.updatedAt)
        assertEquals(UserLearningPolicy.BOOST_MAX, boost, 0.0001)

        val later = base.plusDays(730)
        decoder.nowProvider = { later }
        assertEquals("好", decoder.decode("hao", fuzzy = false).candidates.first().text)
        decoder.loadUserEntries(decoder.userWordRecords())
        assertTrue("expired evidence should be pruned on reload", decoder.userWordRecords().isEmpty())
    }

    @Test
    fun legacyAutoLearnedRowsCarryNoBoost() {
        val decoder = PinyinDecoder(setOf("hao")).apply {
            nowProvider = { base }
            lexicon = MemoryLexicon(
                listOf(
                    LexRow("好", "hao", "hao", 7_000_000),
                    LexRow("号", "hao", "hao", 500_000),
                ),
            )
        }
        decoder.loadUser(listOf(LexRow("号", "hao", "hao", 1_200_000_000)))
        val legacy = decoder.userWordRecords().single()
        assertEquals(0, legacy.evidence)
        assertEquals("好", decoder.decode("hao", fuzzy = false).candidates.first().text)
    }

    @Test
    fun learnedUserWordCannotBypassExactCorpusProtectionThroughDifferentLettersGuess() {
        val decoder = PinyinDecoder(setOf("zhe", "ze")).apply {
            nowProvider = { base }
            lexicon = MemoryLexicon(listOf(LexRow("这", "zhe", "zhe", 5_000)))
        }
        repeat(UserLearningPolicy.MAX_EVIDENCE) { decoder.learn("泽", "ze") }
        val eligible = decoder.userWordRecords().single()
        val boost = UserLearningPolicy.boost(eligible.evidence, eligible.updatedAt, eligible.updatedAt)
        // The boosted guess would sit ahead of the exact word before exact-word protection runs.
        assertTrue(
            "test setup must give the user word enough boost to lead before protection",
            boost + kotlin.math.ln(UserLearningPolicy.USER_BASE_FREQ.toDouble()) - 4.62 >
                kotlin.math.ln(5_000.0),
        )
        val decoded = decoder.decode("zhe", fuzzy = true)
        assertEquals("这", decoded.candidates.first().text)
        assertTrue(
            "learned fuzzy guess should still be offered behind the exact word: " +
                decoded.candidates.take(5).map { it.text },
            decoded.candidates.any { it.text == "泽" },
        )
    }

    @Test
    fun wordAndBigramTablesAreBounded() {
        val records = (0 until 900).map { index ->
            UserWordRecord("词$index", "ci", "ci", 1, base.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli())
        }
        val pruned = UserLearningPolicy.prune(records, base.plusYears(3).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli())
        assertTrue(pruned.isEmpty())

        val nowMs = base.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val fresh = (0 until 2_500).map { index -> UserWordRecord("词$index", "ci", "ci", 2, nowMs) }
        assertEquals(UserLearningPolicy.MAX_WORDS, UserLearningPolicy.prune(fresh, nowMs).size)

        val bigrams = HashMap<String, MutableMap<String, Int>>()
        val bucket = HashMap<String, Int>()
        for (index in 0 until 20) bucket["词$index"] = index + 1
        bigrams["前"] = bucket
        UserLearningPolicy.trimBigrams(bigrams)
        assertEquals(UserLearningPolicy.MAX_BIGRAM_NEXT_PER_KEY, bigrams.getValue("前").size)
        assertTrue(bigrams.getValue("前").containsKey("词19"))
    }
}
