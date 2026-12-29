package dev.cheng.keyboard.ime

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import android.os.SystemClock
import android.os.UserManager
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.Toast
import dev.cheng.keyboard.ai.ADAPTIVE_POLISH_SYSTEM_PROMPT
import dev.cheng.keyboard.ai.ASK_PROMPT
import dev.cheng.keyboard.ai.AiResult
import dev.cheng.keyboard.ai.AskPreset
import dev.cheng.keyboard.ai.DeepSeekClient
import dev.cheng.keyboard.ai.MODEL_FLASH
import dev.cheng.keyboard.ai.MODEL_PRO
import dev.cheng.keyboard.ai.PolishTone
import dev.cheng.keyboard.ai.PolishUndo
import dev.cheng.keyboard.ai.TranslateTarget
import dev.cheng.keyboard.ai.buildPolishUserPrompt
import dev.cheng.keyboard.ai.parsePolishStream
import dev.cheng.keyboard.data.MAX_PINNED_CLIPS
import dev.cheng.keyboard.data.PrefKeys
import dev.cheng.keyboard.data.Secrets
import dev.cheng.keyboard.data.UserStore
import dev.cheng.keyboard.data.DictPackStore
import dev.cheng.keyboard.data.HotPackUpdater
import dev.cheng.keyboard.data.LanguageModelStore
import dev.cheng.keyboard.data.decodeRecentClips
import dev.cheng.keyboard.data.decodeRecentTokens
import dev.cheng.keyboard.data.encodeRecentClips
import dev.cheng.keyboard.data.encodeRecentTokens
import dev.cheng.keyboard.data.installLanguageModel
import dev.cheng.keyboard.data.installLexicon
import dev.cheng.keyboard.data.mergeRecentClipLists
import dev.cheng.keyboard.data.mergeRecentClips
import dev.cheng.keyboard.data.oneHandMode
import dev.cheng.keyboard.data.removeClip
import dev.cheng.keyboard.data.settingsStore
import dev.cheng.keyboard.data.themeMode
import dev.cheng.keyboard.data.themeStyle
import dev.cheng.keyboard.data.togglePinnedClip
import dev.cheng.keyboard.engine.BinaryLM
import dev.cheng.keyboard.engine.BinaryLexicon
import dev.cheng.keyboard.engine.CachingLexicon
import dev.cheng.keyboard.engine.ChineseNgram
import dev.cheng.keyboard.engine.Cmd
import dev.cheng.keyboard.engine.CompositeLexicon
import dev.cheng.keyboard.engine.Decode
import dev.cheng.keyboard.engine.GramLM
import dev.cheng.keyboard.engine.EngineAct
import dev.cheng.keyboard.engine.EngineState
import dev.cheng.keyboard.engine.FuzzyConfig
import dev.cheng.keyboard.engine.InputEngine
import dev.cheng.keyboard.engine.KeyCoord
import dev.cheng.keyboard.engine.LatinDecoder
import dev.cheng.keyboard.engine.PinyinDecoder
import dev.cheng.keyboard.engine.PoetryIndex
import dev.cheng.keyboard.engine.UserLearningPolicy
import dev.cheng.keyboard.engine.AskDraftState
import dev.cheng.keyboard.engine.decodeEnglishGlide
import dev.cheng.keyboard.engine.decodePinyinGlide
import dev.cheng.keyboard.engine.editAskDraft
import dev.cheng.keyboard.engine.dropLastGrapheme
import dev.cheng.keyboard.engine.extractTrailingCjk
import dev.cheng.keyboard.engine.letterCoordsOf
import dev.cheng.keyboard.engine.normalizeSmartDigitPunctuation
import dev.cheng.keyboard.engine.snapDraftCursor
import dev.cheng.keyboard.engine.stripWrapped
import dev.cheng.keyboard.ime.gesture.GlideTracker
import dev.cheng.keyboard.ime.gesture.HapticKind
import dev.cheng.keyboard.ime.assist.TypingAssistContext
import dev.cheng.keyboard.ime.assist.TypingAssistKind
import dev.cheng.keyboard.ime.assist.TypingSuggestion
import dev.cheng.keyboard.ime.assist.typingSuggestions
import dev.cheng.keyboard.ime.assist.isLiteralAddressContext
import dev.cheng.keyboard.ime.gesture.BackspaceHint
import dev.cheng.keyboard.ime.gesture.KeyGesture
import dev.cheng.keyboard.ime.gesture.TapPreview
import dev.cheng.keyboard.ime.layout.HitContext
import dev.cheng.keyboard.ime.layout.NoPriors
import dev.cheng.keyboard.ime.layout.PlacedKey
import dev.cheng.keyboard.ime.touch.TouchCalibrator
import dev.cheng.keyboard.ime.touch.matchesTouchSpelling
import dev.cheng.keyboard.model.Choice
import dev.cheng.keyboard.model.GlidePoint
import dev.cheng.keyboard.model.KeyKind
import dev.cheng.keyboard.model.KeyModel
import dev.cheng.keyboard.model.KeyboardPage
import dev.cheng.keyboard.model.Language
import dev.cheng.keyboard.model.OneHandMode
import dev.cheng.keyboard.model.Pending
import dev.cheng.keyboard.model.ShiftState
import dev.cheng.keyboard.model.TouchSample
import dev.cheng.keyboard.settings.SettingsActivity
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

internal fun isUserUnlocked(context: Context): Boolean =
    runCatching { context.getSystemService(UserManager::class.java)?.isUserUnlocked != false }.getOrDefault(true)

internal fun englishAutoSpacePosition(snapshot: TypingEditorSnapshot?, word: String?): Int? {
    if (snapshot == null || word.isNullOrEmpty() || snapshot.selection.start < 0 ||
        snapshot.selection.start != snapshot.selection.end || !snapshot.before.endsWith("$word ", ignoreCase = true)
    ) return null
    return snapshot.selection.end
}

internal fun displayedCandidateIndex(current: EngineState, shown: EngineState, index: Int): Int? {
    if (current.raw != shown.raw || current.partialText != shown.partialText ||
        current.language != shown.language || current.shift != shown.shift ||
        current.associating != shown.associating
    ) return null
    val selected = shown.candidates.getOrNull(index) ?: return null
    return current.candidates.indexOfFirst {
        it.text == selected.text && it.syllables == selected.syllables && it.consumed == selected.consumed
    }.takeIf { it >= 0 }
}

internal fun wholeCompositionCandidate(state: EngineState, decodedRaw: String): String? {
    if (state.language != Language.Chinese || state.password || state.associating || state.raw != decodedRaw) return null
    val letters = state.raw.count { it in 'a'..'z' || it in 'A'..'Z' }
    return state.candidates.firstOrNull()?.takeIf { letters > 0 && it.consumed == letters }?.text
}

internal fun EngineState.afterInputViewFinished(): EngineState = copy(
    raw = "",
    preedit = "",
    candidates = emptyList(),
    associating = false,
    partialText = "",
    partialSyllables = "",
    partialSegments = emptyList(),
    rawCursor = -1,
    autoSpace = false,
    lastEnglishWord = null,
    undoAutocorrect = null,
    verbatimFirst = false,
    lastChineseContext = "",
    touchHints = emptyList(),
    touchSamples = emptyList(),
    literalContext = false,
)

class KeyboardController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val connection: () -> InputConnection?,
    private val haptic: (HapticKind) -> Unit,
    private val hide: () -> Unit,
    private val switchIme: () -> Unit = {},
) {
    private val latin = LatinDecoder()
    @Volatile
    private var pinyin = PinyinDecoder(emptySet()).also { it.latin = latin }
    private val engine = InputEngine(latin)
    private val bridge = EditorBridge(connection)
    private var secrets: Secrets? = null
    private val client = DeepSeekClient()
    private var users: UserStore? = null
    private val dbExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "keyboard-dict").apply { isDaemon = true }
    }
    private val db = dbExecutor.asCoroutineDispatcher()
    private val loaderExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "keyboard-dict-loader").apply { isDaemon = true }
    }
    private val loaderDispatcher = loaderExecutor.asCoroutineDispatcher()
    @Volatile
    private var dictionariesReady = false
    @Volatile
    private var unlockedInitialized = false
    private val lexiconLock = Any()
    private var openLexicon: BinaryLexicon? = null
    private var openLm: BinaryLM? = null
    private var openGramLm: GramLM? = null
    @Volatile
    private var lastHotPackTriggerMs: Long = 0L
    private val gesture = KeyGesture(slopPx = 16f, caseSlopPx = 24f, swipePx = 36f)
    private val glideTracker = GlideTracker()
    @Volatile
    private var latestLetterCoords: Map<Char, KeyCoord> = emptyMap()
    private var latestRefKeyWidthPx: Float = 90f
    private val calibrator = TouchCalibrator()
    private val snapshot = androidx.compose.runtime.mutableStateOf(UiState())
    private val touchSnapshot = androidx.compose.runtime.mutableStateOf(TouchUiState())
    private var engineState = EngineState()
    private var preferredLanguage = Language.Chinese
    private var activeInfo: EditorInfo? = null
    private var activeSession: EditorSessionKey? = null
    private var inputActive = false
    private var typingSnapshot: TypingEditorSnapshot? = null
    private var autoSpacePosition: Int? = null
    private var lastComposingSpan: EditorTextSpan? = null
    private var enter = dev.cheng.keyboard.model.EnterKind.Newline
    private var fuzzy = false
    private var fuzzyConfig = FuzzyConfig.All
    private var askModel = MODEL_FLASH
    private var userEpoch = 0L
    private var lexiconEpoch = -1L
    private var calibLoaded = false
    private var calibEpoch = 0L
    @Volatile
    private var token = 0
    private data class PinyinRequest(val token: Int, val result: Deferred<Decode>)
    private var pinyinRequest: PinyinRequest? = null
    private var alarmJob: Job? = null
    private var typingRefreshJob: Job? = null
    private var tapClearJob: Job? = null
    private var clipExpireJob: Job? = null
    private var noteClearJob: Job? = null
    private data class ClearUndo(val text: String, val selection: EditorTextSpan)

    private var source: FieldSource? = null
    private var lastPolishUndo: PolishUndo? = null
    private var lastClearUndo: ClearUndo? = null
    private var candidateRaw = ""
    private var aiToken = 0
    private var clipboard: ClipboardManager? = null
    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener { onClipboardChanged() }

    val state: UiState get() = snapshot.value
    val touchState: TouchUiState get() = touchSnapshot.value

    fun updateLetterCoords(keys: List<PlacedKey>) {
        latestLetterCoords = letterCoordsOf(keys)
        keys.firstOrNull { it.model.kind == KeyKind.Letter }?.let {
            latestRefKeyWidthPx = it.w.coerceAtLeast(24f)
        }
    }

    fun setOneHandMode(mode: OneHandMode) {
        if (state.oneHandMode == mode) return
        if (state.haptic) haptic(HapticKind.Step)
        update { it.copy(oneHandMode = mode) }
        if (!unlockedInitialized) return
        scope.launch {
            context.settingsStore.edit { prefs -> prefs[PrefKeys.oneHandMode] = mode.name }
        }
    }

    init {
        if (isUserUnlocked(context)) {
            initializeUnlockedStorage()
        }
    }

    fun onUserUnlocked() {
        initializeUnlockedStorage()
    }

    private fun initializeUnlockedStorage() {
        if (unlockedInitialized || !isUserUnlocked(context)) return
        unlockedInitialized = true
        secrets = runCatching { Secrets(context) }.getOrNull()
        users = runCatching { UserStore(context) }.getOrNull()
        clipboard = runCatching { context.getSystemService(ClipboardManager::class.java) }.getOrNull()
        runCatching { clipboard?.addPrimaryClipChangedListener(clipListener) }
        scope.launch {
            context.settingsStore.data.collectLatest { prefs ->
                fuzzy = prefs[PrefKeys.fuzzy] == true
                fuzzyConfig = FuzzyConfig.decode(prefs[PrefKeys.fuzzyPairs])
                askModel = prefs[PrefKeys.askModel] ?: MODEL_FLASH
                val epoch = prefs[PrefKeys.userEpoch] ?: 0L
                if (epoch != userEpoch) {
                    userEpoch = epoch
                    reloadUserState()
                }
                val nextLexiconEpoch = prefs[PrefKeys.lexiconEpoch] ?: 0L
                if (lexiconEpoch < 0L) {
                    lexiconEpoch = nextLexiconEpoch
                } else if (nextLexiconEpoch != lexiconEpoch) {
                    lexiconEpoch = nextLexiconEpoch
                    reloadDictionaries()
                }
                val nextCalibEpoch = prefs[PrefKeys.calibEpoch] ?: 0L
                if (!calibLoaded || nextCalibEpoch != calibEpoch) {
                    calibLoaded = true
                    calibEpoch = nextCalibEpoch
                    calibrator.load(
                        prefs[PrefKeys.calibLeft] ?: 0f,
                        prefs[PrefKeys.calibRight] ?: 0f,
                        prefs[PrefKeys.calibDy] ?: 0f,
                    )
                }
                val storedClips = decodeRecentClips(prefs[PrefKeys.recentClips])
                val storedPinned = decodeRecentClips(prefs[PrefKeys.pinnedClips], MAX_PINNED_CLIPS)
                val storedSymbols = decodeRecentTokens(prefs[PrefKeys.recentSymbols], 40)
                val storedEmojis = decodeRecentTokens(prefs[PrefKeys.recentEmojis], 40)
                val nextLongPressMs = (prefs[PrefKeys.longPressMs] ?: 350).coerceIn(220, 500)
                val nextDoubleSpace = prefs[PrefKeys.doubleSpacePeriod] != false
                gesture.longMs = nextLongPressMs.toLong()
                engineState = engineState.copy(doubleSpacePeriod = nextDoubleSpace)
                update {
                    val mergedSymbols = (it.recentSymbols + storedSymbols).distinct().take(40)
                    val mergedEmojis = (it.recentEmojis + storedEmojis).distinct().take(40)
                    it.copy(
                        theme = prefs.themeMode(),
                        themeStyle = prefs.themeStyle(),
                        heightScale = (prefs[PrefKeys.height] ?: 1f).coerceIn(0.8f, 1.25f),
                        showHints = prefs[PrefKeys.showHints] != false,
                        showNumberRow = prefs[PrefKeys.showNumberRow] == true,
                        showTapBubble = prefs[PrefKeys.showTapBubble] != false,
                        bottomLiftDp = (prefs[PrefKeys.bottomLiftDp] ?: 0f).coerceIn(0f, 28f),
                        oneHandMode = prefs.oneHandMode(),
                        haptic = prefs[PrefKeys.haptic] != false,
                        hapticStrength = (prefs[PrefKeys.hapticStrength] ?: 1f).coerceIn(0.2f, 1.5f),
                        longPressMs = nextLongPressMs,
                        doubleSpacePeriod = nextDoubleSpace,
                        glideTyping = prefs[PrefKeys.glideTyping] != false,
                        fuzzy = fuzzy,
                        recentClips = mergeRecentClipLists(it.recentClips, storedClips),
                        pinnedClips = storedPinned,
                        recentSymbols = mergedSymbols,
                        recentEmojis = mergedEmojis,
                    )
                }
                if (engineState.raw.isNotEmpty() && engineState.language == Language.Chinese && dictionariesReady) {
                    requestPinyin(engineState.raw)
                }
            }
        }
        scope.launch(loaderDispatcher) {
            loadDictionaries()
            withContext(Dispatchers.Main) {
                if (engineState.raw.isNotEmpty() && engineState.language == Language.Chinese) {
                    requestPinyin(engineState.raw)
                }
            }
        }
    }

    fun configure(density: Float) {
        gesture.slopPx = 16f * density
        gesture.caseSlopPx = 34f * density
        gesture.swipePx = 36f * density
        gesture.verticalFlickPx = 46f * density
    }

    fun hitContext(widthPx: Float, refKeyWidthPx: Float, refKeyHeightPx: Float): HitContext {
        val isPrivate = engineState.password || engineState.noLearn
        val adaptive = !isPrivate && !engineState.uriOrEmail && !engineState.literalContext
        val priors = when {
            isPrivate || engineState.uriOrEmail || engineState.literalContext -> NoPriors
            engineState.language == Language.English ->
                latin.nextLetterPriors(engineState.raw, engineState.lastEnglishWord).toList()
            else ->
                pinyin.nextLetterPriors(engineState.raw, engineState.lastChineseContext).toList()
        }
        return HitContext(
            priors = priors,
            composing = adaptive && (engineState.raw.isNotEmpty() || engineState.candidates.isNotEmpty()),
            hasCandidates = adaptive && engineState.candidates.isNotEmpty(),
            password = isPrivate,
            noLearn = engineState.noLearn,
            bias = calibrator.bias(!adaptive),
            boardWidthPx = widthPx,
            refKeyWidthPx = refKeyWidthPx,
            refKeyHeightPx = refKeyHeightPx,
        )
    }

    fun close() {
        alarmJob?.cancel()
        typingRefreshJob?.cancel()
        tapClearJob?.cancel()
        clipExpireJob?.cancel()
        noteClearJob?.cancel()
        calibrator.discardPending()
        runCatching { clipboard?.removePrimaryClipChangedListener(clipListener) }
        client.cancel()
        loaderExecutor.shutdown()
        dbExecutor.shutdown()
        runCatching { loaderExecutor.awaitTermination(300L, TimeUnit.MILLISECONDS) }
        runCatching { dbExecutor.awaitTermination(300L, TimeUnit.MILLISECONDS) }
        val (toCloseLex, toCloseLm, toCloseGram) = synchronized(lexiconLock) {
            val lex = openLexicon
            val model = openLm
            val gram = openGramLm
            openLexicon = null
            openLm = null
            openGramLm = null
            Triple(lex, model, gram)
        }
        runCatching { toCloseLex?.close() }
        runCatching { toCloseLm?.close() }
        runCatching { toCloseGram?.close() }
        runCatching { users?.close() }
        users = null
        bridge.hostPackage = null
        bridge.allowRichDelete = true
    }

    fun startInput(info: EditorInfo, restarting: Boolean) {
        inputActive = true
        alarmJob?.cancel()
        typingRefreshJob?.cancel()
        typingSnapshot = null
        val session = editorSessionKeyOf(info)
        val resetSession = shouldResetEditorSession(restarting, activeSession, session)
        activeSession = session
        activeInfo = info
        val traits = fieldTraitsOf(info)
        bridge.hostPackage = info.packageName
        bridge.allowRichDelete = !traits.password && !traits.uriOrEmail
        enter = enterKindOf(info)
        if (resetSession) {
            autoSpacePosition = null
            val targetLanguage = if (traits.uriOrEmail) Language.English else preferredLanguage
            val targetPage = if (traits.numeric) KeyboardPage.Number else KeyboardPage.Letters
            val before = if (traits.password) "" else connection()?.getTextBeforeCursor(64, 0)?.toString().orEmpty()
            engineState = engineState.copy(
                language = targetLanguage,
                page = targetPage,
                raw = "",
                preedit = "",
                candidates = emptyList(),
                associating = false,
                password = traits.password,
                noLearn = traits.noLearn,
                uriOrEmail = traits.uriOrEmail,
                literalContext = false,
                shift = ShiftState.Off,
                partialText = "",
                partialSyllables = "",
                partialSegments = emptyList(),
                rawCursor = -1,
                autoSpace = false,
                lastEnglishWord = null,
                undoAutocorrect = null,
                verbatimFirst = false,
                lastChineseContext = if (traits.password) "" else extractTrailingCjk(before),
                touchHints = emptyList(),
                touchSamples = emptyList(),
            )
            bridge.reset()
            lastComposingSpan = null
            candidateRaw = ""
            token++
            calibrator.discardPending()
        } else {
            engineState = engineState.copy(
                password = traits.password,
                noLearn = traits.noLearn,
                uriOrEmail = traits.uriOrEmail,
                literalContext = false,
            )
            refreshEditorContext(checkComposition = true)
        }
        gesture.cancel()
        glideTracker.abort()
        tapClearJob?.cancel()
        lastPolishUndo = null
        lastClearUndo = null
        if (resetSession) {
            aiToken++
            client.cancel()
            source = null
        }
        val isPrivateInput = traits.password || traits.noLearn
        val syncedClips = if (isPrivateInput) {
            state.recentClips
        } else {
            mergeRecentClips(readClip(skipSensitive = true), state.recentClips).also { merged ->
                if (merged != state.recentClips) saveRecentClips(merged)
            }
        }
        touchSnapshot.value = TouchUiState()
        update {
            it.copy(
                expanded = false,
                enter = enter,
                canUndoPolish = false,
                canUndoClear = false,
                menu = false,
                clip = null,
                freshClip = null,
                recentClips = syncedClips,
                overlay = if (resetSession) Overlay.None else it.overlay,
                askDraft = if (resetSession) "" else it.askDraft,
                askCursor = if (resetSession) 0 else it.askCursor,
                askAnswer = if (resetSession) "" else it.askAnswer,
                askReason = if (resetSession) "" else it.askReason,
                askAttached = if (resetSession) null else it.askAttached,
                resultText = if (resetSession) "" else it.resultText,
                resultSource = if (resetSession) "" else it.resultSource,
                translateTarget = if (resetSession) TranslateTarget.Auto else it.translateTarget,
                polishTone = if (resetSession) PolishTone.Auto else it.polishTone,
                polishCandidates = if (resetSession) emptyList() else it.polishCandidates,
                polishSelected = if (resetSession) 0 else it.polishSelected,
                busy = if (resetSession) false else it.busy,
                keyDraft = if (resetSession) "" else it.keyDraft,
                note = if (resetSession) null else it.note,
            )
        }
        publish()
    }

    fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
    ) {
        if (state.overlay == Overlay.Ask || state.overlay == Overlay.NeedKey) return
        val currentComposition = if (candidatesStart >= 0 && candidatesEnd > candidatesStart) {
            EditorTextSpan(candidatesStart, candidatesEnd).also {
                if (candidatesEnd - candidatesStart == engineState.raw.length) lastComposingSpan = it
            }
        } else {
            null
        }
        val tapSelection = EditorTextSpan(newSelStart, newSelEnd)
        val detachTarget = compositionDetachTarget(
            compositionLength = engineState.raw.length,
            remembered = lastComposingSpan,
            candidates = currentComposition,
            oldSelection = EditorTextSpan(oldSelStart, oldSelEnd),
            newSelection = tapSelection,
        )
        if (detachTarget != null) {
            detachComposition(detachTarget, tapSelection)
            return
        }
        if (currentComposition != null && engineState.raw.isNotEmpty() && engineState.language == Language.Chinese) return
        refreshEditorContext()
        if (currentComposition != null) {
            refreshTypingSuggestions()
            return
        }
        if (engineState.raw.isEmpty()) lastComposingSpan = null
        val selectionMoved = newSelStart != oldSelStart || newSelEnd != oldSelEnd
        if (engineState.raw.isEmpty() && selectionMoved && !engineState.password) {
            val clearedAutoSpace = (tapSelection.start != autoSpacePosition || tapSelection.end != autoSpacePosition) &&
                clearStaleAutoSpace()
            val before = connection()?.getTextBeforeCursor(64, 0)?.toString().orEmpty()
            if (lastClearUndo != null && (before.isNotEmpty() || newSelStart > 0 || newSelEnd > 0)) {
                lastClearUndo = null
                update { it.copy(canUndoClear = false) }
            }
            val nextZhCtx = extractTrailingCjk(before)
            val contextChanged = nextZhCtx != engineState.lastChineseContext ||
                engineState.undoAutocorrect != null
            if (contextChanged) {
                engineState = engineState.copy(
                    lastChineseContext = nextZhCtx,
                    autoSpace = false,
                    undoAutocorrect = null,
                    associating = false,
                    candidates = if (engineState.associating) emptyList() else engineState.candidates,
                )
            }
            if (clearedAutoSpace || contextChanged) publish()
        }
        refreshTypingSuggestions()
    }

    private fun detachComposition(composition: EditorTextSpan, selection: EditorTextSpan) {
        val composedText = engineState.raw
        if (composedText.isEmpty()) return
        val candidate = wholeCompositionCandidate(engineState, candidateRaw)
        token++
        lastComposingSpan = null
        candidateRaw = ""
        engineState = engineState.copy(
            raw = "",
            preedit = "",
            candidates = emptyList(),
            associating = false,
            partialText = "",
            partialSyllables = "",
            partialSegments = emptyList(),
            rawCursor = -1,
            autoSpace = false,
            undoAutocorrect = null,
            verbatimFirst = false,
            touchHints = emptyList(),
            touchSamples = emptyList(),
        )
        bridge.detachComposition(composition, selection, composedText, candidate)
        bridge.reset()
        val before = if (engineState.password) "" else connection()?.getTextBeforeCursor(64, 0)?.toString().orEmpty()
        engineState = engineState.copy(
            lastChineseContext = if (engineState.password) "" else extractTrailingCjk(before),
        )
        calibrator.markDirty()
        publish()
    }

    fun onHidden() {
        inputActive = false
        typingRefreshJob?.cancel()
        typingSnapshot = null
        autoSpacePosition = null
        engineState = engineState.afterInputViewFinished()
        bridge.reset()
        token++
        lastComposingSpan = null
        candidateRaw = ""
        aiToken++
        client.cancel()
        gesture.cancel()
        glideTracker.abort()
        alarmJob?.cancel()
        tapClearJob?.cancel()
        calibrator.discardPending()
        source = null
        lastPolishUndo = null
        lastClearUndo = null
        touchSnapshot.value = TouchUiState()
        update {
            it.copy(
                engine = engineState,
                menu = false,
                expanded = false,
                overlay = Overlay.None,
                askDraft = "",
                askCursor = 0,
                askAnswer = "",
                askReason = "",
                askAttached = null,
                resultText = "",
                resultSource = "",
                polishTone = PolishTone.Auto,
                polishCandidates = emptyList(),
                polishSelected = 0,
                canUndoPolish = false,
                canUndoClear = false,
                busy = false,
                note = null,
                typingSuggestions = emptyList(),
            )
        }
    }

    fun onDown(key: KeyModel, x: Float, y: Float, time: Long, sample: TouchSample? = null) {
        tapClearJob?.cancel()
        updateTouch { it.copy(tapPreview = null, glidePoints = emptyList()) }
        val glideAllowed = state.glideTyping &&
            engineState.page == KeyboardPage.Letters &&
            !engineState.password &&
            !engineState.noLearn &&
            !engineState.uriOrEmail &&
            !engineState.literalContext &&
            state.overlay == Overlay.None
        glideTracker.begin(key, x, y, time, enabled = glideAllowed, refKeyWidthPx = latestRefKeyWidthPx)
        val frame = gesture.down(key, x, y, time, sample?.neighborText.orEmpty(), sample)
        applyFrame(frame)
        schedule(time)
    }

    fun onRollover(key: KeyModel, x: Float, y: Float, time: Long, sample: TouchSample? = null): Boolean {
        glideTracker.abort()
        val frames = gesture.rollover(key, x, y, time, sample?.neighborText.orEmpty(), sample)
        if (frames.isEmpty()) return false
        alarmJob?.cancel()
        tapClearJob?.cancel()
        updateTouch { it.copy(tapPreview = null, glidePoints = emptyList()) }
        applyFrame(frames[0])
        applyFrame(frames[1])
        schedule(time)
        return true
    }

    fun onMove(
        x: Float,
        y: Float,
        time: Long,
        hit: KeyModel?,
        sample: TouchSample? = null,
        released: Boolean = false,
    ) {
        if (!released) {
            val glideBlocked = gesture.isLongPressArmed || touchSnapshot.value.spaceSliding
            val glide = glideTracker.move(hit, x, y, time, gestureBlocked = glideBlocked)
            if (glide.justActivated) {
                alarmJob?.cancel()
                tapClearJob?.cancel()
                gesture.cancel()
                updateTouch {
                    it.copy(
                        pressedId = null,
                        popup = null,
                        tapPreview = null,
                        backspaceHint = BackspaceHint.None,
                        spaceSliding = false,
                        glidePoints = glide.trailPoints,
                    )
                }
                return
            }
            if (glide.active) {
                updateTouch { it.copy(glidePoints = glide.trailPoints) }
                return
            }
        } else if (glideTracker.isActive) {
            return
        }
        applyFrame(gesture.move(x, y, time, hit, sample?.neighborText.orEmpty(), sample, released))
        if (released) {
            alarmJob?.cancel()
        } else {
            schedule(time)
        }
    }

    fun onUp(time: Long) {
        alarmJob?.cancel()
        val glidePath = glideTracker.finish()
        if (glidePath != null) {
            updateTouch {
                it.copy(
                    pressedId = null,
                    popup = null,
                    tapPreview = null,
                    backspaceHint = BackspaceHint.None,
                    spaceSliding = false,
                    glidePoints = emptyList(),
                )
            }
            decodeAndDispatchGlide(glidePath)
            return
        }
        val activePreview = touchSnapshot.value.tapPreview
        applyFrame(gesture.up())
        scheduleTapClear(activePreview)
    }

    fun onCancel() {
        alarmJob?.cancel()
        glideTracker.abort()
        calibrator.markDirty()
        val activePreview = touchSnapshot.value.tapPreview
        updateTouch { it.copy(glidePoints = emptyList()) }
        applyFrame(gesture.cancel())
        scheduleTapClear(activePreview)
    }

    private fun decodeAndDispatchGlide(points: List<GlidePoint>) {
        if (!state.glideTyping || engineState.password || engineState.noLearn || engineState.uriOrEmail || engineState.literalContext) return
        val coords = latestLetterCoords
        if (coords.size < 20) return
        val lang = engineState.language
        val currentToken = ++token
        calibrator.markDirty()
        if (lang == Language.English) {
            val needsLeadingSpace = engineState.raw.isEmpty() && run {
                val before = runCatching { connection()?.getTextBeforeCursor(1, 0)?.toString().orEmpty() }.getOrDefault("")
                val last = before.lastOrNull()
                last != null && !last.isWhitespace() && last !in "([{\"'"
            }
            scope.launch(db) {
                val vocab = latin.glideVocabulary(10_000)
                val candidates = decodeEnglishGlide(points, coords, vocab, maxResults = 6)
                if (candidates.isEmpty()) return@launch
                withContext(Dispatchers.Main) {
                    if (currentToken != token || !inputActive || engineState.language != Language.English) return@withContext
                    if (state.haptic) haptic(HapticKind.Step)
                    if (needsLeadingSpace && engineState.raw.isEmpty()) {
                        runCatching { connection()?.commitText(" ", 1) }
                    }
                    dispatch(EngineAct.GlideEnglish(candidates.first().text, candidates))
                }
            }
        } else {
            val syllables = pinyin.allSyllables()
            val vocab = pinyin.glideVocab
            if (syllables.isEmpty() && vocab.isEmpty()) return
            scope.launch(db) {
                val best = decodePinyinGlide(
                    points = points,
                    coords = coords,
                    syllables = syllables,
                    lexiconBoost = { letters -> pinyin.hasExactLexiconWord(letters) },
                    maxResults = 3,
                    vocab = vocab,
                )
                val chosen = best.firstOrNull() ?: return@launch
                withContext(Dispatchers.Main) {
                    if (currentToken != token || !inputActive || engineState.language != Language.Chinese) return@withContext
                    if (state.haptic) haptic(HapticKind.Step)
                    dispatch(EngineAct.GlidePinyin(chosen))
                }
            }
        }
    }

    fun pick(shown: EngineState, index: Int) {
        if (state.haptic) haptic(HapticKind.Step)
        dispatch(EngineAct.Pick(index), shown)
    }

    fun undoPartialSegment() {
        if (engineState.partialSegments.isEmpty()) return
        if (state.haptic) haptic(HapticKind.Delete)
        dispatch(EngineAct.UndoPartialSegment)
    }

    fun setPreeditCursor(preeditOffset: Int, preedit: String) {
        if (engineState.language != Language.Chinese || engineState.raw.isEmpty()) return
        val rawIndex = dev.cheng.keyboard.ime.ui.mapPreeditOffsetToRaw(preedit, preeditOffset, engineState.raw)
        if (state.haptic) haptic(HapticKind.Step)
        dispatch(EngineAct.SetRawCursor(rawIndex))
    }

    fun pickTypingSuggestion(suggestion: TypingSuggestion) {
        val expected = typingSnapshot ?: return
        if (suggestion !in state.typingSuggestions || !canShowTypingSuggestions()) return
        val fresh = bridge.readTypingSnapshot()
        if (fresh != expected || typingReplacementRange(expected, suggestion) == null) {
            refreshTypingSuggestions()
            return
        }
        val input = connection() ?: return
        val result = bridge.replaceTypingSuggestionWithResult(expected, suggestion)
        if (result == TypingSuggestionEditResult.Unchanged) {
            flashNote("当前输入框暂不支持补全")
            refreshTypingSuggestions()
            return
        }
        val accepted = result == TypingSuggestionEditResult.Applied
        if (accepted && state.haptic) haptic(HapticKind.Step)
        token++
        candidateRaw = ""
        lastComposingSpan = null
        lastPolishUndo = null
        lastClearUndo = null
        calibrator.discardPending()
        bridge.reset()
        val before = runCatching { input.getTextBeforeCursor(64, 0)?.toString().orEmpty() }.getOrDefault("")
        engineState = engineState.copy(
            raw = "",
            preedit = "",
            candidates = emptyList(),
            associating = false,
            partialText = "",
            partialSyllables = "",
            partialSegments = emptyList(),
            rawCursor = -1,
            autoSpace = false,
            undoAutocorrect = null,
            verbatimFirst = false,
            lastEnglishWord = null,
            lastChineseContext = extractTrailingCjk(before),
            touchHints = emptyList(),
            touchSamples = emptyList(),
        )
        update {
            it.copy(
                expanded = false,
                menu = false,
                canUndoPolish = false,
                canUndoClear = false,
                typingSuggestions = emptyList(),
            )
        }
        if (!accepted) flashNote("当前输入框暂不支持补全")
        publish()
    }

    fun forgetCandidate(shown: EngineState, index: Int) {
        val currentIndex = displayedCandidateIndex(engineState, shown, index) ?: return
        val item = engineState.candidates[currentIndex]
        val text = item.text
        var removed = false
        if (engineState.language == Language.English || text.all { it in 'a'..'z' || it in 'A'..'Z' || it == '\'' }) {
            val word = text.lowercase()
            removed = latin.forget(word)
            scope.launch(db) { users?.deleteEn(word) }
            if (engineState.language == Language.English && engineState.raw.isNotEmpty()) {
                engineState = engineState.copy(
                    candidates = latin.suggest(
                        engineState.raw.lowercase(),
                        verbatimFirst = engineState.verbatimFirst,
                        prevWord = if (engineState.uriOrEmail) null else engineState.lastEnglishWord,
                        touchHints = if (engineState.uriOrEmail) emptyList() else engineState.touchHints,
                        touchSamples = if (engineState.uriOrEmail) emptyList() else engineState.touchSamples,
                    ),
                )
                publish()
            }
            if (removed) flashNote("已移除「$text」")
        } else {
            removed = pinyin.forget(text)
            if (removed) {
                scope.launch(db) { users?.deleteZh(text) }
                flashNote("已移除「$text」")
            } else if (text.codePointCount(0, text.length) >= 2 && pinyin.blockWord(text)) {
                removed = true
                scope.launch(db) { users?.saveBlockedZh(text) }
                flashNote("已屏蔽「$text」")
            }
            if (engineState.raw.isNotEmpty()) {
                candidateRaw = ""
                requestPinyin(engineState.raw)
            } else if (engineState.associating) {
                engineState = engineState.copy(candidates = engineState.candidates.filter { it.text != text })
                publish()
            }
        }
        if (removed && state.haptic) haptic(HapticKind.Delete)
    }

    fun toggleExpanded() {
        if (state.haptic) haptic(HapticKind.Step)
        update { it.copy(expanded = !it.expanded) }
    }

    fun toggleMenu() {
        if (state.haptic) haptic(HapticKind.Step)
        if (state.menu) {
            update { it.copy(menu = false, clip = null) }
        } else {
            val isPrivate = engineState.password || engineState.noLearn
            val current = if (isPrivate) null else readClip(skipSensitive = true)
            val merged = mergeRecentClips(current, state.recentClips)
            if (!isPrivate && merged != state.recentClips) saveRecentClips(merged)
            cancelActiveOverlayState()
            exitEmojiIfOpen()
            update {
                it.copy(
                    menu = true,
                    clip = current,
                    freshClip = if (isPrivate) null else it.freshClip,
                    recentClips = merged,
                    overlay = Overlay.None,
                    busy = false,
                    askAnswer = "",
                    askReason = "",
                    askAttached = null,
                    hasAskSource = false,
                    resultText = "",
                    resultSource = "",
                    note = null,
                    engine = engineState,
                )
            }
        }
        refreshTypingSuggestions()
    }

    private fun cancelActiveOverlayState() {
        if (state.overlay != Overlay.None) {
            aiToken++
            client.cancel()
            source = null
        }
    }

    private fun exitEmojiIfOpen() {
        if (engineState.page == KeyboardPage.Emoji) {
            engineState = engine.reduce(engineState, EngineAct.CloseSymbols, enter).state
        }
    }

    fun pasteText(text: String) {
        if (text.isEmpty() || engineState.password || engineState.noLearn) return
        if (state.haptic) haptic(HapticKind.Step)
        dispatch(EngineAct.Paste(text))
    }

    fun togglePinClip(text: String) {
        if (text.isBlank() || engineState.password || engineState.noLearn) return
        val before = state.pinnedClips
        val next = togglePinnedClip(text, before, MAX_PINNED_CLIPS)
        if (next == before) return
        val wasPinned = removeClip(text, before).size < before.size
        savePinnedClips(next)
        update { it.copy(pinnedClips = next) }
        if (state.haptic) haptic(HapticKind.Step)
        flashNote(if (wasPinned) "已取消置顶" else "已置顶")
    }

    fun deleteClip(text: String) {
        if (text.isBlank() || engineState.password || engineState.noLearn) return
        val nextRecent = removeClip(text, state.recentClips)
        val nextPinned = removeClip(text, state.pinnedClips)
        val clearCurrent = state.clip == text
        val clearFresh = state.freshClip == text
        if (nextRecent == state.recentClips && nextPinned == state.pinnedClips && !clearCurrent && !clearFresh) return
        if (nextRecent != state.recentClips) saveRecentClips(nextRecent)
        if (nextPinned != state.pinnedClips) savePinnedClips(nextPinned)
        if (clearFresh) clipExpireJob?.cancel()
        update {
            it.copy(
                recentClips = nextRecent,
                pinnedClips = nextPinned,
                clip = if (clearCurrent) null else it.clip,
                freshClip = if (clearFresh) null else it.freshClip,
            )
        }
        if (state.haptic) haptic(HapticKind.Delete)
        flashNote("已删除")
    }

    fun clearRecentClips() {
        if (engineState.password || engineState.noLearn) return
        if (state.recentClips.isEmpty() && state.clip == null && state.freshClip == null) return
        clipExpireJob?.cancel()
        saveRecentClips(emptyList())
        update { it.copy(recentClips = emptyList(), clip = null, freshClip = null) }
        if (state.haptic) haptic(HapticKind.Delete)
        flashNote("已清空历史")
    }

    fun dismissFreshClip() {
        clipExpireJob?.cancel()
        update { it.copy(freshClip = null) }
    }

    fun pasteIntoDraft() {
        val text = readClip()?.trim().orEmpty()
        if (text.isEmpty()) {
            update { it.copy(note = "剪贴板是空的") }
            return
        }
        when (state.overlay) {
            Overlay.NeedKey -> update { it.copy(keyDraft = text, note = null) }
            Overlay.Ask -> update {
                val pos = snapDraftCursor(it.askDraft, it.askCursor)
                it.copy(
                    askDraft = it.askDraft.substring(0, pos) + text + it.askDraft.substring(pos),
                    askCursor = pos + text.length,
                    note = null,
                )
            }
            else -> Unit
        }
    }

    fun setAskCursor(offset: Int) {
        if (state.overlay != Overlay.Ask || engineState.raw.isNotEmpty()) return
        update { it.copy(askCursor = snapDraftCursor(it.askDraft, offset)) }
    }

    fun openSettings() {
        update { it.copy(menu = false) }
        context.startActivity(
            Intent(context, SettingsActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
            ),
        )
    }

    fun dismiss() = hide()

    fun setLanguage(language: Language) {
        preferredLanguage = language
        if (engineState.language != language) dispatch(EngineAct.Language)
    }

    fun closeSymbols() {
        if (state.haptic) haptic(HapticKind.Down)
        dispatch(EngineAct.CloseSymbols)
    }

    fun openNumberPage() {
        if (state.haptic) haptic(HapticKind.Down)
        dispatch(EngineAct.Page(KeyboardPage.Number))
    }

    fun openSymbolPage() {
        if (state.haptic) haptic(HapticKind.Down)
        dispatch(EngineAct.Page(KeyboardPage.Symbols))
    }

    fun toggleEmojiPage() {
        if (state.haptic) haptic(HapticKind.Down)
        val hasOverlay = state.menu || state.overlay != Overlay.None
        if (engineState.page == KeyboardPage.Emoji && !hasOverlay) {
            dispatch(EngineAct.CloseSymbols)
        } else {
            cancelActiveOverlayState()
            update {
                it.copy(
                    menu = false,
                    expanded = false,
                    overlay = Overlay.None,
                    busy = false,
                    askAnswer = "",
                    askReason = "",
                    askAttached = null,
                    hasAskSource = false,
                    resultText = "",
                    resultSource = "",
                    note = null,
                )
            }
            dispatch(EngineAct.Page(KeyboardPage.Emoji))
        }
    }

    fun selectEmojiCategory(index: Int) {
        if (state.haptic) haptic(HapticKind.Step)
        val safe = index.coerceIn(0, dev.cheng.keyboard.ime.emoji.emojiCategories.lastIndex)
        update { it.copy(emojiIndex = safe, emojiRecent = false) }
    }

    fun selectRecentEmojis() {
        if (state.haptic) haptic(HapticKind.Step)
        update { it.copy(emojiRecent = true) }
    }

    fun insertEmoji(text: String) {
        if (state.haptic) haptic(HapticKind.Down)
        val recent = (listOf(text) + state.recentEmojis.filter { it != text }).take(40)
        update { it.copy(recentEmojis = recent) }
        saveRecentEmojis(recent)
        dispatch(EngineAct.Direct(text))
    }

    fun onHardwareKeyDown(event: KeyEvent): Boolean {
        val action = mapHardwareKey(
            HardwareKeyInput(
                keyCode = event.keyCode,
                unicodeChar = event.unicodeChar,
                shiftPressed = event.isShiftPressed,
                ctrlPressed = event.isCtrlPressed,
                altPressed = event.isAltPressed,
                metaPressed = event.isMetaPressed,
            ),
            engineState,
        ) ?: return false
        dispatch(action)
        return true
    }

    fun selectSymbolCategory(index: Int) {
        if (state.haptic) haptic(HapticKind.Step)
        val safe = index.coerceIn(0, dev.cheng.keyboard.ime.symbol.symbolCategories.lastIndex)
        update { it.copy(symbolIndex = safe, symbolRecent = false) }
    }

    fun selectRecentSymbols() {
        if (state.haptic) haptic(HapticKind.Step)
        update { it.copy(symbolRecent = true) }
    }

    fun toggleSymbolLock() {
        if (state.haptic) haptic(HapticKind.Down)
        update { it.copy(symbolLocked = !it.symbolLocked) }
    }

    fun spaceFromSymbols() {
        if (state.haptic) haptic(HapticKind.Down)
        dispatch(EngineAct.Space)
    }

    fun insertSymbol(text: String) {
        if (state.haptic) haptic(HapticKind.Down)
        val locked = state.symbolLocked
        val recent = (listOf(text) + state.recentSymbols.filter { it != text }).take(40)
        update { it.copy(recentSymbols = recent) }
        saveRecentSymbols(recent)
        dispatch(EngineAct.Direct(text))
        if (!locked) dispatch(EngineAct.CloseSymbols)
    }

    fun ask() {
        if (state.overlay == Overlay.Ask) {
            closeOverlay()
            return
        }
        if (engineState.password) return
        exitEmojiIfOpen()
        if (secrets?.get().isNullOrBlank()) {
            cancelActiveOverlayState()
            update {
                it.copy(
                    overlay = Overlay.NeedKey,
                    menu = false,
                    expanded = false,
                    keyDraft = "",
                    note = null,
                    engine = engineState,
                )
            }
            return
        }
        val input = connection()
        if (engineState.raw.isNotEmpty()) {
            input?.setComposingText("", 1)
            input?.finishComposingText()
            bridge.reset()
            lastComposingSpan = null
            candidateRaw = ""
            engineState = engineState.copy(
                raw = "",
                preedit = "",
                candidates = emptyList(),
                associating = false,
                touchHints = emptyList(),
                touchSamples = emptyList(),
            )
        }
        val field = input?.let(::readField)
        if (field != null && field.text.isNotBlank()) {
            source = field
            update {
                it.copy(
                    overlay = Overlay.Ask,
                    menu = false,
                    expanded = false,
                    askDraft = "",
                    askCursor = 0,
                    askAnswer = "",
                    askReason = "",
                    askAttached = field.text,
                    hasAskSource = true,
                    note = null,
                    engine = engineState,
                )
            }
            publish()
            launchAsk(field.text)
        } else {
            source = null
            val clipPreview = if (!engineState.noLearn) readClip(skipSensitive = true) else null
            update {
                it.copy(
                    overlay = Overlay.Ask,
                    menu = false,
                    expanded = false,
                    askDraft = "",
                    askCursor = 0,
                    askAnswer = "",
                    askReason = "",
                    askAttached = null,
                    hasAskSource = false,
                    busy = false,
                    clip = clipPreview,
                    note = null,
                    engine = engineState,
                )
            }
            publish()
        }
    }

    private fun launchAsk(question: String) {
        val key = secrets?.get()
        if (key.isNullOrBlank()) {
            update { it.copy(overlay = Overlay.NeedKey, busy = false, note = null) }
            return
        }
        update { it.copy(busy = true, askAnswer = "", askReason = "", note = null) }
        launchAi(
            key = key,
            model = askModel,
            system = ASK_PROMPT,
            user = question,
            temperature = 0.7,
            maxTokens = 4096,
            thinking = state.askThinking,
            onStream = { reason, answer ->
                update { it.copy(askReason = reason, askAnswer = stripWrapped(answer)) }
            },
            onOk = { text ->
                update { it.copy(busy = false, askAnswer = text, note = null) }
            },
        )
    }

    fun askClipboard() {
        if (engineState.password || engineState.noLearn) return
        val text = readClip(skipSensitive = true)?.trim().orEmpty()
        if (text.isEmpty()) {
            update { it.copy(note = "剪贴板是空的") }
            return
        }
        source = null
        update {
            it.copy(
                askAttached = text,
                hasAskSource = false,
                note = null,
            )
        }
        launchAsk(text)
    }

    fun retryAsk() {
        val q = state.askAttached?.takeIf { it.isNotBlank() } ?: return
        if (!state.busy) launchAsk(q)
    }

    fun clearAskQuestion() {
        val target = source ?: return
        if (target.start < 0) return
        val input = connection() ?: return
        val current = input.getExtractedText(
            android.view.inputmethod.ExtractedTextRequest().apply {
                hintMaxChars = 10000
                hintMaxLines = 200
            },
            0,
        )
        val original = current?.text?.toString()?.let {
            textAtDocumentRange(it, current.startOffset, target.start, target.end)
        }
        if (original == null || original != target.text) {
            update { it.copy(note = "原文已变化，请手动清空") }
            return
        }
        if (!input.setSelection(target.start, target.end) || !input.commitText("", 1)) {
            update { it.copy(note = "当前输入框未接受清空") }
            return
        }
        if (state.haptic) haptic(HapticKind.Delete)
        source = null
        update { it.copy(hasAskSource = false, note = "已清空原问题") }
    }

    fun pasteAndSaveKey() {
        val value = readClip()?.trim().orEmpty()
        if (value.isEmpty()) {
            update { it.copy(note = "剪贴板是空的") }
            return
        }
        val store = secrets
        if (store == null || runCatching { store.set(value) }.isFailure) {
            update { it.copy(note = "密钥保存失败，请稍后重试") }
            return
        }
        finishOverlay("密钥已保存")
        flashNote("密钥已保存")
    }

    fun translate() {
        if ((state.overlay as? Overlay.Result)?.kind == ResultKind.Translate) {
            closeOverlay()
            return
        }
        exitEmojiIfOpen()
        translate(TranslateTarget.Auto)
    }

    fun translate(target: TranslateTarget) {
        if (engineState.password) return
        val open = state.overlay as? Overlay.Result
        val reuse = open?.kind == ResultKind.Translate && source != null
        val field = if (reuse) source!! else prepareTransform(ResultKind.Translate)?.also { source = it } ?: return
        val key = secrets?.get().orEmpty()
        if (key.isBlank()) return
        lastPolishUndo = null
        update {
            it.copy(
                overlay = Overlay.Result(ResultKind.Translate),
                translateTarget = target,
                polishCandidates = emptyList(),
                polishSelected = 0,
                canUndoPolish = false,
                resultText = "",
                resultSource = field.text.take(80),
                note = null,
                busy = true,
                menu = false,
                expanded = false,
            )
        }
        launchAi(
            key = key,
            model = MODEL_FLASH,
            system = target.systemPrompt,
            user = field.text,
            temperature = 0.2,
            maxTokens = 2048,
            thinking = false,
            onStream = { _, content ->
                if (content.isNotBlank()) update { it.copy(resultText = stripWrapped(content)) }
            },
            onOk = { text ->
                update { it.copy(busy = false, resultText = text, note = null) }
            },
        )
    }

    fun retryTranslate() {
        if (!state.busy) translate(state.translateTarget)
    }

    fun retryPolish() {
        if (!state.busy) polish(state.polishTone)
    }

    fun applyAskPreset(preset: AskPreset) {
        update { it.copy(askDraft = preset.prompt, askCursor = preset.prompt.length, note = null) }
        if (!state.askAttached.isNullOrBlank() && !state.busy) {
            sendAsk()
        }
    }

    fun polish() {
        if ((state.overlay as? Overlay.Result)?.kind == ResultKind.Polish) {
            closeOverlay()
            return
        }
        exitEmojiIfOpen()
        polish(PolishTone.Auto)
    }

    fun polish(tone: PolishTone) {
        if (engineState.password) return
        val open = state.overlay as? Overlay.Result
        val reuse = open?.kind == ResultKind.Polish && source != null
        val field = if (reuse) source!! else prepareTransform(ResultKind.Polish)?.also { source = it } ?: return
        val key = secrets?.get().orEmpty()
        if (key.isBlank()) return
        lastPolishUndo = null
        val scene = extractHostScene(activeInfo, enter)
        val user = buildPolishUserPrompt(field.text, field.contextBefore, field.contextAfter, scene, tone)
        update {
            it.copy(
                overlay = Overlay.Result(ResultKind.Polish),
                polishTone = tone,
                polishCandidates = emptyList(),
                polishSelected = 0,
                resultText = "",
                resultSource = field.text.take(80),
                note = null,
                busy = true,
                menu = false,
                expanded = false,
                canUndoPolish = false,
            )
        }
        launchAi(
            key = key,
            model = MODEL_FLASH,
            system = ADAPTIVE_POLISH_SYSTEM_PROMPT,
            user = user,
            temperature = 0.35,
            maxTokens = 2048,
            thinking = false,
            onStream = { _, content ->
                val list = parsePolishStream(content)
                if (list.isNotEmpty()) {
                    update { prev ->
                        val index = prev.polishSelected.coerceIn(0, list.lastIndex)
                        prev.copy(
                            polishCandidates = list,
                            polishSelected = index,
                            resultText = list[index].text,
                        )
                    }
                }
            },
            onOk = { text ->
                val list = parsePolishStream(text)
                update { prev ->
                    val index = prev.polishSelected.coerceIn(0, maxOf(0, list.lastIndex))
                    prev.copy(
                        busy = false,
                        polishCandidates = list,
                        polishSelected = index,
                        resultText = list.getOrNull(index)?.text.orEmpty(),
                        note = if (list.isEmpty()) "没有返回正文" else null,
                    )
                }
            },
        )
    }

    fun selectPolishCandidate(index: Int) {
        val list = state.polishCandidates
        if (index !in list.indices) return
        update { it.copy(polishSelected = index, resultText = list[index].text) }
    }

    fun closeOverlay() = finishOverlay(null)

    private fun finishOverlay(note: String?) {
        aiToken++
        client.cancel()
        source = null
        if (state.overlay == Overlay.Ask) {
            engineState = engineState.copy(
                raw = "",
                preedit = "",
                candidates = emptyList(),
                associating = false,
                touchHints = emptyList(),
                touchSamples = emptyList(),
            )
        }
        update {
            it.copy(
                overlay = Overlay.None,
                busy = false,
                askAnswer = "",
                askReason = "",
                askDraft = "",
                askCursor = 0,
                askAttached = null,
                hasAskSource = false,
                resultText = "",
                resultSource = "",
                translateTarget = TranslateTarget.Auto,
                polishTone = PolishTone.Auto,
                polishCandidates = emptyList(),
                polishSelected = 0,
                note = note,
                engine = engineState,
            )
        }
        refreshTypingSuggestions()
    }

    fun toggleThinking() {
        val next = !state.askThinking
        update { it.copy(askThinking = next) }
        val q = state.askAttached?.takeIf { it.isNotBlank() }
        if (state.overlay == Overlay.Ask && !state.busy && q != null) {
            launchAsk(q)
        }
    }

    fun clearAttach() = update { it.copy(askAttached = null) }

    fun saveKey() {
        val value = state.keyDraft.trim()
        if (value.isEmpty()) return
        val store = secrets
        if (store == null || runCatching { store.set(value) }.isFailure) {
            update { it.copy(note = "密钥保存失败，请稍后重试") }
            return
        }
        update { it.copy(overlay = Overlay.None, keyDraft = "") }
    }

    fun sendAsk() {
        if (state.busy) return
        if (state.overlay == Overlay.Ask && engineState.raw.isNotEmpty()) {
            dispatch(EngineAct.Space)
        }
        val draft = state.askDraft.trim()
        val attached = state.askAttached
        if (draft.isEmpty() && attached.isNullOrBlank()) {
            update { it.copy(note = "先输入问题") }
            return
        }
        val key = secrets?.get()
        if (key.isNullOrBlank()) {
            update { it.copy(overlay = Overlay.NeedKey, note = null) }
            return
        }
        val user = when {
            draft.isEmpty() -> "请根据下面的文字给出可以直接使用的结果：\n$attached"
            attached.isNullOrBlank() -> draft
            else -> "$draft\n\n当前文字：\n$attached"
        }
        update { it.copy(busy = true, askAnswer = "", askReason = "", note = null) }
        launchAi(
            key = key,
            model = askModel,
            system = ASK_PROMPT,
            user = user,
            temperature = 0.7,
            maxTokens = 4096,
            thinking = state.askThinking,
            onStream = { reason, answer ->
                update { it.copy(askReason = reason, askAnswer = stripWrapped(answer)) }
            },
            onOk = { text ->
                update { it.copy(busy = false, askAnswer = text, note = null) }
            },
        )
    }

    fun insertResult() {
        val text = currentOutput() ?: return
        val input = connection() ?: return
        input.finishComposingText()
        bridge.reset()
        lastComposingSpan = null
        candidateRaw = ""
        engineState = engineState.copy(
            raw = "",
            preedit = "",
            candidates = emptyList(),
            associating = false,
            touchHints = emptyList(),
            touchSamples = emptyList(),
        )
        input.commitText(text, 1)
        publish()
        closeOverlay()
    }

    fun replaceResult() {
        val text = currentOutput() ?: return
        val input = connection() ?: return
        input.finishComposingText()
        bridge.reset()
        lastComposingSpan = null
        candidateRaw = ""
        engineState = engineState.copy(
            raw = "",
            preedit = "",
            candidates = emptyList(),
            associating = false,
            touchHints = emptyList(),
            touchSamples = emptyList(),
        )
        val target = source
        if (target != null && target.start >= 0) {
            val current = input.getExtractedText(
                android.view.inputmethod.ExtractedTextRequest().apply {
                    hintMaxChars = 10000
                    hintMaxLines = 200
                },
                0,
            )
            val original = current?.text?.toString()?.let {
                textAtDocumentRange(it, current.startOffset, target.start, target.end)
            }
            if (original == null) {
                update { it.copy(note = "无法定位原文，请重新选择后替换") }
                return
            }
            if (original == target.text) {
                if (!input.setSelection(target.start, target.end) || !input.commitText(text, 1)) {
                    update { it.copy(note = "当前输入框未接受替换，请重试") }
                    return
                }
                if ((state.overlay as? Overlay.Result)?.kind == ResultKind.Polish) {
                    lastPolishUndo = PolishUndo(target.start, target.start + text.length, target.text, text)
                    finishOverlay("已替换")
                    update { it.copy(canUndoPolish = true) }
                    return
                }
                closeOverlay()
                return
            }
            update { it.copy(note = "原文已变化，请重新选择后替换") }
            return
        }
        update { it.copy(note = "当前输入框不支持定位替换，请使用插入") }
    }

    fun undoPolish() {
        val undo = lastPolishUndo ?: return
        if (engineState.raw.isNotEmpty()) {
            lastPolishUndo = null
            update { it.copy(canUndoPolish = false, note = "当前输入未完成，无法撤回") }
            return
        }
        val input = connection() ?: return
        val current = input.getExtractedText(
            android.view.inputmethod.ExtractedTextRequest().apply {
                hintMaxChars = 10000
                hintMaxLines = 200
            },
            0,
        ) ?: return
        val replaced = current.text?.toString()?.let {
            textAtDocumentRange(it, current.startOffset, undo.start, undo.end)
        }
        if (replaced == null) {
            update { it.copy(note = "当前无法定位替换位置，不能撤回") }
            return
        }
        if (undo.start < 0 || undo.start > undo.end || replaced != undo.replaced) {
            lastPolishUndo = null
            update { it.copy(canUndoPolish = false, note = "原文已变化，无法撤回") }
            return
        }
        if (!input.setSelection(undo.start, undo.end) || !input.commitText(undo.original, 1)) {
            update { it.copy(note = "当前输入框未接受撤回，请重试") }
            return
        }
        if (state.haptic) haptic(HapticKind.Action)
        lastPolishUndo = null
        update { it.copy(canUndoPolish = false) }
        flashNote("已撤回")
    }

    fun undoClearInput() {
        val undo = lastClearUndo ?: return
        if (engineState.password || engineState.noLearn || engineState.raw.isNotEmpty()) {
            lastClearUndo = null
            update { it.copy(canUndoClear = false) }
            return
        }
        val restored = bridge.restoreClearedInput(undo.text, undo.selection)
        lastClearUndo = null
        if (!restored) {
            update { it.copy(canUndoClear = false) }
            flashNote("内容已变化，无法恢复")
            return
        }
        if (state.haptic) haptic(HapticKind.Action)
        val before = runCatching { connection()?.getTextBeforeCursor(64, 0)?.toString().orEmpty() }.getOrDefault("")
        engineState = engineState.copy(
            lastChineseContext = extractTrailingCjk(before),
            autoSpace = false,
            undoAutocorrect = null,
        )
        update { it.copy(canUndoClear = false) }
        flashNote("已恢复")
        publish()
    }

    fun copyResult() {
        val text = currentOutput() ?: return
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText("text", text))
        update { it.copy(note = "已复制") }
    }

    private fun prepareTransform(kind: ResultKind): FieldSource? {
        if (engineState.password) return null
        val key = secrets?.get()
        if (key.isNullOrBlank()) {
            update { it.copy(overlay = Overlay.NeedKey, menu = false, keyDraft = "") }
            return null
        }
        val field = connection()?.let(::readField)
        if (field == null) {
            lastPolishUndo = null
            update {
                it.copy(
                    overlay = Overlay.Result(kind),
                    resultText = "",
                    resultSource = "",
                    polishCandidates = emptyList(),
                    polishSelected = 0,
                    canUndoPolish = false,
                    note = "读不到输入框内容",
                    busy = false,
                    menu = false,
                )
            }
            return null
        }
        if (field.text.isBlank()) {
            lastPolishUndo = null
            update {
                it.copy(
                    overlay = Overlay.Result(kind),
                    resultText = "",
                    resultSource = "",
                    polishCandidates = emptyList(),
                    polishSelected = 0,
                    canUndoPolish = false,
                    note = "没有可处理的内容",
                    busy = false,
                    menu = false,
                )
            }
            return null
        }
        return field
    }

    private fun transform(kind: ResultKind, prompt: String, temperature: Double) {
        val field = prepareTransform(kind) ?: return
        val key = secrets?.get().orEmpty()
        if (key.isBlank()) return
        source = field
        lastPolishUndo = null
        update {
            it.copy(
                overlay = Overlay.Result(kind),
                polishCandidates = emptyList(),
                polishSelected = 0,
                canUndoPolish = false,
                resultText = "",
                resultSource = field.text.take(80),
                note = null,
                busy = true,
                menu = false,
                expanded = false,
            )
        }
        launchAi(
            key = key,
            model = MODEL_FLASH,
            system = prompt,
            user = field.text,
            temperature = temperature,
            maxTokens = 2048,
            thinking = false,
            onStream = { _, content ->
                if (content.isNotBlank()) update { it.copy(resultText = stripWrapped(content)) }
            },
            onOk = { text ->
                update { it.copy(busy = false, resultText = text, note = null) }
            },
        )
    }

    private fun launchAi(
        key: String,
        model: String,
        system: String,
        user: String,
        temperature: Double,
        maxTokens: Int,
        thinking: Boolean,
        onStream: (String, String) -> Unit = { _, _ -> },
        onOk: (String) -> Unit,
    ) {
        val ticket = ++aiToken
        scope.launch(Dispatchers.IO) {
            var lastEmit = 0L
            val result = client.stream(key, model, system, user, temperature, maxTokens, thinking) { reason, content ->
                val now = SystemClock.uptimeMillis()
                if (now - lastEmit >= 35L) {
                    lastEmit = now
                    scope.launch(Dispatchers.Main) {
                        if (ticket == aiToken) onStream(reason, content)
                    }
                }
            }
            withContext(Dispatchers.Main) {
                if (ticket != aiToken) return@withContext
                when (result) {
                    is AiResult.Ok -> onOk(result.text)
                    is AiResult.Err -> update {
                        it.copy(busy = false, note = result.message.ifBlank { null })
                    }
                }
            }
        }
    }

    private fun currentOutput(): String? {
        val raw = when (state.overlay) {
            is Overlay.Result -> state.resultText
            Overlay.Ask -> state.askAnswer
            else -> return null
        }
        val text = stripWrapped(raw)
        return text.ifBlank { null }
    }

    private fun applyFrame(frame: dev.cheng.keyboard.ime.gesture.GestureFrame) {
        if (state.haptic && frame.haptic != null) haptic(frame.haptic)
        updateTouch {
            it.copy(
                pressedId = frame.pressedId,
                popup = frame.popup,
                tapPreview = frame.tapPreview ?: it.tapPreview,
                backspaceHint = frame.backspaceHint,
                spaceSliding = frame.spaceSliding,
            )
        }
        frame.actions.forEach(::dispatch)
    }

    private fun scheduleTapClear(preview: TapPreview?) {
        tapClearJob?.cancel()
        if (preview == null) {
            updateTouch { it.copy(tapPreview = null) }
            return
        }
        tapClearJob = scope.launch {
            delay(40L)
            updateTouch { if (it.tapPreview == preview) it.copy(tapPreview = null) else it }
        }
    }

    private fun schedule(now: Long) {
        alarmJob?.cancel()
        val at = gesture.nextAlarm(now) ?: return
        alarmJob = scope.launch {
            kotlinx.coroutines.delay((at - android.os.SystemClock.uptimeMillis()).coerceAtLeast(0))
            val time = android.os.SystemClock.uptimeMillis()
            applyFrame(gesture.alarm(time))
            schedule(time)
        }
    }

    private fun dispatch(action: EngineAct, shown: EngineState? = null) {
        if (action == EngineAct.SwitchInputMethod) {
            calibrator.markDirty()
            switchIme()
            return
        }
        if (interceptAsk(action)) return
        val asking = state.overlay == Overlay.Ask
        val clearing = action == EngineAct.ClearInput && !asking
        if (!clearing) {
            refreshEditorContext(checkComposition = true)
            if (!asking) clearStaleAutoSpace()
            if (needsChineseNow(action)) refreshChinese()
        }
        val rawAct = if (action is EngineAct.Pick && shown != null) {
            val index = displayedCandidateIndex(engineState, shown, action.index)
            if (index == null) {
                publish()
                return
            }
            EngineAct.Pick(index)
        } else {
            action
        }
        val act = if (
            rawAct is EngineAct.Direct &&
            !asking &&
            engineState.language == Language.Chinese &&
            engineState.raw.isEmpty() &&
            !engineState.password &&
            !engineState.literalContext &&
            (rawAct.text == "。" || rawAct.text == "：")
        ) {
            val before = runCatching { connection()?.getTextBeforeCursor(2, 0)?.toString().orEmpty() }.getOrDefault("")
            val mapped = normalizeSmartDigitPunctuation(rawAct.text, before, engineState.language, composing = false)
            if (mapped != rawAct.text) EngineAct.Direct(mapped) else rawAct
        } else {
            rawAct
        }
        val explicitLearning = UserLearningPolicy.isExplicitLearning(act, engineState)
        val step = engine.reduce(engineState, act, enter)
        val clearOutcome = if (clearing) {
            bridge.clearInputWithOutcome(privateField = engineState.password || engineState.noLearn)
        } else {
            null
        }
        val clearResult = clearOutcome?.result
        when (clearResult) {
            ClearInputResult.Unchanged -> {
                publish()
                Toast.makeText(context, "输入框未确认清空", Toast.LENGTH_SHORT).show()
                return
            }
            ClearInputResult.CompositionFinalizedWithoutClear -> {
                Toast.makeText(context, "输入框未确认清空", Toast.LENGTH_SHORT).show()
            }
            ClearInputResult.Applied, null -> Unit
        }
        val paste = act is EngineAct.Paste && !asking
        if (paste) {
            val text = step.cmds.filterIsInstance<Cmd.Commit>().singleOrNull()?.text ?: return
            if (!bridge.commitPaste(text)) {
                publish()
                Toast.makeText(context, "输入框未确认粘贴，请检查内容", Toast.LENGTH_SHORT).show()
                return
            }
            clipExpireJob?.cancel()
            update { it.copy(freshClip = null) }
        }
        updateCalibrationForAction(act, step)
        if (step.pending == Pending.None && step.state.raw != engineState.raw) token++
        val pageChanged = step.state.page != engineState.page
        engineState = step.state
        if (pageChanged) {
            gesture.cancel()
            glideTracker.abort()
            tapClearJob?.cancel()
            touchSnapshot.value = TouchUiState()
        }
        if (act is EngineAct.Pick) lastComposingSpan = null
        if (clearResult != null) {
            token++
            candidateRaw = ""
            lastComposingSpan = null
            autoSpacePosition = null
            lastPolishUndo = null
            val undoable = if (
                clearResult == ClearInputResult.Applied &&
                !engineState.password &&
                !engineState.noLearn &&
                !clearOutcome.clearedText.isNullOrEmpty()
            ) {
                val cleared = clearOutcome.clearedText
                val span = clearOutcome.clearedSelection ?: EditorTextSpan(cleared.length, cleared.length)
                ClearUndo(cleared, span)
            } else {
                null
            }
            lastClearUndo = undoable
            typingSnapshot = null
            update {
                it.copy(
                    canUndoPolish = false,
                    canUndoClear = undoable != null,
                    typingSuggestions = emptyList(),
                )
            }
        }
        val mutatedText = !asking && !clearing && (
            engineState.raw.isNotEmpty() ||
                paste ||
                step.cmds.any { it is Cmd.Commit || it is Cmd.DeleteOne || it is Cmd.DeleteCount || it is Cmd.DeleteWord }
            )
        if (mutatedText && (lastPolishUndo != null || lastClearUndo != null)) {
            lastPolishUndo = null
            lastClearUndo = null
            update { it.copy(canUndoPolish = false, canUndoClear = false) }
        }
        if (act == EngineAct.Language && !engineState.uriOrEmail) {
            preferredLanguage = engineState.language
        }
        if (!asking) {
            step.cmds.filterIsInstance<Cmd.LearnZh>().forEach { cmd ->
                if (explicitLearning) {
                    val record = pinyin.learnWord(cmd.text, cmd.syllables, cmd.prevContext)
                    val bigrams = pinyin.bigramEntriesFor(cmd.prevContext, cmd.text)
                    if (record != null) {
                        scope.launch(db) {
                            val store = users ?: return@launch
                            store.saveZhEntry(record)
                            store.pruneZh()
                            for ((prev, next, count) in bigrams) store.saveZhBigram(prev, next, count)
                        }
                    }
                } else {
                    val bigrams = pinyin.observeWord(cmd.text, cmd.syllables, cmd.prevContext)
                    if (bigrams.isNotEmpty()) {
                        scope.launch(db) {
                            val store = users ?: return@launch
                            for ((prev, next, count) in bigrams) store.saveZhBigram(prev, next, count)
                        }
                    }
                }
            }
            step.cmds.filterIsInstance<Cmd.LearnZhBigram>().forEach { cmd ->
                val updated = pinyin.learnBigram(cmd.prev, cmd.next)
                if (updated.isNotEmpty()) {
                    scope.launch(db) {
                        val store = users ?: return@launch
                        for ((prev, next, count) in updated) store.saveZhBigram(prev, next, count)
                    }
                }
            }
            step.cmds.filterIsInstance<Cmd.LearnEn>().forEach { cmd ->
                latin.learn(cmd.word, cmd.prevWord)
                val prev = cmd.prevWord?.trim()?.lowercase().orEmpty()
                val bCount = if (prev.isNotEmpty()) latin.bigramCount(prev, cmd.word) else 0
                if (cmd.word.length >= 2 || bCount > 0) {
                    val freq = latin.userWords().firstOrNull { it.first == cmd.word }?.second ?: 20_000
                    scope.launch(db) {
                        val store = users ?: return@launch
                        if (cmd.word.length >= 2) store.saveEn(cmd.word, freq)
                        if (bCount > 0) store.saveEnBigram(prev, cmd.word.lowercase(), bCount)
                    }
                }
            }
            if (!paste && !clearing) bridge.apply(
                step.cmds,
                smartCommit = shouldUseSmartCommit(engineState.password, engineState.uriOrEmail || engineState.literalContext),
            )
            if (!engineState.autoSpace) {
                autoSpacePosition = null
            } else if (step.cmds.any { it is Cmd.Commit }) {
                autoSpacePosition = currentAutoSpacePosition()
            }
            if (engineState.raw.isEmpty()) lastComposingSpan = null
        } else {
            val next = editAskDraft(AskDraftState(state.askDraft, state.askCursor), step.cmds)
            update { it.copy(askDraft = next.text, askCursor = next.cursor) }
        }
        update { it.copy(expanded = false, menu = false) }
        when (step.pending) {
            Pending.Pinyin -> {
                publishEngine()
                requestPinyin(engineState.raw)
                scheduleTypingSuggestions()
            }
            Pending.Associate -> {
                requestAssociate(step.associateFrom.orEmpty())
                publish()
            }
            Pending.None -> publish()
        }
    }

    private fun currentAutoSpacePosition(): Int? =
        englishAutoSpacePosition(bridge.readTypingSnapshot(), engineState.lastEnglishWord)

    private fun clearStaleAutoSpace(): Boolean {
        if (!engineState.autoSpace || engineState.password) return false
        if (autoSpacePosition != null && autoSpacePosition == currentAutoSpacePosition()) return false
        autoSpacePosition = null
        engineState = engineState.copy(
            autoSpace = false,
            lastEnglishWord = null,
            undoAutocorrect = null,
            candidates = if (engineState.associating) emptyList() else engineState.candidates,
            associating = false,
        )
        return true
    }

    private fun synchronizeComposition(before: String) {
        val raw = engineState.raw
        if (!bridge.compositionWasRemoved(raw, before, lastComposingSpan)) return
        token++
        lastComposingSpan = null
        candidateRaw = ""
        calibrator.discardPending()
        engineState = engineState.copy(
            raw = "",
            preedit = "",
            candidates = emptyList(),
            associating = false,
            partialText = "",
            partialSyllables = "",
            partialSegments = emptyList(),
            rawCursor = -1,
            autoSpace = false,
            undoAutocorrect = null,
            verbatimFirst = false,
            lastEnglishWord = null,
            lastChineseContext = extractTrailingCjk(before.takeLast(raw.length)),
            touchHints = emptyList(),
            touchSamples = emptyList(),
        )
    }

    private fun updateCalibrationForAction(act: EngineAct, step: dev.cheng.keyboard.engine.EngineStep) {
        val isPrivate = engineState.password || engineState.noLearn || engineState.uriOrEmail || engineState.literalContext
        if (isPrivate) {
            calibrator.discardPending()
            return
        }
        when (act) {
            EngineAct.Backspace,
            EngineAct.BackspaceWord,
            EngineAct.ClearInput,
            EngineAct.UndoPartialSegment,
            is EngineAct.SetRawCursor,
            is EngineAct.Direct,
            is EngineAct.Paste,
            is EngineAct.MoveCursor,
            EngineAct.Language,
            EngineAct.CloseSymbols,
            is EngineAct.Page -> calibrator.markDirty()
            EngineAct.Shift -> {
                if (engineState.language == Language.Chinese && engineState.raw.isNotEmpty()) {
                    calibrator.markDirty()
                }
            }
            EngineAct.Space,
            is EngineAct.Pick,
            EngineAct.Enter -> {
                if (!matchesTouchSpelling(engineState, act)) calibrator.markDirty()
                val committed = step.state.raw.isEmpty() && step.cmds.any { it is Cmd.Commit }
                if (committed && calibrator.commitIfClean() && calibrator.shouldPersist() && unlockedInitialized) {
                    val (left, right, dy) = calibrator.snapshot()
                    calibrator.markPersisted()
                    scope.launch {
                        context.settingsStore.edit { prefs ->
                            prefs[PrefKeys.calibLeft] = left
                            prefs[PrefKeys.calibRight] = right
                            prefs[PrefKeys.calibDy] = dy
                        }
                    }
                }
            }
            is EngineAct.Letter -> {
                if (act.force != null) {
                    calibrator.markDirty()
                } else {
                    act.sample?.takeIf { it.primary == act.ch.lowercaseChar() }?.let(calibrator::record)
                }
            }
            is EngineAct.GlideEnglish,
            is EngineAct.GlidePinyin -> calibrator.markDirty()
            is EngineAct.Candidates,
            EngineAct.SwitchInputMethod -> Unit
        }
    }

    private fun interceptAsk(act: EngineAct): Boolean {
        if (state.overlay == Overlay.NeedKey) return editKey(act)
        if (state.overlay != Overlay.Ask || act != EngineAct.Enter) return false
        if (engineState.raw.isNotEmpty()) dispatch(EngineAct.Space)
        sendAsk()
        return true
    }

    private fun editKey(act: EngineAct): Boolean {
        val edited = editDraft(state.keyDraft, act)
        if (edited != null) {
            update { it.copy(keyDraft = edited) }
            return true
        }
        return when (act) {
            EngineAct.Enter -> {
                saveKey()
                true
            }
            EngineAct.Shift -> true
            else -> false
        }
    }

    private fun editDraft(current: String, act: EngineAct): String? = when (act) {
        is EngineAct.Letter -> current + when (act.force) {
            Choice.Symbol -> act.symbol
            Choice.Upper -> act.ch.uppercaseChar().toString()
            Choice.Lower -> act.ch.lowercaseChar().toString()
            null -> if (engineState.shift == ShiftState.Off) act.ch.lowercaseChar().toString() else act.ch.uppercaseChar().toString()
        }
        is EngineAct.Direct -> current + act.text
        is EngineAct.Paste -> current + act.text
        EngineAct.Space -> "$current "
        EngineAct.Backspace -> dropLastGrapheme(current)
        EngineAct.BackspaceWord -> ""
        EngineAct.ClearInput -> ""
        else -> null
    }

    private fun needsChineseNow(act: EngineAct): Boolean {
        if (engineState.language != Language.Chinese || engineState.raw.isEmpty() || engineState.password || engineState.literalContext) return false
        return when (act) {
            EngineAct.Space, EngineAct.Enter, is EngineAct.Direct, is EngineAct.Paste -> true
            is EngineAct.Letter -> act.force == Choice.Symbol || act.force == Choice.Upper ||
                (act.force == null && engineState.shift != ShiftState.Off)
            else -> false
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun refreshChinese() {
        if (!dictionariesReady) return
        if (candidateRaw == engineState.raw && engineState.candidates.isNotEmpty()) return
        val request = pinyinRequest?.takeIf { it.token == token } ?: decodePinyin(engineState.raw)
        val decoded = if (request.result.isCompleted && !request.result.isCancelled) {
            runCatching { request.result.getCompleted() }.getOrNull()
        } else {
            runCatching {
                runBlocking {
                    withTimeoutOrNull(200L) { request.result.await() }
                }
            }.getOrNull()
        } ?: return
        candidateRaw = engineState.raw
        engineState = engineState.copy(preedit = decoded.preedit, candidates = decoded.candidates)
    }

    private fun decodePinyin(raw: String): PinyinRequest {
        val current = ++token
        val useFuzzy = fuzzy
        val activeFuzzyConfig = if (useFuzzy) fuzzyConfig else FuzzyConfig.None
        val ctx = engineState.lastChineseContext + engineState.partialText
        val hints = if (engineState.uriOrEmail) emptyList() else engineState.touchHints
        val samples = if (engineState.uriOrEmail) emptyList() else engineState.touchSamples
        val result = scope.async(db) {
            pinyin.decode(raw, useFuzzy, ctx, hints, samples, {
                if (current != token) throw CancellationException("Pinyin input changed")
            }, activeFuzzyConfig)
        }
        return PinyinRequest(current, result).also { pinyinRequest = it }
    }

    private fun requestPinyin(raw: String) {
        if (engineState.language != Language.Chinese || engineState.literalContext || raw.isEmpty()) return
        val request = decodePinyin(raw)
        scope.launch {
            val decoded = request.result.await()
            if (request.token != token || engineState.raw != raw || engineState.language != Language.Chinese || engineState.literalContext) return@launch
            candidateRaw = raw
            showCandidates(EngineAct.Candidates(decoded.preedit, decoded.candidates))
        }
    }

    private fun requestAssociate(text: String) {
        val current = ++token
        scope.launch(db) {
            if (current != token) return@launch
            val items = pinyin.associate(text)
            withContext(Dispatchers.Main) {
                if (current != token || engineState.raw.isNotEmpty() || !engineState.associating) return@withContext
                showCandidates(EngineAct.Candidates("", items))
            }
        }
    }

    private suspend fun loadDictionaries() {
        val syllables = runCatching {
            context.assets.open("dict/syllables.txt").bufferedReader().use { reader ->
                reader.readLines()
                    .map { line -> line.replace("\uFEFF", "").trim().lowercase() }
                    .filter { line -> line.isNotEmpty() && line.all { it in 'a'..'z' } }
                    .toSet()
            }
        }.getOrDefault(emptySet())
        val fresh = if (syllables.isEmpty()) pinyin else PinyinDecoder(syllables)
        fresh.latin = latin
        fresh.poetry = runCatching {
            context.assets.open("poetry/lines.txt").bufferedReader().use { reader ->
                PoetryIndex.parse(reader.readText())
            }
        }.getOrDefault(PoetryIndex.Empty)
        val lmFile = installLanguageModel(context)
        val openedLm = if (lmFile != null) runCatching { BinaryLM.open(lmFile) }.getOrNull() else null
        if (openedLm != null) fresh.lm = openedLm
        val externalLmEnabled = runCatching {
            context.settingsStore.data.first()[PrefKeys.externalLmEnabled] ?: true
        }.getOrDefault(true)
        val gramFile = LanguageModelStore.activeGramFile(context, externalLmEnabled)
        val openedGram = if (gramFile != null) runCatching { GramLM.open(gramFile) }.getOrNull() else null
        fresh.gramLm = openedGram ?: GramLM.Empty
        val file = installLexicon(context)
        var openedBinary: BinaryLexicon? = null
        if (file != null) {
            val binary = runCatching { BinaryLexicon.open(file) }.getOrNull()
            if (binary != null) {
                openedBinary = binary
                val disabled = runCatching {
                    val prefs = context.settingsStore.data.first()
                    HotPackUpdater.effectiveDisabledPacks(
                        prefs[PrefKeys.hotPackAutoUpdate],
                        prefs[PrefKeys.disabledPacks],
                    )
                }.getOrDefault(emptySet())
                val packs = DictPackStore.loadAll(context, syllables)
                val packRows = DictPackStore.enabledRows(packs, disabled)
                val layered = if (packRows.isEmpty()) binary else CompositeLexicon(binary, packRows)
                fresh.lexicon = CachingLexicon(layered)
                val mergedGlide = HashMap<String, Int>(8_500)
                for ((letters, freq) in binary.topGlidePinyinVocab(8_000)) {
                    mergedGlide[letters] = freq
                }
                for (syl in syllables) {
                    if (syl.length >= 2 && syl !in mergedGlide) mergedGlide[syl] = 1_000
                }
                fresh.glideVocab = mergedGlide.entries
                    .sortedByDescending { it.value }
                    .map { it.key to it.value }
            }
        }
        val store = users
        if (store != null) {
            fresh.loadUserEntries(runCatching { store.loadZhEntries() }.getOrDefault(emptyList()))
            fresh.loadUserBigrams(runCatching { store.loadZhBigrams() }.getOrDefault(emptyList()))
            fresh.loadBlockedWords(runCatching { store.loadBlockedZh() }.getOrDefault(emptyList()))
        }
        val (previousLexicon, previousLm, previousGram) = synchronized(lexiconLock) {
            val prevLex = if (openedBinary != null) {
                val p = openLexicon
                openLexicon = openedBinary
                p
            } else {
                null
            }
            val prevLm = if (openedLm != null) {
                val p = openLm
                openLm = openedLm
                p
            } else {
                null
            }
            val prevGram = openGramLm
            openGramLm = openedGram
            Triple(prevLex, prevLm, prevGram)
        }
        pinyin = fresh
        dictionariesReady = true
        if (previousLexicon != null || previousLm != null || previousGram != null) {
            scope.launch(db) {
                previousLexicon?.close()
                previousLm?.close()
                previousGram?.close()
            }
        }
        triggerSilentHotPackCheck()
        runCatching {
            val stream = runCatching { context.assets.open("dict/english.tsv") }
                .getOrElse { GZIPInputStream(context.assets.open("dict/english.tsv.gz")) }
            stream.bufferedReader().use { reader ->
                latin.load(reader.lineSequence().mapNotNull { line ->
                    val bits = line.split('\t')
                    val freq = bits.getOrNull(1)?.toIntOrNull() ?: return@mapNotNull null
                    bits[0] to freq
                })
            }
        }
        if (store != null) {
            latin.loadUser(runCatching { store.loadEn() }.getOrDefault(emptyList()))
            latin.loadUserBigrams(runCatching { store.loadEnBigrams() }.getOrDefault(emptyList()))
        }
    }

    private fun reloadUserState() {
        val store = users ?: return
        pinyin.clearUser()
        latin.clearUser()
        scope.launch(db) {
            val zh = runCatching { store.loadZhEntries() }.getOrDefault(emptyList())
            val zhBigrams = runCatching { store.loadZhBigrams() }.getOrDefault(emptyList())
            val zhBlocked = runCatching { store.loadBlockedZh() }.getOrDefault(emptyList())
            val en = runCatching { store.loadEn() }.getOrDefault(emptyList())
            val enBigrams = runCatching { store.loadEnBigrams() }.getOrDefault(emptyList())
            pinyin.loadUserEntries(zh)
            pinyin.loadUserBigrams(zhBigrams)
            pinyin.loadBlockedWords(zhBlocked)
            latin.loadUser(en)
            latin.loadUserBigrams(enBigrams)
            withContext(Dispatchers.Main) {
                if (engineState.raw.isNotEmpty() && engineState.language == Language.Chinese) {
                    requestPinyin(engineState.raw)
                }
            }
        }
    }

    private fun reloadDictionaries() {
        scope.launch(loaderDispatcher) {
            runCatching { loadDictionaries() }
            withContext(Dispatchers.Main) {
                if (engineState.raw.isNotEmpty() && engineState.language == Language.Chinese) {
                    requestPinyin(engineState.raw)
                } else if (engineState.associating && engineState.candidates.isNotEmpty()) {
                    publish()
                }
            }
        }
    }

    private fun triggerSilentHotPackCheck() {
        val now = System.currentTimeMillis()
        if (now - lastHotPackTriggerMs < 30L * 60L * 1000L) return
        lastHotPackTriggerMs = now
        scope.launch(Dispatchers.IO) {
            runCatching { HotPackUpdater.checkAndUpdate(context, force = false) }
        }
    }

    private fun onClipboardChanged() {
        if (engineState.password || engineState.noLearn) {
            clipExpireJob?.cancel()
            update { it.copy(freshClip = null) }
            return
        }
        clipExpireJob?.cancel()
        val text = readClip(skipSensitive = true)
        if (text == null) {
            update { it.copy(freshClip = null, clip = null) }
            return
        }
        val merged = mergeRecentClips(text, state.recentClips)
        saveRecentClips(merged)
        update { it.copy(freshClip = text, clip = if (it.menu) text else it.clip, recentClips = merged) }
        clipExpireJob = scope.launch {
            delay(45_000)
            update { it.copy(freshClip = null) }
        }
    }

    private fun saveRecentClips(clips: List<String>) {
        if (!unlockedInitialized) return
        val encoded = encodeRecentClips(clips)
        scope.launch {
            context.settingsStore.edit { prefs ->
                prefs[PrefKeys.recentClips] = encoded
            }
        }
    }

    private fun savePinnedClips(clips: List<String>) {
        if (!unlockedInitialized) return
        val encoded = encodeRecentClips(clips, MAX_PINNED_CLIPS)
        scope.launch {
            context.settingsStore.edit { prefs ->
                prefs[PrefKeys.pinnedClips] = encoded
            }
        }
    }

    private fun saveRecentSymbols(symbols: List<String>) {
        if (!unlockedInitialized) return
        val encoded = encodeRecentTokens(symbols, 40)
        scope.launch {
            context.settingsStore.edit { prefs ->
                prefs[PrefKeys.recentSymbols] = encoded
            }
        }
    }

    private fun saveRecentEmojis(emojis: List<String>) {
        if (!unlockedInitialized) return
        val encoded = encodeRecentTokens(emojis, 40)
        scope.launch {
            context.settingsStore.edit { prefs ->
                prefs[PrefKeys.recentEmojis] = encoded
            }
        }
    }

    private fun flashNote(message: String) {
        noteClearJob?.cancel()
        update { it.copy(note = message) }
        noteClearJob = scope.launch {
            delay(1_800)
            update { if (it.note == message) it.copy(note = null) else it }
        }
    }

    private fun readClip(skipSensitive: Boolean = false): String? {
        val manager = clipboard ?: return null
        val clip = manager.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        if (skipSensitive && Build.VERSION.SDK_INT >= 33) {
            val sensitive = clip.description?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true
            if (sensitive) return null
        }
        return clip.getItemAt(0).coerceToText(context)?.toString()?.takeIf { it.isNotBlank() }
    }

    private fun publish() {
        typingRefreshJob?.cancel()
        refreshEditorContext()
        publishEngine()
        refreshTypingSuggestions()
    }

    private fun showCandidates(action: EngineAct.Candidates) {
        engineState = engine.reduce(engineState, action, enter).state
        publishEngine()
    }

    private fun publishEngine() {
        if (engineState.raw.isEmpty()) candidateRaw = ""
        update { prev ->
            val shownEngine = if (
                engineState.language == Language.Chinese &&
                engineState.raw.isNotEmpty() &&
                engineState.candidates.isEmpty() &&
                !engineState.associating &&
                candidateRaw.isNotEmpty() &&
                candidateRaw != engineState.raw &&
                prev.engine.candidates.isNotEmpty()
            ) {
                engineState.copy(candidates = prev.engine.candidates)
            } else {
                engineState
            }
            prev.copy(
                engine = shownEngine,
                enter = enter,
                fuzzy = fuzzy,
                typingSuggestions = prev.typingSuggestions.filterNot { suggestion ->
                    suggestion.kind == TypingAssistKind.DateTime &&
                        shownEngine.candidates.any { it.text == suggestion.replacement }
                },
            )
        }
    }

    private fun refreshEditorContext(checkComposition: Boolean = false) {
        val traits = activeInfo?.let(::fieldTraitsOf)
        // A no-learning field still needs literal address entry; helper suggestions remain suppressed.
        val allowed = inputActive && traits != null && !traits.password &&
            !traits.numeric && state.overlay == Overlay.None
        val sync = checkComposition && engineState.raw.isNotEmpty() && state.overlay != Overlay.Ask
        val before = if (allowed || sync) {
            val count = maxOf(if (allowed) 320 else 0, if (sync) engineState.raw.length else 0)
            runCatching { connection()?.getTextBeforeCursor(count, 0)?.toString() }.getOrNull()
        } else {
            null
        }
        if (sync && before != null) synchronizeComposition(before)
        val literal = allowed && before != null && isLiteralAddressContext(before.takeLast(320))
        if (engineState.literalContext != literal) {
            engineState = engineState.copy(
                literalContext = literal,
                shift = if (literal && engineState.shift != ShiftState.Caps) ShiftState.Off else engineState.shift,
            )
        }
    }

    private fun canShowTypingSuggestions(): Boolean = inputActive &&
        !engineState.password && !engineState.noLearn && state.overlay == Overlay.None && !state.menu

    private fun scheduleTypingSuggestions() {
        typingRefreshJob?.cancel()
        typingSnapshot = null
        if (state.typingSuggestions.isNotEmpty()) update { it.copy(typingSuggestions = emptyList()) }
        if (!canShowTypingSuggestions()) return
        typingRefreshJob = scope.launch {
            delay(60)
            refreshTypingSuggestions()
        }
    }

    private fun refreshTypingSuggestions() {
        val current = if (canShowTypingSuggestions()) bridge.readTypingSnapshot() else null
        typingSnapshot = current
        val suggestions = if (current == null) {
            emptyList()
        } else {
            val info = activeInfo
            val inputClass = info?.inputType?.and(EditorInfo.TYPE_MASK_CLASS)
            val variation = info?.inputType?.and(EditorInfo.TYPE_MASK_VARIATION)
            typingSuggestions(
                TypingAssistContext(
                    before = current.before,
                    after = current.after,
                    composing = engineState.raw.takeIf { current.before.endsWith(it) }.orEmpty(),
                    emailField = inputClass == EditorInfo.TYPE_CLASS_TEXT && (
                        variation == EditorInfo.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                            variation == EditorInfo.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
                        ),
                    uriField = inputClass == EditorInfo.TYPE_CLASS_TEXT && variation == EditorInfo.TYPE_TEXT_VARIATION_URI,
                    numeric = info?.let(::fieldTraitsOf)?.numeric == true,
                    hasSelection = current.selection.start != current.selection.end,
                ),
            ).filterNot { suggestion ->
                suggestion.kind == TypingAssistKind.DateTime &&
                    state.engine.candidates.any { it.text == suggestion.replacement }
            }
        }
        if (state.typingSuggestions != suggestions) update { it.copy(typingSuggestions = suggestions) }
    }

    private fun updateTouch(block: (TouchUiState) -> TouchUiState) {
        val current = touchSnapshot.value
        val next = block(current)
        if (next != current) touchSnapshot.value = next
    }

    private fun update(block: (UiState) -> UiState) {
        val current = snapshot.value
        val raw = block(current)
        val next = if (raw.overlay != Overlay.None || raw.menu || raw.engine.password || raw.engine.noLearn) {
            if (raw.typingSuggestions.isEmpty()) raw else raw.copy(typingSuggestions = emptyList())
        } else {
            raw
        }
        if (next != current) snapshot.value = next
    }
}
