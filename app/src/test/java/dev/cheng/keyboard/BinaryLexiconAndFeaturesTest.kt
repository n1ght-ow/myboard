package dev.cheng.keyboard

import dev.cheng.keyboard.engine.BinaryLexicon
import dev.cheng.keyboard.engine.CachingLexicon
import dev.cheng.keyboard.engine.Cmd
import dev.cheng.keyboard.engine.EngineAct
import dev.cheng.keyboard.engine.EngineState
import dev.cheng.keyboard.engine.FuzzyConfig
import dev.cheng.keyboard.engine.FuzzyPair
import dev.cheng.keyboard.engine.InputEngine
import dev.cheng.keyboard.engine.LatinDecoder
import dev.cheng.keyboard.engine.PinyinDecoder
import dev.cheng.keyboard.engine.UserLearningPolicy
import dev.cheng.keyboard.ime.ui.mapPreeditOffsetToRaw
import dev.cheng.keyboard.ime.ui.mapRawCursorToPreedit
import dev.cheng.keyboard.model.Candidate
import dev.cheng.keyboard.model.EnterKind
import dev.cheng.keyboard.model.Language
import dev.cheng.keyboard.model.LexRow
import dev.cheng.keyboard.model.MemoryLexicon
import dev.cheng.keyboard.model.Pending
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class BinaryLexiconAndFeaturesTest {

    @Test
    fun binaryLexiconSupportsAllQueryInterfacesAndMatchesExpectedData() {
        val bin = LexiconTestEnv.shared.lexicon.binary
        assertTrue("expected >= 700,000 entries, got ${bin.entryCount}", bin.entryCount >= 700_000)

        val exact = bin.exact("nihao", 10)
        assertTrue(exact.any { it.text == "你好" })

        val prefixed = bin.prefixed("nihao", 10)
        assertTrue(prefixed.all { it.letters.startsWith("nihao") && it.letters.length > 5 })

        val chars = bin.charsStarting("ni", 10)
        assertTrue(chars.isNotEmpty() && chars.all { it.text.length == 1 && it.syllables.startsWith("ni") })

        val spelling = bin.spelling("ni hao", 10)
        assertTrue(spelling.any { it.text == "你好" })

        val spellingStart = bin.spellingStarting("jin t", 2, 10)
        assertTrue(spellingStart.any { it.text == "今天" })

        val initExact = bin.byInitials("nh", 20, exactOnly = true)
        assertTrue(initExact.any { it.text == "你好" })
        assertTrue(initExact.all { it.syllables.count { c -> c == ' ' } + 1 == 2 })

        val initPrefix = bin.byInitials("zgr", 20, exactOnly = false)
        assertTrue(initPrefix.isNotEmpty())

        val phrases = bin.phrasesStarting("人工", 10)
        assertTrue(phrases.any { it.text.startsWith("人工") && it.text.length > 2 })

        val freqs = bin.phraseFreqs(listOf("我们", "时间", "事件", "不存在的词"))
        assertTrue((freqs["我们"] ?: 0) > 500_000)
        assertTrue((freqs["时间"] ?: 0) > (freqs["事件"] ?: 0))
        assertFalse(freqs.containsKey("不存在的词"))
    }

    @Test
    fun cachingLexiconCachesRepeatedLookups() {
        var calls = 0
        val delegate = MemoryLexicon(listOf(LexRow("你好", "ni hao", "nihao", 500_000)))
        val counting = object : dev.cheng.keyboard.model.Lexicon by delegate {
            override fun exact(letters: String, limit: Int): List<LexRow> {
                calls++
                return delegate.exact(letters, limit)
            }
        }
        val cached = CachingLexicon(counting, maxEntries = 16)
        assertEquals(1, cached.exact("nihao", 10).size)
        assertEquals(1, cached.exact("nihao", 10).size)
        assertEquals(1, calls)
        cached.clear()
        assertEquals(1, cached.exact("nihao", 10).size)
        assertEquals(2, calls)
    }

    @Test
    fun granularFuzzyConfigOnlyEnablesSelectedPairs() {
        val env = LexiconTestEnv.shared
        val decoder = PinyinDecoder(env.syllables).also {
            it.lexicon = env.lexicon
            it.latin = env.latin
            it.ngram = env.ngram
        }
        val encoded = FuzzyConfig.of(FuzzyPair.ZH_Z, FuzzyPair.AN_ANG).encode()
        assertEquals(FuzzyConfig.of(FuzzyPair.ZH_Z, FuzzyPair.AN_ANG), FuzzyConfig.decode(encoded))
        assertEquals(FuzzyConfig.All, FuzzyConfig.decode(null))
        assertEquals(FuzzyConfig.None, FuzzyConfig.decode(""))

        // With only z/zh enabled, "zuangkuang" matches "状况" via zh/z alias; n/l only does not.
        val zOnly = decoder.decode(
            "zuangkuang",
            fuzzy = true,
            fuzzyConfig = FuzzyConfig.of(FuzzyPair.ZH_Z),
        ).candidates.take(5).map { it.text }
        assertTrue("z/zh fuzzy should surface 状况: $zOnly", "状况" in zOnly)

        val lOnly = decoder.decode(
            "zuangkuang",
            fuzzy = true,
            fuzzyConfig = FuzzyConfig.of(FuzzyPair.N_L),
        ).candidates.take(5).map { it.text }
        assertFalse("n/l only should not trigger z/zh fuzz for zuangkuang: $lOnly", "状况" in lOnly)
    }

    @Test
    fun blockedSystemWordIsSuppressedAndSingleCharCannotBeBlocked() {
        val decoder = PinyinDecoder(setOf("ni", "hao", "ni")).also {
            it.lexicon = MemoryLexicon(
                listOf(
                    LexRow("你好", "ni hao", "nihao", 800_000),
                    LexRow("拟好", "ni hao", "nihao", 10_000),
                    LexRow("你", "ni", "ni", 500_000),
                ),
            )
        }
        assertFalse(decoder.blockWord("你"))
        assertTrue(decoder.blockWord("你好"))
        val top = decoder.decode("nihao", fuzzy = false).candidates.map { it.text }
        assertFalse("blocked word must not appear: $top", "你好" in top)
        assertTrue("fallback homophone must remain: $top", "拟好" in top)
        assertTrue(decoder.unblockWord("你好"))
        assertEquals("你好", decoder.decode("nihao", fuzzy = false).candidates.first().text)
    }

    @Test
    fun newUserWordColdStartsFast() {
        val base = LocalDateTime.of(2026, 1, 1, 12, 0)
        val decoder = PinyinDecoder(setOf("zhang", "san")).also {
            it.nowProvider = { base }
            it.lexicon = MemoryLexicon(
                listOf(LexRow("章三", "zhang san", "zhangsan", 500_000)),
            )
        }
        assertEquals(2_000, UserLearningPolicy.MAX_WORDS)
        assertEquals(60_000, UserLearningPolicy.USER_BASE_FREQ)
        decoder.learn("张三", "zhang san")
        assertEquals("张三", decoder.decode("zhangsan", fuzzy = false).candidates.first().text)
    }

    @Test
    fun partialSegmentUndoAndMidPreeditEditingWork() {
        val engine = InputEngine(LatinDecoder())
        val start = EngineState(
            language = Language.Chinese,
            raw = "nihaoma",
            preedit = "ni'hao'ma",
            candidates = listOf(Candidate("你", "ni", 100, consumed = 2)),
        )
        val afterPick = engine.reduce(start, EngineAct.Pick(0), EnterKind.Newline)
        assertEquals("haoma", afterPick.state.raw)
        assertEquals("你", afterPick.state.partialText)
        assertEquals(1, afterPick.state.partialSegments.size)

        val undone = engine.reduce(afterPick.state, EngineAct.UndoPartialSegment, EnterKind.Newline)
        assertEquals("nihaoma", undone.state.raw)
        assertEquals("", undone.state.partialText)
        assertTrue(undone.state.partialSegments.isEmpty())
        assertEquals(listOf(Cmd.DeleteCount(1), Cmd.Compose("nihaoma")), undone.cmds)
        assertEquals(Pending.Pinyin, undone.pending)

        // Mid-preedit cursor insert and delete
        val positioned = engine.reduce(
            EngineState(language = Language.Chinese, raw = "nhao", preedit = "n'hao"),
            EngineAct.SetRawCursor(1),
            EnterKind.Newline,
        )
        assertEquals(1, positioned.state.rawCursor)
        val inserted = engine.reduce(positioned.state, EngineAct.Letter('i', null, ""), EnterKind.Newline)
        assertEquals("nihao", inserted.state.raw)
        assertEquals(2, inserted.state.rawCursor)
        val deleted = engine.reduce(inserted.state, EngineAct.Backspace, EnterKind.Newline)
        assertEquals("nhao", deleted.state.raw)
        assertEquals(1, deleted.state.rawCursor)

        // Cursor mapping helpers
        assertEquals(3, mapRawCursorToPreedit("ni'hao", 2))
        assertEquals(2, mapPreeditOffsetToRaw("ni'hao", 3, "nihao"))
    }
}
