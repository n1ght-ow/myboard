package dev.cheng.keyboard

import dev.cheng.keyboard.ai.TRANSLATE_PROMPT
import dev.cheng.keyboard.ai.TranslateTarget
import dev.cheng.keyboard.ai.defaultAskPresets
import dev.cheng.keyboard.data.decodeRecentTokens
import dev.cheng.keyboard.data.encodeRecentTokens
import dev.cheng.keyboard.engine.AskDraftState
import dev.cheng.keyboard.engine.Cmd
import dev.cheng.keyboard.engine.EngineAct
import dev.cheng.keyboard.engine.EngineState
import dev.cheng.keyboard.engine.InputEngine
import dev.cheng.keyboard.engine.LatinDecoder
import dev.cheng.keyboard.engine.PinyinDecoder
import dev.cheng.keyboard.engine.editAskDraft
import dev.cheng.keyboard.engine.moveDraftCursor
import dev.cheng.keyboard.engine.snapDraftCursor
import android.view.inputmethod.InputConnection
import dev.cheng.keyboard.ime.EditorBridge
import dev.cheng.keyboard.ime.HardwareKeyCodes
import dev.cheng.keyboard.ime.HardwareKeyInput
import dev.cheng.keyboard.ime.emoji.emojiCategories
import dev.cheng.keyboard.ime.emoji.emojisForPinyin
import dev.cheng.keyboard.ime.gesture.KeyGesture
import dev.cheng.keyboard.ime.mapHardwareKey
import dev.cheng.keyboard.ime.trailingBracketEmoticon
import java.lang.reflect.Proxy
import dev.cheng.keyboard.model.Candidate
import dev.cheng.keyboard.model.Choice
import dev.cheng.keyboard.model.EnterKind
import dev.cheng.keyboard.model.KeyKind
import dev.cheng.keyboard.model.KeyModel
import dev.cheng.keyboard.model.KeyboardPage
import dev.cheng.keyboard.model.Language
import dev.cheng.keyboard.model.LexRow
import dev.cheng.keyboard.model.MemoryLexicon
import dev.cheng.keyboard.model.Pending
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EnhancementsTest {
    @Test
    fun recentTokensRoundTripDeduplicatesAndCaps() {
        val raw = listOf("😀", "", "  ", "🔥", "😀", "👍", "🎉", "🚀")
        val encoded = encodeRecentTokens(raw, limit = 4)
        assertEquals(listOf("😀", "🔥", "👍", "🎉"), decodeRecentTokens(encoded, limit = 4))
        assertTrue(decodeRecentTokens(null).isEmpty())
        assertTrue(decodeRecentTokens("not-json").isEmpty())
    }

    @Test
    fun emojiCategoriesAreNonEmptyUniqueAndDuplicateFree() {
        assertTrue(emojiCategories.size >= 8)
        assertEquals(emojiCategories.size, emojiCategories.map { it.id }.toSet().size)
        for (category in emojiCategories) {
            assertTrue("Empty category ${category.id}", category.emojis.isNotEmpty())
            assertEquals("Duplicate emoji in ${category.id}", category.emojis.distinct(), category.emojis)
        }
    }

    @Test
    fun emojisForPinyinMatchesCommonWordsAndIgnoresSingleLetters() {
        assertTrue(emojisForPinyin("a").isEmpty())
        assertTrue(emojisForPinyin("k").isEmpty())
        assertTrue("😄" in emojisForPinyin("kaixin"))
        assertTrue("🙏" in emojisForPinyin("xiexie"))
        assertTrue("💪" in emojisForPinyin("jiayou"))
        assertTrue("❤️" in emojisForPinyin("aixin"))
        assertTrue(emojisForPinyin("kaixin").size <= 2)
    }

    @Test
    fun pinyinDecoderPlacesEmojiAfterTopThreeAndConsumesAllLetters() {
        val decoder = PinyinDecoder(setOf("kai", "xin"))
        decoder.lexicon = MemoryLexicon(
            listOf(
                LexRow("开心", "kai xin", "kaixin", 500_000),
                LexRow("开信", "kai xin", "kaixin", 120_000),
                LexRow("凯旋", "kai xin", "kaixin", 80_000),
                LexRow("凯新", "kai xin", "kaixin", 50_000),
            ),
        )
        val decoded = decoder.decode("kaixin", fuzzy = false)
        assertEquals("开心", decoded.candidates[0].text)
        val emojiIndex = decoded.candidates.indexOfFirst { it.text == "😄" }
        assertTrue("Emoji should not displace top 3, got index $emojiIndex in ${decoded.candidates}", emojiIndex >= 3)
        assertEquals(6, decoded.candidates[emojiIndex].consumed)
    }

    @Test
    fun pickingEmojiCandidateCommitsWithoutAssociateOrLearning() {
        val engine = InputEngine(LatinDecoder())
        val state = EngineState(
            language = Language.Chinese,
            raw = "kaixin",
            preedit = "kai'xin",
            candidates = listOf(
                Candidate("开心", "kai xin", 500_000, consumed = 6),
                Candidate("😄", "", 100, consumed = 6),
            ),
        )
        val step = engine.reduce(state, EngineAct.Pick(1), EnterKind.Newline)
        assertEquals(listOf(Cmd.Commit("😄")), step.cmds)
        assertEquals(Pending.None, step.pending)
        assertTrue(step.cmds.none { it is Cmd.LearnZh || it is Cmd.LearnEn })
    }

    @Test
    fun emojiPageReturnsToPreviousNonPanelPage() {
        val engine = InputEngine(LatinDecoder())
        val opened = engine.reduce(EngineState(page = KeyboardPage.Number), EngineAct.Page(KeyboardPage.Emoji), EnterKind.Newline).state
        assertEquals(KeyboardPage.Emoji, opened.page)
        assertEquals(KeyboardPage.Number, opened.symbolReturnPage)
        val toSymbols = engine.reduce(opened, EngineAct.Page(KeyboardPage.Symbols), EnterKind.Newline).state
        assertEquals(KeyboardPage.Symbols, toSymbols.page)
        assertEquals(KeyboardPage.Number, toSymbols.symbolReturnPage)
        val closed = engine.reduce(toSymbols, EngineAct.CloseSymbols, EnterKind.Newline).state
        assertEquals(KeyboardPage.Number, closed.page)
    }

    @Test
    fun languageKeyLongPressSwitchesInputMethodWhileTapTogglesLanguage() {
        val gesture = KeyGesture(slopPx = 16f, caseSlopPx = 34f, swipePx = 36f)
        val langKey = KeyModel("lang", KeyKind.Language, "")

        gesture.down(langKey, 0f, 0f, 0L)
        val tap = gesture.up()
        assertEquals(listOf(EngineAct.Language), tap.actions)

        gesture.down(langKey, 0f, 0f, 100L)
        assertEquals(450L, gesture.nextAlarm(100L))
        val triggered = gesture.alarm(450L)
        assertEquals(listOf(EngineAct.SwitchInputMethod), triggered.actions)
        val release = gesture.up()
        assertTrue("Long-press release must not also toggle language", release.actions.isEmpty())
    }

    @Test
    fun hardwareKeyMapperHandlesChineseCompositionAndShortcuts() {
        val idleZh = EngineState(language = Language.Chinese)
        val composingZh = EngineState(
            language = Language.Chinese,
            raw = "ni",
            candidates = listOf(Candidate("你", "ni", 100, 2), Candidate("泥", "ni", 80, 2)),
        )

        assertEquals(
            EngineAct.Language,
            mapHardwareKey(HardwareKeyInput(HardwareKeyCodes.KEYCODE_SPACE, ctrlPressed = true), idleZh),
        )
        assertNull(
            mapHardwareKey(HardwareKeyInput(HardwareKeyCodes.KEYCODE_A + 2, ctrlPressed = true), composingZh),
        )
        assertEquals(
            EngineAct.Letter('a', null, ""),
            mapHardwareKey(HardwareKeyInput(HardwareKeyCodes.KEYCODE_A), idleZh),
        )
        assertEquals(
            EngineAct.Letter('a', Choice.Upper, ""),
            mapHardwareKey(HardwareKeyInput(HardwareKeyCodes.KEYCODE_A, shiftPressed = true), composingZh),
        )
        assertNull(mapHardwareKey(HardwareKeyInput(HardwareKeyCodes.KEYCODE_A, shiftPressed = true), idleZh))

        assertNull(mapHardwareKey(HardwareKeyInput(HardwareKeyCodes.KEYCODE_DEL), idleZh))
        assertEquals(EngineAct.Backspace, mapHardwareKey(HardwareKeyInput(HardwareKeyCodes.KEYCODE_DEL), composingZh))
        assertNull(mapHardwareKey(HardwareKeyInput(HardwareKeyCodes.KEYCODE_SPACE), idleZh))
        assertEquals(EngineAct.Space, mapHardwareKey(HardwareKeyInput(HardwareKeyCodes.KEYCODE_SPACE), composingZh))
        assertEquals(EngineAct.Enter, mapHardwareKey(HardwareKeyInput(HardwareKeyCodes.KEYCODE_ENTER), composingZh))
        assertEquals(EngineAct.BackspaceWord, mapHardwareKey(HardwareKeyInput(HardwareKeyCodes.KEYCODE_ESCAPE), composingZh))
        assertEquals(EngineAct.Shift, mapHardwareKey(HardwareKeyInput(HardwareKeyCodes.KEYCODE_APOSTROPHE), composingZh))

        assertEquals(EngineAct.Pick(1), mapHardwareKey(HardwareKeyInput(HardwareKeyCodes.KEYCODE_1 + 1), composingZh))
        assertNull(mapHardwareKey(HardwareKeyInput(HardwareKeyCodes.KEYCODE_1 + 5), composingZh))
        assertNull(mapHardwareKey(HardwareKeyInput(HardwareKeyCodes.KEYCODE_1), idleZh))

        assertNull(mapHardwareKey(HardwareKeyInput(HardwareKeyCodes.KEYCODE_A), idleZh.copy(password = true)))
    }

    @Test
    fun translateTargetsAndAskPresetsAreWellFormed() {
        assertEquals(TRANSLATE_PROMPT, TranslateTarget.Auto.systemPrompt)
        assertEquals(TranslateTarget.entries.size, TranslateTarget.entries.map { it.label }.toSet().size)
        for (target in TranslateTarget.entries) {
            assertTrue(target.label.isNotBlank())
            assertTrue(target.systemPrompt.isNotBlank())
        }
        assertTrue(defaultAskPresets.isNotEmpty())
        for (preset in defaultAskPresets) {
            assertNotNull(preset.label)
            assertTrue(preset.label.isNotBlank())
            assertTrue(preset.prompt.isNotBlank())
        }
    }

    @Test
    fun editAskDraftSupportsMiddleInsertDeleteAndCursorMove() {
        val inserted = editAskDraft(AskDraftState("你好世界", cursor = 2), listOf(Cmd.Commit("，")))
        assertEquals(AskDraftState("你好，世界", cursor = 3), inserted)

        val emoji = "👨‍👩‍👧‍👦"
        val afterEmojiInsert = editAskDraft(AskDraftState("a${emoji}b", cursor = 1 + emoji.length), listOf(Cmd.DeleteOne))
        assertEquals(AskDraftState("ab", cursor = 1), afterEmojiInsert)

        val afterWordDelete = editAskDraft(AskDraftState("hello world tail", cursor = 11), listOf(Cmd.DeleteWord))
        assertEquals(AskDraftState("hello tail", cursor = 5), afterWordDelete)

        val movedLeft = editAskDraft(AskDraftState("你好${emoji}!", cursor = "你好${emoji}!".length), listOf(Cmd.MoveCursor(-2)))
        assertEquals(2, movedLeft.cursor)
        val movedRight = moveDraftCursor("你好${emoji}!", movedLeft.cursor, 1)
        assertEquals(2 + emoji.length, movedRight)

        assertEquals(0, moveDraftCursor("abc", 1, -10))
        assertEquals(3, moveDraftCursor("abc", 1, 10))
        val snapped = snapDraftCursor("a${emoji}b", 2)
        assertTrue(snapped == 1 || snapped == 1 + emoji.length)
    }

    @Test
    fun trailingBracketEmoticonMatchesWeChatAndChineseImTokensOnly() {
        val mm = "com.tencent.mm"
        assertEquals("[微笑]", trailingBracketEmoticon("你好[微笑]", mm))
        assertEquals("[破涕为笑]", trailingBracketEmoticon("[破涕为笑]", mm))
        assertEquals("[旺柴]", trailingBracketEmoticon("a[旺柴]", mm))
        assertEquals("[让我看看]", trailingBracketEmoticon("hi[让我看看]", mm))
        assertEquals("[666]", trailingBracketEmoticon("赞[666]", mm))
        assertEquals("[OK]", trailingBracketEmoticon("[OK]", mm))
        assertEquals("[Emm]", trailingBracketEmoticon("[Emm]", mm))
        assertEquals("[Doge]", trailingBracketEmoticon("[Doge]", mm))
        assertEquals("[Facepalm]", trailingBracketEmoticon("[Facepalm]", mm))
        assertEquals("[摸鱼]", trailingBracketEmoticon("今天[摸鱼]", mm))
        assertEquals("[笑哭R]", trailingBracketEmoticon("haha[笑哭R]", "com.xingin.xhs"))
        assertEquals("[捂脸]", trailingBracketEmoticon("[微笑][捂脸]", mm))

        assertNull(trailingBracketEmoticon("arr[0]", mm))
        assertNull(trailingBracketEmoticon("foo[bar]", mm))
        assertNull(trailingBracketEmoticon("[有空格 表情]", mm))
        assertNull(trailingBracketEmoticon("[]", mm))
        assertNull(trailingBracketEmoticon("[" + "啊".repeat(25) + "]", mm))
        assertNull(trailingBracketEmoticon("你好[微笑]", "com.android.chrome"))
        assertNull(trailingBracketEmoticon("你好[微笑]", null))
        assertNull(trailingBracketEmoticon("你好😀", mm))
    }

    @Test
    fun editorBridgeDeletesWeChatBracketEmoticonsInOneTap() {
        fun deleteOnce(initial: String, hostPackage: String?, allowRichDelete: Boolean = true): String {
            var text = initial
            val conn = Proxy.newProxyInstance(
                InputConnection::class.java.classLoader,
                arrayOf(InputConnection::class.java),
            ) { _, method, args ->
                when (method.name) {
                    "getSelectedText" -> null
                    "getExtractedText" -> null
                    "getTextBeforeCursor" -> {
                        val n = (args!![0] as Int).coerceAtLeast(0)
                        text.takeLast(n)
                    }
                    "deleteSurroundingTextInCodePoints" -> {
                        val count = args!![0] as Int
                        val cpCount = text.codePointCount(0, text.length)
                        val keep = (cpCount - count).coerceAtLeast(0)
                        text = text.substring(0, text.offsetByCodePoints(0, keep))
                        true
                    }
                    "deleteSurroundingText" -> {
                        val count = args!![0] as Int
                        text = text.dropLast(count.coerceAtMost(text.length))
                        true
                    }
                    else -> null
                }
            } as InputConnection
            val bridge = EditorBridge { conn }.apply {
                this.hostPackage = hostPackage
                this.allowRichDelete = allowRichDelete
            }
            bridge.apply(listOf(Cmd.DeleteOne), smartCommit = false)
            return text
        }

        val afterFirst = deleteOnce("[微笑][捂脸]", "com.tencent.mm")
        assertEquals("[微笑]", afterFirst)
        assertEquals("", deleteOnce(afterFirst, "com.tencent.mm"))

        assertEquals("arr[0", deleteOnce("arr[0]", "com.tencent.mm"))
        assertEquals("你好[微笑", deleteOnce("你好[微笑]", "com.example.notes"))
        assertEquals("[微笑", deleteOnce("[微笑]", "com.tencent.mm", allowRichDelete = false))
        assertEquals("你好", deleteOnce("你好👨‍👩‍👧‍👦", "com.tencent.mm"))
    }
}
