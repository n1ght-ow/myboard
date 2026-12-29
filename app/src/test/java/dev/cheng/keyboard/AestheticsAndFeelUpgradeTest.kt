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
import dev.cheng.keyboard.ime.ui.computeBottomDockPadDp
import dev.cheng.keyboard.ime.ui.computeTopCornerRadiusDp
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
import kotlin.math.sin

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

    private fun pathThrough(letters: String, stepMs: Long = 18L, jitterPx: Float = 0f): List<GlidePoint> {
        val pts = ArrayList<GlidePoint>()
        var t = 0L
        var stepIdx = 0
        for (i in 0 until letters.lastIndex) {
            val a = coords.getValue(letters[i])
            val b = coords.getValue(letters[i + 1])
            for (s in 0..4) {
                val f = s / 5f
                val jx = if (jitterPx > 0f && s in 1..3) sin(stepIdx * 1.7f) * jitterPx else 0f
                val jy = if (jitterPx > 0f && s in 1..3) sin(stepIdx * 2.3f + 0.8f) * jitterPx else 0f
                pts += GlidePoint(
                    a.x + (b.x - a.x) * f + jx,
                    a.y + (b.y - a.y) * f + jy,
                    t,
                )
                t += stepMs
                stepIdx++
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
    fun glideTrackerActivatesOnVerticalFirstWordAndIgnoresPureVerticalFlick() {
        val tracker = GlideTracker()
        val n = placement.keys.first { it.model.id == "l-n" }
        val i = placement.keys.first { it.model.id == "l-i" }
        val h = placement.keys.first { it.model.id == "l-h" }
        val a = placement.keys.first { it.model.id == "l-a" }
        val o = placement.keys.first { it.model.id == "l-o" }

        // Pure vertical flick up on single key (even crossing into row above) does not activate
        tracker.begin(n.model, n.x + n.w * 0.5f, n.y + n.h * 0.5f, 0L, enabled = true, refKeyWidthPx = n.w)
        assertFalse(tracker.move(n.model, n.x + n.w * 0.5f, n.y - 60f, 55L, gestureBlocked = false).active)
        assertNull(tracker.finish())

        // Vertical-first glide n -> i -> h -> a -> o activates cleanly
        tracker.begin(n.model, n.x + n.w * 0.5f, n.y + n.h * 0.5f, 0L, enabled = true, refKeyWidthPx = n.w)
        tracker.move(i.model, i.x + i.w * 0.5f, i.y + i.h * 0.5f, 30L, gestureBlocked = false)
        val activated = tracker.move(h.model, h.x + h.w * 0.5f, h.y + h.h * 0.5f, 60L, gestureBlocked = false)
        assertTrue(activated.active)
        tracker.move(a.model, a.x + a.w * 0.5f, a.y + a.h * 0.5f, 90L, gestureBlocked = false)
        tracker.move(o.model, o.x + o.w * 0.5f, o.y + o.h * 0.5f, 120L, gestureBlocked = false)
        assertNotNull(tracker.finish())

        // Tap does not activate
        tracker.begin(a.model, a.x + a.w * 0.5f, a.y + a.h * 0.5f, 0L, enabled = true, refKeyWidthPx = a.w)
        assertFalse(tracker.move(a.model, a.x + a.w * 0.5f + 8f, a.y + a.h * 0.5f + 4f, 40L, gestureBlocked = false).active)
        assertNull(tracker.finish())

        // Long-press armed aborts glide
        tracker.begin(a.model, a.x + a.w * 0.5f, a.y + a.h * 0.5f, 0L, enabled = true, refKeyWidthPx = a.w)
        assertFalse(tracker.move(h.model, h.x + h.w * 0.5f, h.y + h.h * 0.5f, 400L, gestureBlocked = true).active)
        assertNull(tracker.finish())
    }

    @Test
    fun glideDecoderRecognizesCurvedAndNoisyEnglishWords() {
        val vocab = listOf(
            "the" to 100_000,
            "hello" to 40_000,
            "world" to 35_000,
            "keyboard" to 12_000,
            "good" to 55_000,
            "house" to 25_000,
            "water" to 22_000,
            "great" to 20_000,
            "where" to 28_000,
            "help" to 19_000,
            "hold" to 17_000,
        )
        for (target in listOf("hello", "world", "the", "keyboard", "good", "where")) {
            val result = decodeEnglishGlide(pathThrough(target, jitterPx = 22f), coords, vocab, maxResults = 3)
            assertEquals("Expected $target at rank 1, got ${result.map { it.text }}", target, result.firstOrNull()?.text)
        }
    }

    @Test
    fun glideDecoderRecognizesCurvedPinyinVocabAndBeamFallback() {
        val vocab = listOf(
            "nihao" to 900_000,
            "women" to 850_000,
            "shenme" to 800_000,
            "xiexie" to 780_000,
            "keyi" to 720_000,
            "wo" to 950_000,
            "ni" to 940_000,
            "ta" to 920_000,
            "shi" to 910_000,
            "bu" to 890_000,
            "hao" to 880_000,
            "men" to 600_000,
        )
        val syllables = listOf("ni", "hao", "wo", "men", "ta", "de", "shi", "xie", "ma", "ne", "ba", "zai", "shen", "me", "ke", "yi")
        for (target in listOf("nihao", "women", "shenme", "xiexie", "keyi", "wo")) {
            val got = decodePinyinGlide(pathThrough(target, jitterPx = 20f), coords, syllables, vocab = vocab, maxResults = 3)
            assertEquals("Expected $target at rank 1 with vocab, got $got", target, got.firstOrNull())
        }

        // Beam fallback without vocab still works
        val beamNiHao = decodePinyinGlide(pathThrough("nihao"), coords, syllables, lexiconBoost = { it == "nihao" })
        assertTrue("Expected nihao in $beamNiHao", "nihao" in beamNiHao)
        val beamShi = decodePinyinGlide(pathThrough("shi"), coords, syllables, lexiconBoost = { it == "shi" })
        assertTrue("Expected shi in $beamShi", "shi" in beamShi)
    }

    @Test
    fun inputEngineHandlesGlideEnglishGlidePinyinAndOneTapWholeWordUndo() {
        val engine = InputEngine(LatinDecoder())
        val enStart = EngineState(language = Language.English, shift = ShiftState.Once)
        val cands = listOf(Candidate("hello", "hello", 1000))
        val enStep = engine.reduce(enStart, EngineAct.GlideEnglish("hello", cands), EnterKind.Done)
        assertEquals("Hello", enStep.state.raw)
        assertEquals(ShiftState.Off, enStep.state.shift)
        assertEquals("Hello", enStep.state.candidates.first().text)
        assertTrue(enStep.state.glideComposed)

        val enUndo = engine.reduce(enStep.state, EngineAct.Backspace, EnterKind.Done)
        assertEquals("", enUndo.state.raw)
        assertFalse(enUndo.state.glideComposed)
        assertEquals(listOf<Cmd>(Cmd.ClearCompose), enUndo.cmds)

        val zhStart = EngineState(language = Language.Chinese)
        val zhStep = engine.reduce(zhStart, EngineAct.GlidePinyin("nihao"), EnterKind.Done)
        assertEquals("nihao", zhStep.state.raw)
        assertTrue(zhStep.state.glideComposed)
        assertEquals(listOf<Cmd>(Cmd.Compose("nihao")), zhStep.cmds)

        val zhUndo = engine.reduce(zhStep.state, EngineAct.Backspace, EnterKind.Done)
        assertEquals("", zhUndo.state.raw)
        assertFalse(zhUndo.state.glideComposed)
        assertEquals(listOf<Cmd>(Cmd.ClearCompose), zhUndo.cmds)
    }

    @Test
    fun firstBackspaceDismissesAssociationBarAndSecondDeletesChar() {
        val engine = InputEngine(LatinDecoder())

        // Chinese post-pick association candidates
        val zhAssoc = EngineState(
            language = Language.Chinese,
            raw = "",
            associating = true,
            candidates = listOf(Candidate("的", "de", 1000), Candidate("了", "le", 900)),
        )
        val firstZh = engine.reduce(zhAssoc, EngineAct.Backspace, EnterKind.Done)
        assertFalse(firstZh.state.associating)
        assertTrue(firstZh.state.candidates.isEmpty())
        assertTrue(firstZh.cmds.isEmpty())

        val secondZh = engine.reduce(firstZh.state, EngineAct.Backspace, EnterKind.Done)
        assertEquals(listOf<Cmd>(Cmd.DeleteOne), secondZh.cmds)

        // English next-word association without undoAutocorrect
        val enAssoc = EngineState(
            language = Language.English,
            raw = "",
            associating = true,
            candidates = listOf(Candidate("world", "world", 1000)),
        )
        val firstEn = engine.reduce(enAssoc, EngineAct.Backspace, EnterKind.Done)
        assertFalse(firstEn.state.associating)
        assertTrue(firstEn.state.candidates.isEmpty())
        assertTrue(firstEn.cmds.isEmpty())

        val secondEn = engine.reduce(firstEn.state, EngineAct.Backspace, EnterKind.Done)
        assertEquals(listOf<Cmd>(Cmd.DeleteOne), secondEn.cmds)

        // English undoAutocorrect still takes priority over association bar dismissal
        val enUndo = enAssoc.copy(undoAutocorrect = "teh" to 4)
        val undoStep = engine.reduce(enUndo, EngineAct.Backspace, EnterKind.Done)
        assertEquals("teh", undoStep.state.raw)
        assertEquals(listOf<Cmd>(Cmd.DeleteCount(4), Cmd.Compose("teh")), undoStep.cmds)
    }

    @Test
    fun computeBottomDockPadDpHandlesNavigationModes() {
        // 3-button / 2-button navigation bar: clear full system bar height
        assertEquals(48f, computeBottomDockPadDp(tappableBottomDp = 48f, visibleNavBottomDp = 48f, composeNavBottomDp = 48f), 0.01f)
        // OEM 3-button fallback via navigationBars only
        assertEquals(48f, computeBottomDockPadDp(tappableBottomDp = 0f, visibleNavBottomDp = 48f, composeNavBottomDp = 0f), 0.01f)
        // Gesture navigation with HyperOS pill
        assertEquals(6f, computeBottomDockPadDp(tappableBottomDp = 0f, visibleNavBottomDp = 10f, composeNavBottomDp = 10f), 0.01f)
        // Gesture navigation with Pixel pill
        assertEquals(6f, computeBottomDockPadDp(tappableBottomDp = 0f, visibleNavBottomDp = 24f, composeNavBottomDp = 24f), 0.01f)
        // Gesture navigation with tiny pill
        assertEquals(4f, computeBottomDockPadDp(tappableBottomDp = 0f, visibleNavBottomDp = 2f, composeNavBottomDp = 2f), 0.01f)
        // Full-screen gesture mode with hidden indicator bar
        assertEquals(4f, computeBottomDockPadDp(tappableBottomDp = 0f, visibleNavBottomDp = 0f, composeNavBottomDp = 0f), 0.01f)
    }

    @Test
    fun computeTopCornerRadiusDpMirrorsDeviceCornersAndFallsBack() {
        // Redmi K80 Pro: 32dp (120px @ 600dpi)
        assertEquals(32f, computeTopCornerRadiusDp(bottomCornerDp = 32f, landscape = false), 0.01f)
        assertEquals(24f, computeTopCornerRadiusDp(bottomCornerDp = 32f, landscape = true), 0.01f)
        // Fallback when OS does not expose rounded corner insets
        assertEquals(22f, computeTopCornerRadiusDp(bottomCornerDp = 0f, landscape = false), 0.01f)
        assertEquals(16f, computeTopCornerRadiusDp(bottomCornerDp = 0f, landscape = true), 0.01f)
        // Clamping extreme values
        assertEquals(36f, computeTopCornerRadiusDp(bottomCornerDp = 48f, landscape = false), 0.01f)
        assertEquals(16f, computeTopCornerRadiusDp(bottomCornerDp = 8f, landscape = false), 0.01f)
    }

    @Test
    fun finishingPartialChinesePickClearsPartialSegmentsForAssociationMode() {
        val engine = InputEngine(LatinDecoder())
        val start = EngineState(
            language = Language.Chinese,
            raw = "woshinibaba",
            preedit = "wo'shi'ni'ba'ba",
            candidates = listOf(Candidate("我", "wo", 1000, consumed = 2)),
        )
        val firstPick = engine.reduce(start, EngineAct.Pick(0), EnterKind.Done)
        assertEquals("shinibaba", firstPick.state.raw)
        assertEquals("我", firstPick.state.partialText)
        assertEquals(1, firstPick.state.partialSegments.size)

        val remainingState = firstPick.state.copy(
            candidates = listOf(Candidate("是你爸爸", "shi ni ba ba", 1000, consumed = 9)),
        )
        val finalPick = engine.reduce(remainingState, EngineAct.Pick(0), EnterKind.Done)
        assertEquals("", finalPick.state.raw)
        assertTrue(finalPick.state.associating)
        assertEquals("", finalPick.state.partialText)
        assertTrue(finalPick.state.partialSegments.isEmpty())
        assertEquals(-1, finalPick.state.rawCursor)

        val withAssoc = finalPick.state.copy(
            candidates = listOf(Candidate("的", "de", 1000), Candidate("妈妈", "ma ma", 900)),
        )
        val dismiss = engine.reduce(withAssoc, EngineAct.Backspace, EnterKind.Done)
        assertFalse(dismiss.state.associating)
        assertTrue(dismiss.state.candidates.isEmpty())
        assertTrue(dismiss.cmds.isEmpty())
    }
}
