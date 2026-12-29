package dev.cheng.keyboard

import dev.cheng.keyboard.engine.Cmd
import dev.cheng.keyboard.engine.EngineAct
import dev.cheng.keyboard.engine.EngineState
import dev.cheng.keyboard.engine.InputEngine
import dev.cheng.keyboard.engine.LatinDecoder
import dev.cheng.keyboard.engine.decodeEnglishGlide
import dev.cheng.keyboard.engine.decodePinyinGlide
import dev.cheng.keyboard.engine.letterCoordsOf
import dev.cheng.keyboard.engine.normalizeSmartDigitPunctuation
import dev.cheng.keyboard.ime.gesture.BackspaceHint
import dev.cheng.keyboard.ime.gesture.GlideTracker
import dev.cheng.keyboard.ime.gesture.HapticKind
import dev.cheng.keyboard.ime.gesture.KeyGesture
import dev.cheng.keyboard.ime.layout.hitKey
import dev.cheng.keyboard.ime.layout.placeKeys
import dev.cheng.keyboard.model.Candidate
import dev.cheng.keyboard.model.EnterKind
import dev.cheng.keyboard.model.GlidePoint
import dev.cheng.keyboard.model.KeyKind
import dev.cheng.keyboard.model.KeyModel
import dev.cheng.keyboard.model.KeyboardPage
import dev.cheng.keyboard.model.Language
import dev.cheng.keyboard.model.ShiftState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AestheticsAndFeelUpgradeTest {
    private val placement = placeKeys(
        page = KeyboardPage.Letters,
        language = Language.English,
        widthPx = 1080f,
        keyHeightPx = 144f,
        gapX = 18f,
        gapY = 30f,
        sidePx = 12f,
    )
    private val coords = letterCoordsOf(placement.keys)

    private fun pathThrough(letters: String, stepMs: Long = 18L): List<GlidePoint> {
        val pts = ArrayList<GlidePoint>()
        var t = 0L
        for (i in 0 until letters.lastIndex) {
            val a = coords.getValue(letters[i])
            val b = coords.getValue(letters[i + 1])
            for (s in 0..4) {
                val f = s / 5f
                pts += GlidePoint(a.x + (b.x - a.x) * f, a.y + (b.y - a.y) * f, t)
                t += stepMs
            }
        }
        val last = coords.getValue(letters.last())
        pts += GlidePoint(last.x, last.y, t)
        return pts
    }

    @Test
    fun backspaceDirectSwipeLeftDeletesByWordAndResetsOnUp() {
        val bs = KeyModel("backspace", KeyKind.Backspace, "")
        val g = KeyGesture(slopPx = 16f, caseSlopPx = 34f, swipePx = 36f)
        assertEquals(HapticKind.Delete, g.down(bs, 300f, 100f, 0L).haptic)
        val first = g.move(268f, 100f, 40L, bs)
        assertEquals(BackspaceHint.SwipeDelete, first.backspaceHint)
        assertEquals(listOf(EngineAct.BackspaceWord), first.actions)
        assertEquals(HapticKind.Delete, first.haptic)
        assertFalse(g.canRollover())
        assertNull(g.nextAlarm(40L))

        val second = g.move(230f, 100f, 80L, bs)
        assertEquals(BackspaceHint.SwipeDelete, second.backspaceHint)
        assertEquals(listOf(EngineAct.BackspaceWord), second.actions)

        val up = g.up()
        assertTrue(up.actions.isEmpty())
        assertEquals(BackspaceHint.None, up.backspaceHint)
        assertNull(up.haptic)

        // Fresh hold starts back at 50ms tier after reset
        g.down(bs, 300f, 100f, 200L)
        g.alarm(600L)
        assertEquals(650L, g.nextAlarm(600L))
    }

    @Test
    fun spacebarCursorSlidingAcceleratesOnFastFlick() {
        val space = KeyModel("space", KeyKind.Space, "")
        val g = KeyGesture(slopPx = 16f, caseSlopPx = 34f, swipePx = 36f)
        g.down(space, 200f, 100f, 0L)
        val start = g.move(230f, 100f, 50L, space)
        assertEquals(listOf(EngineAct.MoveCursor(1)), start.actions)

        // Slow drag: 25px over 100ms => speed ~6.9 swipes/sec => 1x
        val slow = g.move(255f, 100f, 150L, space)
        assertEquals(listOf(EngineAct.MoveCursor(1)), slow.actions)

        // Fast flick: 25px over 10ms => speed ~69 swipes/sec => 3x
        val fast = g.move(280f, 100f, 160L, space)
        assertEquals(listOf(EngineAct.MoveCursor(3)), fast.actions)
    }

    @Test
    fun smartDigitPunctuationConvertsPeriodAndColonAfterDigitInChinese() {
        assertEquals(".", normalizeSmartDigitPunctuation("。", "3", Language.Chinese, composing = false))
        assertEquals(":", normalizeSmartDigitPunctuation("：", "12", Language.Chinese, composing = false))
        assertEquals("。", normalizeSmartDigitPunctuation("。", "你好", Language.Chinese, composing = false))
        assertEquals("。", normalizeSmartDigitPunctuation("。", "3", Language.Chinese, composing = true))
        assertEquals("。", normalizeSmartDigitPunctuation("。", "3", Language.English, composing = false))
        assertEquals("，", normalizeSmartDigitPunctuation("，", "3", Language.Chinese, composing = false))
    }

    @Test
    fun doubleSpacePeriodSettingGatesPeriodInsertion() {
        val engine = InputEngine(LatinDecoder())
        val enabled = EngineState(language = Language.English, autoSpace = true, doubleSpacePeriod = true)
        val disabled = enabled.copy(doubleSpacePeriod = false)
        assertEquals(listOf<Cmd>(Cmd.DeleteOne, Cmd.Commit(". ")), engine.reduce(enabled, EngineAct.Space, EnterKind.Done).cmds)
        assertEquals(listOf<Cmd>(Cmd.Commit(" ")), engine.reduce(disabled, EngineAct.Space, EnterKind.Done).cmds)
    }

    @Test
    fun optionalNumberRowPlacesTenNonOverlappingKeys() {
        val withRow = placeKeys(
            page = KeyboardPage.Letters,
            language = Language.Chinese,
            widthPx = 1080f,
            keyHeightPx = 144f,
            gapX = 18f,
            gapY = 30f,
            sidePx = 12f,
            showNumberRow = true,
        )
        assertTrue(withRow.height > placement.height)
        val numKeys = withRow.keys.filter { it.model.id.startsWith("row-num-") }
        assertEquals(10, numKeys.size)
        assertEquals(listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"), numKeys.map { it.model.label })
        for (key in numKeys) {
            val hit = hitKey(withRow.keys, key.x + key.w * 0.5f, key.y + key.h * 0.5f)
            assertEquals(key.model.id, hit?.model?.id)
            assertTrue(key.y + key.h < withRow.keys.first { it.model.id == "l-q" }.y)
        }
    }

    @Test
    fun glideTrackerActivatesOnMultiKeyGlideAndIgnoresTapOrVerticalFlick() {
        val tracker = GlideTracker()
        val a = placement.keys.first { it.model.id == "l-a" }.model
        val s = placement.keys.first { it.model.id == "l-s" }.model
        val d = placement.keys.first { it.model.id == "l-d" }.model

        // Tap does not activate
        tracker.begin(a, 100f, 200f, 0L, enabled = true, refKeyWidthPx = 90f)
        assertFalse(tracker.move(a, 108f, 204f, 40L, gestureBlocked = false).active)
        assertNull(tracker.finish())

        // Vertical flick on same key does not activate
        tracker.begin(a, 100f, 200f, 0L, enabled = true, refKeyWidthPx = 90f)
        assertFalse(tracker.move(a, 100f, 70f, 50L, gestureBlocked = false).active)
        assertNull(tracker.finish())

        // Horizontal glide across A -> S -> D activates
        tracker.begin(a, 100f, 200f, 0L, enabled = true, refKeyWidthPx = 90f)
        tracker.move(s, 190f, 200f, 30L, gestureBlocked = false)
        val res = tracker.move(d, 280f, 200f, 60L, gestureBlocked = false)
        assertTrue(res.active)
        assertNotNull(tracker.finish())

        // Blocked by popup aborts glide
        tracker.begin(a, 100f, 200f, 0L, enabled = true, refKeyWidthPx = 90f)
        assertFalse(tracker.move(s, 220f, 200f, 30L, gestureBlocked = true).active)
        assertNull(tracker.finish())
    }

    @Test
    fun glideDecoderRecognizesCommonEnglishWords() {
        val vocab = listOf(
            "the" to 100_000,
            "hello" to 40_000,
            "world" to 35_000,
            "keyboard" to 12_000,
            "house" to 25_000,
            "water" to 22_000,
            "great" to 20_000,
            "where" to 18_000,
            "help" to 19_000,
            "hold" to 17_000,
        )
        for (target in listOf("hello", "world", "the", "keyboard")) {
            val result = decodeEnglishGlide(pathThrough(target), coords, vocab, maxResults = 3)
            assertTrue("Expected $target in top 3, got ${result.map { it.text }}", result.any { it.text == target })
            assertEquals("Expected $target at rank 1", target, result.first().text)
        }
    }

    @Test
    fun glideDecoderRecognizesCommonPinyinPaths() {
        val syllables = listOf("ni", "hao", "wo", "men", "ta", "de", "shi", "xie", "ma", "ne", "ba", "zai")
        val niHao = decodePinyinGlide(pathThrough("nihao"), coords, syllables, lexiconBoost = { it == "nihao" })
        assertTrue("Expected nihao in $niHao", "nihao" in niHao)

        val woMen = decodePinyinGlide(pathThrough("women"), coords, syllables, lexiconBoost = { it == "women" })
        assertTrue("Expected women in $woMen", "women" in woMen)

        val shi = decodePinyinGlide(pathThrough("shi"), coords, syllables, lexiconBoost = { it == "shi" })
        assertTrue("Expected shi in $shi", "shi" in shi)
    }

    @Test
    fun inputEngineHandlesGlideEnglishAndGlidePinyin() {
        val engine = InputEngine(LatinDecoder())
        val enStart = EngineState(language = Language.English, shift = ShiftState.Once)
        val cands = listOf(Candidate("hello", "hello", 1000))
        val enStep = engine.reduce(enStart, EngineAct.GlideEnglish("hello", cands), EnterKind.Done)
        assertEquals("Hello", enStep.state.raw)
        assertEquals(ShiftState.Off, enStep.state.shift)
        assertEquals("Hello", enStep.state.candidates.first().text)

        val zhStart = EngineState(language = Language.Chinese)
        val zhStep = engine.reduce(zhStart, EngineAct.GlidePinyin("nihao"), EnterKind.Done)
        assertEquals("nihao", zhStep.state.raw)
        assertEquals(listOf<Cmd>(Cmd.Compose("nihao")), zhStep.cmds)
    }
}
