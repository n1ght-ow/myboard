package dev.cheng.keyboard.ime

import dev.cheng.keyboard.ai.PolishCandidate
import dev.cheng.keyboard.ai.PolishTone
import dev.cheng.keyboard.ai.TranslateTarget
import dev.cheng.keyboard.engine.EngineState
import dev.cheng.keyboard.ime.gesture.BackspaceHint
import dev.cheng.keyboard.ime.gesture.PopupPreview
import dev.cheng.keyboard.ime.gesture.TapPreview
import dev.cheng.keyboard.ime.assist.TypingSuggestion
import dev.cheng.keyboard.model.EnterKind
import dev.cheng.keyboard.model.ThemeMode

enum class ResultKind { Translate, Polish }

sealed interface Overlay {
    data object None : Overlay
    data object Ask : Overlay
    data object NeedKey : Overlay
    data class Result(val kind: ResultKind) : Overlay
}

data class UiState(
    val engine: EngineState = EngineState(),
    val typingSuggestions: List<TypingSuggestion> = emptyList(),
    val theme: ThemeMode = ThemeMode.System,
    val heightScale: Float = 1f,
    val haptic: Boolean = true,
    val fuzzy: Boolean = false,
    val enter: EnterKind = EnterKind.Newline,
    val pressedId: String? = null,
    val popup: PopupPreview? = null,
    val tapPreview: TapPreview? = null,
    val backspaceHint: BackspaceHint = BackspaceHint.None,
    val spaceSliding: Boolean = false,
    val menu: Boolean = false,
    val clip: String? = null,
    val freshClip: String? = null,
    val recentClips: List<String> = emptyList(),
    val pinnedClips: List<String> = emptyList(),
    val expanded: Boolean = false,
    val overlay: Overlay = Overlay.None,
    val askDraft: String = "",
    val askCursor: Int = 0,
    val askAnswer: String = "",
    val askReason: String = "",
    val askAttached: String? = null,
    val askThinking: Boolean = false,
    val busy: Boolean = false,
    val resultText: String = "",
    val resultSource: String = "",
    val note: String? = null,
    val keyDraft: String = "",
    val symbolIndex: Int = 0,
    val symbolLocked: Boolean = false,
    val symbolRecent: Boolean = false,
    val recentSymbols: List<String> = emptyList(),
    val emojiIndex: Int = 0,
    val emojiRecent: Boolean = false,
    val recentEmojis: List<String> = emptyList(),
    val translateTarget: TranslateTarget = TranslateTarget.Auto,
    val polishTone: PolishTone = PolishTone.Auto,
    val polishCandidates: List<PolishCandidate> = emptyList(),
    val polishSelected: Int = 0,
    val canUndoPolish: Boolean = false,
    val canUndoClear: Boolean = false,
)
