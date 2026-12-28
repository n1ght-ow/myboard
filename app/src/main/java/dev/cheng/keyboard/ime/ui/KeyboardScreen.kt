package dev.cheng.keyboard.ime.ui

import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.runtime.key
import dev.cheng.keyboard.ai.TranslateTarget
import dev.cheng.keyboard.ai.defaultAskPresets
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import dev.cheng.keyboard.engine.snapDraftCursor
import kotlinx.coroutines.delay
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import dev.cheng.keyboard.ai.PolishTone
import dev.cheng.keyboard.data.clipboardPreviewText
import dev.cheng.keyboard.engine.applyCase
import dev.cheng.keyboard.ime.KeyboardController
import dev.cheng.keyboard.ime.Overlay
import dev.cheng.keyboard.ime.ResultKind
import dev.cheng.keyboard.ime.UiState
import dev.cheng.keyboard.ime.assist.TypingAssistKind
import dev.cheng.keyboard.ime.assist.TypingSuggestion
import dev.cheng.keyboard.ime.gesture.BackspaceHint
import dev.cheng.keyboard.ime.gesture.PopupPreview
import dev.cheng.keyboard.ime.gesture.TapPreview
import dev.cheng.keyboard.ime.gesture.KeyPointerChange
import dev.cheng.keyboard.ime.gesture.KeyPointerTracker
import dev.cheng.keyboard.ime.layout.HitContext
import dev.cheng.keyboard.ime.layout.PlacedKey
import dev.cheng.keyboard.ime.layout.hitKey
import dev.cheng.keyboard.ime.layout.placeFloatingPopup
import dev.cheng.keyboard.ime.layout.placeKeys
import dev.cheng.keyboard.ime.layout.touchSampleOf
import dev.cheng.keyboard.model.Candidate
import dev.cheng.keyboard.model.Choice
import dev.cheng.keyboard.model.EnterKind
import dev.cheng.keyboard.model.KeyKind
import dev.cheng.keyboard.model.KeyboardPage
import dev.cheng.keyboard.model.Language
import dev.cheng.keyboard.model.ShiftState
import dev.cheng.keyboard.model.ThemeMode
import kotlin.math.roundToInt

internal data class Palette(
    val board: Color,
    val key: Color,
    val funcKey: Color,
    val pressed: Color,
    val funcPressed: Color,
    val label: Color,
    val hint: Color,
    val accent: Color,
    val accentPressed: Color,
    val accentSoft: Color,
    val onAccent: Color,
    val icon: Color,
    val subtle: Color,
    val sheet: Color,
    val sheetElevated: Color,
    val keyShadow: Color,
    val keyBorder: Color,
    val divider: Color,
)

internal fun PointerEvent.hasPointerCancel(): Boolean {
    if (changes.isEmpty()) return false
    if (type == PointerEventType.Unknown || type == PointerEventType.Exit) return true
    return changes.all { !it.pressed && it.isConsumed }
}

internal fun PointerInputChange.asKeyPointerChange(cancelled: Boolean) = KeyPointerChange(
    id = id.value,
    pressed = pressed,
    down = changedToDown(),
    x = position.x,
    y = position.y,
    time = uptimeMillis,
    cancelled = cancelled,
)

private val DarkPalette = Palette(
    board = Color(0xFF161820),
    key = Color(0xFF2B2F3B),
    funcKey = Color(0xFF20242F),
    pressed = Color(0xFF3E4454),
    funcPressed = Color(0xFF333948),
    label = Color(0xFFF2F4F8),
    hint = Color(0xFF7D869C),
    accent = Color(0xFF4D8DF7),
    accentPressed = Color(0xFF3B78DF),
    accentSoft = Color(0x2B4D8DF7),
    onAccent = Color(0xFFFFFFFF),
    icon = Color(0xFFE3E7F2),
    subtle = Color(0xFF96A0B5),
    sheet = Color(0xFF1F232E),
    sheetElevated = Color(0xFF303544),
    keyShadow = Color(0x6606080D),
    keyBorder = Color(0x16FFFFFF),
    divider = Color(0x1FFFFFFF),
)

private val LightPalette = Palette(
    board = Color(0xFFECEEF3),
    key = Color(0xFFFFFFFF),
    funcKey = Color(0xFFD9DEE8),
    pressed = Color(0xFFCDD3E0),
    funcPressed = Color(0xFFC2C9D9),
    label = Color(0xFF161922),
    hint = Color(0xFF8891A5),
    accent = Color(0xFF2B6DE8),
    accentPressed = Color(0xFF1F58C6),
    accentSoft = Color(0x1C2B6DE8),
    onAccent = Color(0xFFFFFFFF),
    icon = Color(0xFF222736),
    subtle = Color(0xFF5D6679),
    sheet = Color(0xFFF7F8FC),
    sheetElevated = Color(0xFFFFFFFF),
    keyShadow = Color(0x29141A29),
    keyBorder = Color(0x12141A29),
    divider = Color(0x17182030),
)

@Composable
fun KeyboardRoot(
    controller: KeyboardController,
    inlineSuggestions: List<View> = emptyList(),
    onDismissInlineSuggestions: () -> Unit = {},
) {
    val state = controller.state
    val density = LocalDensity.current
    LaunchedEffect(density.density) { controller.configure(density.density) }
    val dark = when (state.theme) {
        ThemeMode.Dark -> true
        ThemeMode.Light -> false
        ThemeMode.System -> isSystemInDarkTheme()
    }
    val palette = if (dark) DarkPalette else LightPalette
    val configuration = LocalConfiguration.current
    val keyHeight = keyHeight(configuration.screenWidthDp, configuration.smallestScreenWidthDp, configuration.orientation, state.heightScale)
    val navPad = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val context = LocalContext.current
    val bottomPad = if (navPad > 0.dp) navPad else displayBottomPad(context, density)
    Column(
        Modifier
            .fillMaxWidth()
            .background(palette.board)
            .padding(bottom = bottomPad + 4.dp),
    ) {
        Box(Modifier.fillMaxWidth().height(0.6.dp).background(palette.divider))
        Toolbar(state, palette, controller, inlineSuggestions, onDismissInlineSuggestions)
        if (state.menu || state.overlay != Overlay.None) {
            val panelScroll = rememberScrollState()
            LaunchedEffect(state.menu, state.overlay) { panelScroll.scrollTo(0) }
            Column(Modifier.weight(1f, fill = false).verticalScroll(panelScroll)) {
                if (state.menu) MenuPanel(state, palette, controller)
                when (val overlay = state.overlay) {
                    Overlay.None -> Unit
                    Overlay.Ask -> AskPanel(state, palette, controller)
                    Overlay.NeedKey -> NeedKeyPanel(state, palette, controller)
                    is Overlay.Result -> ResultPanel(overlay.kind, state, palette, controller)
                }
            }
        }
        KeyArea(state, palette, controller, keyHeight)
    }
}

private fun displayBottomPad(context: android.content.Context, density: androidx.compose.ui.unit.Density): Dp {
    if (android.os.Build.VERSION.SDK_INT < 30) return 24.dp
    val px = runCatching {
        val manager = context.getSystemService(android.view.WindowManager::class.java)
        val insets = manager.currentWindowMetrics.windowInsets
        val navigation = insets.getInsetsIgnoringVisibility(android.view.WindowInsets.Type.navigationBars()).bottom
        val gesture = insets.getInsetsIgnoringVisibility(android.view.WindowInsets.Type.mandatorySystemGestures()).bottom
        maxOf(navigation, gesture)
    }.getOrDefault(0)
    return if (px > 0) with(density) { px.toDp() } else 24.dp
}

private val ToolbarHeight = 46.dp

private fun keyHeight(widthDp: Int, smallestDp: Int, orientation: Int, scale: Float): Dp {
    val tablet = smallestDp >= 600
    val landscape = orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val base = when {
        tablet -> 52f
        landscape -> 42f
        else -> 48f
    }
    return (base * scale).dp
}

@Composable
private fun Toolbar(
    state: UiState,
    palette: Palette,
    controller: KeyboardController,
    inlineSuggestions: List<View> = emptyList(),
    onDismissInlineSuggestions: () -> Unit = {},
) {
    val composing = state.engine.raw.isNotEmpty() || state.engine.candidates.isNotEmpty()
    if (!composing) {
        if (inlineSuggestions.isNotEmpty() && !state.menu && state.overlay == Overlay.None) {
            InlineAutofillRow(inlineSuggestions, palette, controller, onDismissInlineSuggestions)
        } else if (state.typingSuggestions.isEmpty()) {
            FunctionRow(state, palette, controller)
        } else {
            TypingSuggestionFunctionRow(state.typingSuggestions, palette, controller)
        }
        return
    }
    val preedit = state.engine.preedit.ifBlank { state.engine.raw }
    val toolbarHeight = with(LocalDensity.current) {
        maxOf(ToolbarHeight, 13.sp.toDp() + 20.sp.toDp() + 10.dp)
    }
    Column(Modifier.fillMaxWidth().height(toolbarHeight).padding(horizontal = 8.dp)) {
        if (preedit.isNotEmpty()) {
            Text(
                preedit,
                color = palette.accent,
                fontSize = 11.sp,
                lineHeight = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                modifier = Modifier.padding(start = 6.dp, top = 2.dp),
            )
        }
        val candidateScroll = rememberLazyListState()
        val suggestionScrollKey = if (state.typingSuggestions.isEmpty()) {
            null
        } else {
            typingSuggestionScrollKey(state.engine.raw, state.engine.preedit, state.typingSuggestions)
        }
        LaunchedEffect(
            state.engine.raw,
            state.engine.candidates.firstOrNull()?.text,
            suggestionScrollKey,
        ) {
            candidateScroll.scrollToItem(0)
        }
        Row(
            Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LazyRow(
                Modifier.weight(1f),
                state = candidateScroll,
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val primaryCandidateFirst =
                    state.engine.candidates.isNotEmpty() &&
                        state.typingSuggestions.any { it.kind == TypingAssistKind.DateTime }
                if (primaryCandidateFirst) {
                    item { CandidateChip(state, palette, controller, 0) }
                }
                items(state.typingSuggestions) { suggestion ->
                    TypingSuggestionChip(suggestion, palette, controller)
                }
                val candidateOffset = if (primaryCandidateFirst) 1 else 0
                items(state.engine.candidates.size - candidateOffset) { offset ->
                    CandidateChip(state, palette, controller, offset + candidateOffset)
                }
            }
            if (state.engine.candidates.isNotEmpty()) {
                Box(
                    Modifier
                        .padding(start = 4.dp)
                        .size(width = 34.dp, height = 30.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (state.expanded) palette.accentSoft else palette.funcKey.copy(alpha = 0.7f))
                        .semantics {
                            contentDescription = if (state.expanded) "收起候选词" else "展开候选词"
                            role = Role.Button
                        }
                        .clickable(onClick = controller::toggleExpanded)
                        .padding(horizontal = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    DismissIcon(
                        if (state.expanded) palette.accent else palette.icon,
                        Modifier.size(16.dp).rotate(if (state.expanded) 180f else 0f),
                    )
                }
            }
        }
    }
}

@Composable
private fun CandidateChip(state: UiState, palette: Palette, controller: KeyboardController, index: Int) {
    val shown = displayCandidateText(state, state.engine.candidates[index])
    val primary = index == 0 && !state.engine.associating
    Text(
        shown,
        color = if (primary) palette.accent else palette.label,
        fontSize = 16.sp,
        lineHeight = 20.sp,
        fontWeight = if (primary) FontWeight.SemiBold else FontWeight.Normal,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (primary) palette.accentSoft else Color.Transparent)
            .candidateTap(
                onClick = { controller.pick(state.engine, index) },
                onLongClick = { controller.forgetCandidate(state.engine, index) },
            )
            .padding(horizontal = 10.dp, vertical = 3.dp),
    )
}

@Composable
private fun TypingSuggestionFunctionRow(
    suggestions: List<TypingSuggestion>,
    palette: Palette,
    controller: KeyboardController,
) {
    val suggestionScroll = rememberScrollState()
    LaunchedEffect(typingSuggestionScrollKey("", "", suggestions)) {
        suggestionScroll.scrollTo(0)
    }
    Row(
        Modifier.fillMaxWidth().height(ToolbarHeight).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier
                .weight(1f)
                .horizontalScroll(suggestionScroll)
                .padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            suggestions.forEach { suggestion ->
                TypingSuggestionChip(suggestion, palette, controller)
            }
        }
        ToolButton(palette, label = "收起键盘", onClick = controller::dismiss) {
            HideKeyboardIcon(palette.subtle, Modifier.size(20.dp))
        }
    }
}

@Composable
private fun TypingSuggestionChip(
    suggestion: TypingSuggestion,
    palette: Palette,
    controller: KeyboardController,
) {
    val shape = RoundedCornerShape(11.dp)
    val shown = when (suggestion.kind) {
        TypingAssistKind.DateTime -> suggestion.replacement
        else -> suggestion.label.ifBlank { suggestion.replacement }
    }
    val description = typingSuggestionDescription(suggestion, shown)
    Row(
        Modifier
            .heightIn(min = 30.dp, max = 42.dp)
            .clip(shape)
            .background(palette.funcKey.copy(alpha = 0.82f))
            .border(0.7.dp, palette.divider, shape)
            .semantics {
                contentDescription = description
                role = Role.Button
            }
            .clickable { controller.pickTypingSuggestion(suggestion) }
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text(
            typingSuggestionKindLabel(suggestion),
            color = palette.accent,
            fontSize = 10.sp,
            lineHeight = 14.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
        Text(
            shown,
            color = palette.label,
            fontSize = 13.5.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

private data class TypingSuggestionScrollKey(
    val raw: String,
    val preedit: String,
    val suggestions: List<TypingSuggestion>,
)

private fun typingSuggestionScrollKey(
    raw: String,
    preedit: String,
    suggestions: List<TypingSuggestion>,
): TypingSuggestionScrollKey = TypingSuggestionScrollKey(
    raw = raw,
    preedit = preedit,
    suggestions = suggestions,
)

private fun typingSuggestionKindLabel(suggestion: TypingSuggestion): String = when (suggestion.kind) {
    TypingAssistKind.Email -> "邮箱"
    TypingAssistKind.Url -> "网址"
    TypingAssistKind.DateTime -> when {
        suggestion.id.startsWith("datetime:now:") -> "此刻"
        suggestion.id.startsWith("datetime:tomorrow:") -> "明天"
        suggestion.id.startsWith("datetime:yesterday:") -> "昨天"
        suggestion.replacement.startsWith("星期") -> "今日"
        ':' in suggestion.replacement -> "时间"
        else -> "日期"
    }
    TypingAssistKind.Calculator -> "计算"
}

private fun typingSuggestionDescription(suggestion: TypingSuggestion, shown: String): String {
    val action = when (suggestion.kind) {
        TypingAssistKind.Email -> "邮箱补全"
        TypingAssistKind.Url -> "网址补全"
        TypingAssistKind.DateTime -> when {
            suggestion.id.startsWith("datetime:now:") -> "插入当前时间"
            suggestion.id.startsWith("datetime:tomorrow:") -> "插入明天日期"
            suggestion.id.startsWith("datetime:yesterday:") -> "插入昨天日期"
            suggestion.replacement.startsWith("星期") -> "插入星期"
            ':' in suggestion.replacement -> "插入时间"
            else -> "插入日期"
        }
        TypingAssistKind.Calculator -> "插入计算结果"
    }
    return "$action $shown"
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.candidateTap(onClick: () -> Unit, onLongClick: () -> Unit): Modifier =
    this.combinedClickable(onClick = onClick, onLongClick = onLongClick)

private fun displayCandidateText(state: UiState, candidate: Candidate): String {
    return if (state.engine.language == Language.English && !state.engine.associating) {
        applyCase(candidate.text, state.engine.raw)
    } else if (state.engine.language == Language.English && state.engine.associating) {
        val ref = if (state.engine.shift != ShiftState.Off) {
            candidate.text.replaceFirstChar { it.uppercaseChar() }
        } else {
            candidate.text
        }
        applyCase(candidate.text, ref)
    } else {
        candidate.text
    }
}

@Composable
private fun InlineAutofillRow(
    views: List<View>,
    palette: Palette,
    controller: KeyboardController,
    onDismiss: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().height(ToolbarHeight).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ToolButton(palette, label = "关闭自动填充建议", onClick = onDismiss) {
            CloseIcon(palette.subtle, Modifier.size(16.dp))
        }
        Row(
            Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            views.forEach { view ->
                key(view.hashCode()) {
                    AndroidView(
                        factory = {
                            (view.parent as? android.view.ViewGroup)?.removeView(view)
                            view
                        },
                        modifier = Modifier.height(36.dp),
                    )
                }
            }
        }
        ToolButton(palette, label = "收起键盘", onClick = controller::dismiss) {
            HideKeyboardIcon(palette.subtle, Modifier.size(20.dp))
        }
    }
}

@Composable
private fun FunctionRow(state: UiState, palette: Palette, controller: KeyboardController) {
    val aiEnabled = !state.engine.password
    val clipboardEnabled = aiEnabled && !state.engine.noLearn
    val freshClip = state.freshClip?.takeIf { clipboardEnabled }
    val emojiActive = state.engine.page == KeyboardPage.Emoji
    Row(
        Modifier.fillMaxWidth().height(ToolbarHeight).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ToolButton(
            palette,
            label = "剪贴板",
            active = state.menu,
            showActiveBackground = false,
            onClick = controller::toggleMenu,
        ) {
            ClipboardIcon(if (state.menu) palette.accent else palette.icon, Modifier.size(20.dp))
        }
        ToolButton(
            palette,
            label = "表情",
            active = emojiActive,
            compact = true,
            onClick = controller::toggleEmojiPage,
        ) {
            EmojiIcon(if (emojiActive) palette.accent else palette.icon, Modifier.size(19.dp))
        }
        Box(
            Modifier.weight(1f).padding(horizontal = 4.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            val note = state.note?.takeIf { state.overlay == Overlay.None }
            if (state.canUndoPolish || state.canUndoClear) {
                val undoShape = RoundedCornerShape(14.dp)
                val undoLabel = if (state.canUndoPolish) "已替换" else "已清空"
                Row(
                    Modifier
                        .clip(undoShape)
                        .background(palette.sheet)
                        .border(0.8.dp, palette.divider, undoShape)
                        .clickable {
                            if (state.canUndoPolish) controller.undoPolish() else controller.undoClearInput()
                        }
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(undoLabel, color = palette.subtle, fontSize = 12.sp, maxLines = 1)
                    Text(
                        " 撤回",
                        color = palette.accent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            } else if (note != null) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(palette.accentSoft)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        note,
                        color = palette.accent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else if (freshClip != null) {
                val clipShape = RoundedCornerShape(16.dp)
                Row(
                    Modifier
                        .clip(clipShape)
                        .background(palette.sheet)
                        .border(0.8.dp, palette.divider, clipShape)
                        .padding(start = 9.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        Modifier
                            .weight(1f, fill = false)
                            .clickable { controller.pasteText(freshClip) },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        ClipboardIcon(palette.accent, Modifier.size(14.dp))
                        Text(
                            clipboardPreviewText(freshClip, maxCharacters = 5),
                            color = palette.label,
                            fontSize = 12.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Box(
                        Modifier
                            .padding(start = 2.dp)
                            .size(22.dp)
                            .clip(CircleShape)
                            .semantics { contentDescription = "忽略剪贴板建议" }
                            .clickable(onClick = controller::dismissFreshClip),
                        contentAlignment = Alignment.Center,
                    ) {
                        CloseIcon(palette.subtle, Modifier.size(11.dp))
                    }
                }
            }
        }
        Row(
            Modifier
                .alpha(if (aiEnabled) 1f else 0.38f)
                .padding(horizontal = 2.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val askActive = state.overlay == Overlay.Ask
            val translateActive = (state.overlay as? Overlay.Result)?.kind == ResultKind.Translate
            val polishActive = (state.overlay as? Overlay.Result)?.kind == ResultKind.Polish
            ToolButton(palette, label = "AI 询问", enabled = aiEnabled, active = askActive, compact = true, onClick = controller::ask) {
                AskIcon(if (askActive) palette.accent else palette.icon, Modifier.size(18.dp))
            }
            ToolButton(
                palette,
                label = "翻译",
                enabled = aiEnabled,
                active = translateActive,
                compact = true,
                onClick = controller::translate,
            ) {
                TranslateIcon(if (translateActive) palette.accent else palette.icon, Modifier.size(18.dp))
            }
            ToolButton(palette, label = "润色", enabled = aiEnabled, active = polishActive, compact = true, onClick = controller::polish) {
                PolishIcon(if (polishActive) palette.accent else palette.icon, Modifier.size(18.dp))
            }
        }
        ToolButton(palette, label = "收起键盘", onClick = controller::dismiss) {
            HideKeyboardIcon(palette.subtle, Modifier.size(20.dp))
        }
    }
}

@Composable
private fun ToolButton(
    palette: Palette,
    label: String,
    enabled: Boolean = true,
    active: Boolean = false,
    showActiveBackground: Boolean = true,
    compact: Boolean = false,
    onClick: () -> Unit,
    icon: @Composable () -> Unit,
) {
    Box(
        Modifier
            .height(if (compact) 32.dp else 36.dp)
            .widthIn(min = if (compact) 36.dp else 38.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (active && showActiveBackground) palette.accentSoft else Color.Transparent)
            .semantics {
                contentDescription = label
                role = Role.Button
            }
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        icon()
    }
}

@Composable
private fun MenuPanel(state: UiState, palette: Palette, controller: KeyboardController) {
    ClipboardPanel(state, palette, controller)
}

@Composable
private fun KeyArea(state: UiState, palette: Palette, controller: KeyboardController, keyHeight: Dp) {
    if (state.engine.page == KeyboardPage.Symbols) {
        SymbolPad(state, palette, controller, keyHeight)
        return
    }
    if (state.engine.page == KeyboardPage.Emoji) {
        EmojiPad(state, palette, controller, keyHeight)
        return
    }
    if (state.expanded && state.engine.candidates.isNotEmpty()) {
        CandidateGrid(state, palette, controller, keyHeight)
        return
    }
    val orientation = LocalConfiguration.current.orientation
    // A pointer-input handler can restart before Android delivers the finger's release.
    val pointers = remember(controller, state.engine.page, state.engine.language, orientation) { KeyPointerTracker() }
    val pressContexts = remember(pointers) { mutableMapOf<Long, HitContext>() }
    DisposableEffect(pointers) {
        onDispose { pointers.cancel(controller::onCancel) }
    }
    val outerDensity = LocalDensity.current
    val topSafeMarginPx = with(outerDensity) { 2.dp.toPx() }
    val minTopClearancePx = with(outerDensity) { (ToolbarHeight - 2.dp).toPx() }
    var topClearancePx by remember(outerDensity) { mutableFloatStateOf(minTopClearancePx) }
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .zIndex(1f)
            .onGloballyPositioned { coords ->
                topClearancePx = (coords.positionInParent().y - topSafeMarginPx).coerceAtLeast(minTopClearancePx)
            }
            .padding(horizontal = 0.dp),
    ) {
        val density = LocalDensity.current
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { keyHeight.toPx() }
        val gapX = with(density) { 6.dp.toPx() }
        val gapY = with(density) { 10.dp.toPx() }
        val side = with(density) { 4.dp.toPx() }
        val refWidthPx = ((widthPx - side * 2f - gapX * 9f) / 10f).coerceAtLeast(1f)
        val placement = remember(state.engine.page, state.engine.language, widthPx, heightPx, gapX, gapY, side) {
            placeKeys(state.engine.page, state.engine.language, widthPx, heightPx, gapX, gapY, side)
        }
        val placementState = rememberUpdatedState(placement)
        val widthState = rememberUpdatedState(widthPx)
        val refWidthState = rememberUpdatedState(refWidthPx)
        val heightState = rememberUpdatedState(heightPx)
        Box(
            Modifier
                .fillMaxWidth()
                .height(with(density) { placement.height.toDp() })
                .pointerInput(pointers) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Main)
                            val cancel = event.hasPointerCancel()
                            val keysNow = placementState.value.keys
                            val time = event.changes.firstOrNull()?.uptimeMillis ?: SystemClock.uptimeMillis()
                            fun press(pointer: KeyPointerChange, rollover: Boolean): Boolean {
                                val ctx = pressContexts.getOrPut(pointer.id) {
                                    controller.hitContext(widthState.value, refWidthState.value, heightState.value)
                                }
                                val hit = hitKey(keysNow, pointer.x, pointer.y, ctx) ?: return false
                                val sample = touchSampleOf(keysNow, pointer.x, pointer.y, hit.model, ctx)
                                return if (rollover) {
                                    controller.onRollover(hit.model, pointer.x, pointer.y, pointer.time, sample)
                                } else {
                                    controller.onDown(hit.model, pointer.x, pointer.y, pointer.time, sample)
                                    true
                                }
                            }
                            pointers.process(
                                changes = event.changes.map { it.asKeyPointerChange(cancel) },
                                onDown = { press(it, false) },
                                onRollover = { press(it, true) },
                                onMove = { pointer ->
                                    val ctx = pressContexts[pointer.id]
                                        ?: controller.hitContext(widthState.value, refWidthState.value, heightState.value)
                                    val hit = hitKey(keysNow, pointer.x, pointer.y, ctx)
                                    controller.onMove(
                                        pointer.x, pointer.y, pointer.time, hit?.model,
                                        hit?.let { touchSampleOf(keysNow, pointer.x, pointer.y, it.model, ctx) },
                                        released = !pointer.pressed,
                                    )
                                },
                                onUp = { controller.onUp(time) },
                                onCancel = controller::onCancel,
                            )
                            pressContexts.keys.retainAll(event.changes.filter { it.pressed }.map { it.id.value }.toSet())
                            event.changes.forEach { it.consume() }
                        }
                    }
                },
        ) {
            placement.keys.forEach { key ->
                KeyCap(key, state, palette, keyHeight) {
                    val time = SystemClock.uptimeMillis()
                    controller.onDown(key.model, key.x + key.w / 2, key.y + key.h / 2, time)
                    controller.onUp(time + 1)
                }
            }
            val tapPreview = state.tapPreview
            if (tapPreview != null && state.popup == null && !state.engine.password) {
                val tapAnchor = placement.keys.firstOrNull { it.model.id == tapPreview.keyId }
                if (tapAnchor != null) {
                    TapBubble(tapPreview, state.uppercaseKeyLabels, tapAnchor, widthPx, side, topClearancePx, palette, density)
                }
            }
            val popup = state.popup
            val anchor = placement.keys.firstOrNull { it.model.id == popup?.keyId }
            if (popup != null && anchor != null) {
                PopupKeys(popup, anchor, widthPx, side, topClearancePx, palette, density)
            }
            val backspaceAnchor = placement.keys.firstOrNull { it.model.kind == KeyKind.Backspace }
            if (state.backspaceHint != BackspaceHint.None && backspaceAnchor != null) {
                val hintWidth = 96.dp
                val hintHeight = 28.dp
                val bounds = placeFloatingPopup(
                    anchor = backspaceAnchor,
                    popupWidth = with(density) { hintWidth.toPx() },
                    popupHeight = with(density) { hintHeight.toPx() },
                    gapAbove = with(density) { 5.dp.toPx() },
                    boardWidth = widthPx,
                    sidePx = side,
                    topClearancePx = topClearancePx,
                )
                BackspaceHintPill(
                    hint = state.backspaceHint,
                    palette = palette,
                    modifier = Modifier
                        .zIndex(2f)
                        .offset { IntOffset(bounds.x.roundToInt(), bounds.y.roundToInt()) }
                        .size(hintWidth, hintHeight)
                        .shadow(elevation = 3.dp, shape = RoundedCornerShape(9.dp), clip = false),
                )
            }
        }
    }
}

private val UiState.uppercaseKeyLabels: Boolean
    get() = engine.language == Language.Chinese || engine.shift != ShiftState.Off

@Composable
private fun KeyCap(key: PlacedKey, state: UiState, palette: Palette, keyHeight: Dp, onActivate: () -> Unit) {
    val density = LocalDensity.current
    val pressed = state.pressedId == key.model.id
    val separating = key.model.kind == KeyKind.Shift &&
        state.engine.language == Language.Chinese &&
        state.engine.raw.isNotEmpty() &&
        !state.engine.password
    val shiftActive = key.model.kind == KeyKind.Shift &&
        !separating &&
        state.engine.shift != ShiftState.Off
    val onLettersPage = state.engine.page == KeyboardPage.Letters
    val onNumberPage = state.engine.page == KeyboardPage.Number
    val isLettersBottomKey = onLettersPage && when (key.model.kind) {
        KeyKind.PageNumber, KeyKind.PageSymbols, KeyKind.Char,
        KeyKind.Space, KeyKind.Language, KeyKind.Enter -> true
        else -> false
    }
    val isLettersBottomSpace = isLettersBottomKey && key.model.kind == KeyKind.Space
    val isPrimaryDigit = onNumberPage && key.model.id.startsWith("num-")
    val isNumberPunctuation = onNumberPage && (key.model.id == "comma" || key.model.id == "period")
    val isNumberPageControl = onNumberPage && when (key.model.kind) {
        KeyKind.PageLetters, KeyKind.PageSymbols, KeyKind.Space, KeyKind.Enter -> true
        else -> false
    }
    val isFunction = when (key.model.kind) {
        KeyKind.Shift,
        KeyKind.Backspace,
        KeyKind.Language,
        KeyKind.PageLetters,
        KeyKind.PageNumber,
        KeyKind.PageSymbols,
        KeyKind.PageMore -> true
        KeyKind.Char -> isLettersBottomKey || (onNumberPage && !isPrimaryDigit)
        else -> false
    }
    val spaceSlidingNow = key.model.kind == KeyKind.Space && state.spaceSliding && pressed
    val fill = when {
        key.model.accent -> if (pressed) palette.accentPressed else palette.accent
        spaceSlidingNow -> palette.accentSoft
        shiftActive -> if (pressed) palette.pressed else palette.key
        isFunction -> if (pressed) palette.funcPressed else palette.funcKey
        else -> if (pressed) palette.pressed else palette.key
    }
    val showUpper = key.model.kind == KeyKind.Letter && state.uppercaseKeyLabels
    val accessibleLabel = when (key.model.kind) {
        KeyKind.Letter -> if (showUpper) key.model.label.uppercase() else key.model.label
        KeyKind.Shift -> if (separating) "分词" else "切换大小写"
        KeyKind.Backspace -> "删除"
        KeyKind.Enter -> when {
            state.overlay == Overlay.Ask -> "发送"
            state.overlay == Overlay.NeedKey -> "完成"
            else -> when (state.enter) {
                EnterKind.Newline -> "换行"
                EnterKind.Go -> "前往"
                EnterKind.Search -> "搜索"
                EnterKind.Send -> "发送"
                EnterKind.Next -> "下一项"
                EnterKind.Done -> "完成"
            }
        }
        KeyKind.Space -> "空格"
        KeyKind.Language -> "切换中英文"
        else -> key.model.label
    }
    val corner = RoundedCornerShape(
        when {
            isLettersBottomKey || isNumberPageControl || isNumberPunctuation -> 10.dp
            key.model.kind == KeyKind.Enter -> 11.dp
            else -> 8.5.dp
        },
    )
    val keyWidth = with(density) { key.w.toDp() }
    val actualKeyHeight = with(density) { key.h.toDp() }
    val surfaceModifier = Modifier
        .padding(top = if (pressed) 1.dp else 0.dp)
        .clip(corner)
        .background(if (pressed) fill else palette.keyShadow)
        .padding(bottom = if (pressed) 0.dp else 1.dp)
        .clip(corner)
        .background(fill)
        .border(
            width = 0.5.dp,
            color = when {
                shiftActive && state.engine.shift == ShiftState.Caps -> palette.accent.copy(alpha = 0.45f)
                spaceSlidingNow -> palette.accent.copy(alpha = 0.65f)
                else -> palette.keyBorder
            },
            shape = corner,
        )
    Box(
        Modifier
            .offset { IntOffset(key.x.toInt(), key.y.toInt()) }
            .width(with(density) { key.w.toDp() })
            .height(with(density) { key.h.toDp() })
            .clearAndSetSemantics {
                contentDescription = accessibleLabel
                role = Role.Button
                if (key.model.kind == KeyKind.Language) {
                    stateDescription = if (state.engine.language == Language.Chinese) "中文" else "英文"
                } else if (key.model.kind == KeyKind.Shift && !separating) {
                    stateDescription = when (state.engine.shift) {
                        ShiftState.Off -> "小写"
                        ShiftState.Once -> "下次大写"
                        ShiftState.Caps -> "大写锁定"
                    }
                }
                onClick { onActivate(); true }
            }
            .then(surfaceModifier),
        contentAlignment = Alignment.Center,
    ) {
        when (key.model.kind) {
            KeyKind.Letter -> {
                if (key.model.hint != null) {
                    Text(
                        key.model.hint,
                        color = palette.hint,
                        fontSize = 9.5.sp,
                        lineHeight = 10.sp,
                        modifier = Modifier.align(Alignment.TopEnd).padding(top = 2.5.dp, end = 4.dp),
                    )
                }
                Text(
                    if (showUpper) key.model.label.uppercase() else key.model.label,
                    color = palette.label,
                    fontSize = 21.sp,
                    fontWeight = if (showUpper) FontWeight.Medium else FontWeight.Normal,
                    modifier = Modifier.offset(y = 2.dp),
                )
            }
            KeyKind.Shift -> {
                if (separating) {
                    Text("分词", color = palette.label, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                } else {
                    val shiftColor = if (state.engine.shift == ShiftState.Caps) palette.accent else palette.icon
                    ShiftIcon(shiftColor, state.engine.shift, Modifier.size(20.dp))
                }
            }
            KeyKind.Backspace -> BackspaceIcon(
                palette.icon,
                Modifier.size(21.dp),
            )
            KeyKind.Enter -> {
                val effectiveEnter = when (state.overlay) {
                    Overlay.Ask -> EnterKind.Send
                    Overlay.NeedKey -> EnterKind.Done
                    else -> state.enter
                }
                EnterIcon(
                    palette.onAccent,
                    Modifier.size(21.dp),
                    kind = effectiveEnter,
                )
            }
            KeyKind.Space -> {
                val spaceLabel = when {
                    spaceSlidingNow -> "← 移动光标 →"
                    onNumberPage -> "空格"
                    isLettersBottomSpace && state.engine.language == Language.Chinese -> "空格"
                    isLettersBottomSpace -> "English"
                    state.engine.language == Language.Chinese -> "中文"
                    else -> "English"
                }
                FittedKeyLabel(
                    text = spaceLabel,
                    maxWidth = keyWidth,
                    maxHeight = actualKeyHeight,
                    maxFontSize = 12f,
                    color = if (spaceSlidingNow) palette.accent else palette.subtle,
                    fontWeight = if (spaceSlidingNow) FontWeight.SemiBold else FontWeight.Medium,
                )
                if (!onNumberPage && !isLettersBottomSpace && !spaceSlidingNow) {
                    Box(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 4.dp)
                            .width(26.dp)
                            .height(2.dp)
                            .clip(CircleShape)
                            .background(palette.divider),
                    )
                }
            }
            KeyKind.Language -> {
                if (isLettersBottomKey) {
                    FittedKeyLabel(
                        text = "中英",
                        maxWidth = keyWidth,
                        maxHeight = actualKeyHeight,
                        maxFontSize = 14f,
                        color = palette.label,
                        fontWeight = FontWeight.Medium,
                    )
                } else {
                    LanguageMark(state.engine.language, palette)
                }
            }
            else -> {
                val numberDigitSize = numberDigitFontSize(actualKeyHeight, density.fontScale)
                when {
                    isPrimaryDigit -> Text(
                        key.model.label,
                        color = palette.label,
                        fontSize = numberDigitSize.sp,
                        lineHeight = numberDigitSize.sp,
                        fontWeight = FontWeight.Normal,
                        maxLines = 1,
                        softWrap = false,
                        textAlign = TextAlign.Center,
                    )
                    isNumberPunctuation || (isLettersBottomKey && key.model.kind == KeyKind.Char) -> BottomPunctuation(
                        text = key.model.label,
                        isComma = key.model.id == "comma",
                        color = palette.label,
                    )
                    onNumberPage && key.model.kind == KeyKind.Char -> FittedKeyLabel(
                        text = key.model.label,
                        maxWidth = keyWidth,
                        maxHeight = actualKeyHeight,
                        maxFontSize = 20f,
                        color = palette.label,
                        fontWeight = FontWeight.Medium,
                    )
                    onNumberPage && key.model.kind == KeyKind.PageLetters -> FittedKeyLabel(
                        text = key.model.label,
                        maxWidth = keyWidth,
                        maxHeight = actualKeyHeight,
                        maxFontSize = 14f,
                        color = palette.label,
                        fontWeight = FontWeight.Medium,
                    )
                    onNumberPage && key.model.kind == KeyKind.PageSymbols -> FittedKeyLabel(
                        text = key.model.label,
                        maxWidth = keyWidth,
                        maxHeight = actualKeyHeight,
                        maxFontSize = 14f,
                        color = palette.label,
                        fontWeight = FontWeight.Medium,
                    )
                    isLettersBottomKey -> FittedKeyLabel(
                        text = key.model.label,
                        maxWidth = keyWidth,
                        maxHeight = actualKeyHeight,
                        maxFontSize = 14f,
                        color = palette.label,
                        fontWeight = FontWeight.Medium,
                    )
                    else -> Text(
                        key.model.label,
                        color = if (key.model.accent) palette.onAccent else palette.label,
                        fontSize = when {
                            key.model.label.length > 1 -> 13.sp
                            else -> 19.sp
                        },
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

@Composable
private fun BottomPunctuation(text: String, isComma: Boolean, color: Color) {
    Spacer(
        Modifier.fillMaxSize().drawWithCache {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color.toArgb()
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                textSize = 24.sp.toPx()
            }
            // Center the visible mark even when its glyph has fullwidth side bearings.
            val bounds = Rect()
            paint.getTextBounds(text, 0, text.length, bounds)
            val targetSize = minOf((if (isComma) 9.sp else 7.sp).toPx(), size.minDimension * 0.36f)
            paint.textSize *= targetSize / maxOf(bounds.width(), bounds.height(), 1)
            paint.getTextBounds(text, 0, text.length, bounds)
            val x = size.width / 2f - bounds.exactCenterX()
            val baseline = size.height / 2f - bounds.exactCenterY()
            onDrawBehind {
                drawIntoCanvas { it.nativeCanvas.drawText(text, x, baseline, paint) }
            }
        },
    )
}

private fun numberDigitFontSize(keyHeight: Dp, fontScale: Float): Float {
    val baseSize = when {
        keyHeight <= 40.dp -> 22f
        keyHeight < 46.dp -> 24f
        else -> 26f
    }
    val scaledHeightLimit = (keyHeight.value - 10f).coerceAtLeast(18f) /
        fontScale.coerceAtLeast(1f)
    return minOf(baseSize, scaledHeightLimit)
}

@Composable
private fun FittedKeyLabel(
    text: String,
    maxWidth: Dp,
    maxHeight: Dp,
    maxFontSize: Float,
    color: Color,
    fontWeight: FontWeight,
) {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val availableWidth = (maxWidth - 6.dp).coerceAtLeast(1.dp)
    val availableWidthPx = with(density) { availableWidth.toPx() }
    val measuredWidthPx = remember(text, maxFontSize, fontWeight, density, measurer) {
        measurer.measure(
            text = text,
            style = TextStyle(fontSize = maxFontSize.sp, fontWeight = fontWeight),
            maxLines = 1,
            softWrap = false,
        ).size.width.toFloat()
    }
    val widthFittedSize = if (measuredWidthPx <= availableWidthPx) {
        maxFontSize
    } else {
        maxFontSize * availableWidthPx / measuredWidthPx.coerceAtLeast(1f)
    }
    val heightFittedSize = (maxHeight.value - 8f).coerceAtLeast(1f) /
        density.fontScale.coerceAtLeast(0.01f)
    val fittedSize = minOf(maxFontSize, widthFittedSize, heightFittedSize)
    Text(
        text,
        color = color,
        fontSize = fittedSize.sp,
        lineHeight = fittedSize.sp,
        fontWeight = fontWeight,
        maxLines = 1,
        softWrap = false,
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun LanguageMark(language: Language, palette: Palette) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        GlobeIcon(palette.icon, Modifier.size(16.dp))
        Text(
            if (language == Language.Chinese) "中" else "EN",
            color = palette.subtle,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.SemiBold,
            lineHeight = 10.sp,
        )
    }
}

@Composable
internal fun BackspaceHintPill(
    hint: BackspaceHint,
    palette: Palette,
    modifier: Modifier = Modifier,
) {
    if (hint == BackspaceHint.None) return
    val armed = hint == BackspaceHint.ClearArmed
    val shape = RoundedCornerShape(9.dp)
    Box(
        modifier
            .clip(shape)
            .background(if (armed) palette.accent else palette.sheetElevated)
            .border(0.7.dp, if (armed) palette.accent else palette.divider, shape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (armed) "松开清空" else "上滑清空",
            color = if (armed) palette.onAccent else palette.label,
            fontSize = 12.sp,
            lineHeight = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
private fun TapBubble(
    tap: TapPreview,
    showUpper: Boolean,
    anchor: PlacedKey,
    boardWidth: Float,
    side: Float,
    topClearancePx: Float,
    palette: Palette,
    density: androidx.compose.ui.unit.Density,
) {
    val anchorWidthDp = with(density) { anchor.w.toDp() }
    val bubbleWidth = (anchorWidthDp + 4.dp).coerceIn(34.dp, 40.dp)
    val bubbleHeight = 38.dp
    val gapAbove = 5.dp
    val bounds = placeFloatingPopup(
        anchor = anchor,
        popupWidth = with(density) { bubbleWidth.toPx() },
        popupHeight = with(density) { bubbleHeight.toPx() },
        gapAbove = with(density) { gapAbove.toPx() },
        boardWidth = boardWidth,
        sidePx = side,
        topClearancePx = topClearancePx,
    )
    val tickWidth = 8.dp
    val tickWidthPx = with(density) { tickWidth.toPx() }
    val tickInsetPx = with(density) { 6.dp.toPx() }
    val tickMaxX = (bounds.width - tickInsetPx - tickWidthPx).coerceAtLeast(tickInsetPx)
    val tickX = (anchor.x + anchor.w * 0.5f - bounds.x - tickWidthPx * 0.5f).coerceIn(tickInsetPx, tickMaxX)
    val bubbleShape = RoundedCornerShape(10.dp)
    Box(
        Modifier
            .zIndex(2f)
            .offset { IntOffset(bounds.x.roundToInt(), bounds.y.roundToInt()) }
            .size(bubbleWidth, bubbleHeight)
            .shadow(elevation = 3.dp, shape = bubbleShape, clip = false)
            .clip(bubbleShape)
            .background(palette.sheetElevated)
            .border(0.7.dp, palette.divider, bubbleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (showUpper) tap.label.uppercase() else tap.label,
            color = palette.label,
            fontSize = 19.sp,
            lineHeight = 20.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            modifier = Modifier.offset(y = (-1).dp),
        )
        Box(
            Modifier
                .align(Alignment.BottomStart)
                .offset { IntOffset(tickX.roundToInt(), 0) }
                .padding(bottom = 3.dp)
                .size(width = tickWidth, height = 2.dp)
                .clip(CircleShape)
                .background(palette.accent.copy(alpha = 0.5f)),
        )
    }
}

@Composable
private fun PopupKeys(
    popup: PopupPreview,
    anchor: PlacedKey,
    boardWidth: Float,
    side: Float,
    topClearancePx: Float,
    palette: Palette,
    density: androidx.compose.ui.unit.Density,
) {
    val cellWidth = 34.dp
    val cellHeight = 32.dp
    val gap = 2.dp
    val pad = 3.dp
    val barWidth = pad * 2 + cellWidth * 3 + gap * 2
    val barHeight = pad * 2 + cellHeight
    val gapAbove = 5.dp
    val bounds = placeFloatingPopup(
        anchor = anchor,
        popupWidth = with(density) { barWidth.toPx() },
        popupHeight = with(density) { barHeight.toPx() },
        gapAbove = with(density) { gapAbove.toPx() },
        boardWidth = boardWidth,
        sidePx = side,
        topClearancePx = topClearancePx,
    )
    val cells = listOf(Choice.Upper to popup.upper, Choice.Symbol to popup.symbol, Choice.Lower to popup.lower)
    val bubbleShape = RoundedCornerShape(11.dp)
    Box(
        Modifier
            .zIndex(2f)
            .offset { IntOffset(bounds.x.roundToInt(), bounds.y.roundToInt()) }
            .size(barWidth, barHeight)
            .shadow(elevation = 4.dp, shape = bubbleShape, clip = false)
            .clip(bubbleShape)
            .background(palette.sheetElevated)
            .border(0.7.dp, palette.divider, bubbleShape)
            .padding(pad),
    ) {
        cells.forEachIndexed { index, (choice, label) ->
            val selected = popup.choice == choice
            Box(
                Modifier
                    .offset(x = (cellWidth + gap) * index)
                    .size(width = cellWidth, height = cellHeight)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (selected) palette.accent else Color.Transparent),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    color = if (selected) palette.onAccent else palette.label.copy(alpha = 0.76f),
                    fontSize = if (selected) 17.sp else 14.sp,
                    lineHeight = 18.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun CandidateGrid(state: UiState, palette: Palette, controller: KeyboardController, keyHeight: Dp) {
    val rows = packCandidateRows(state)
    Column(
        Modifier
            .fillMaxWidth()
            .height(keyHeight * 4 + 30.dp)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 6.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        rows.forEach { row ->
            val usedSpan = row.sumOf { it.span }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { cell ->
                    val primary = cell.index == 0 && !state.engine.associating
                    val cellShape = RoundedCornerShape(10.dp)
                    Text(
                        cell.shown,
                        color = if (primary) palette.accent else palette.label,
                        fontSize = 16.sp,
                        fontWeight = if (primary) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .weight(cell.span.toFloat())
                            .clip(cellShape)
                            .background(if (primary) palette.accentSoft else palette.key)
                            .border(
                                width = 0.6.dp,
                                color = if (primary) palette.accent.copy(alpha = 0.35f) else palette.keyBorder,
                                shape = cellShape,
                            )
                            .candidateTap(
                                onClick = { controller.pick(state.engine, cell.index) },
                                onLongClick = { controller.forgetCandidate(state.engine, cell.index) },
                            )
                            .padding(horizontal = 6.dp, vertical = 11.dp),
                    )
                }
                if (usedSpan < 4) {
                    Box(Modifier.weight((4 - usedSpan).toFloat()))
                }
            }
        }
    }
}

private data class PackedCandidate(val index: Int, val shown: String, val span: Int)

private fun packCandidateRows(state: UiState): List<List<PackedCandidate>> {
    val rows = ArrayList<List<PackedCandidate>>()
    var current = ArrayList<PackedCandidate>(4)
    var currentSpan = 0
    state.engine.candidates.forEachIndexed { index, candidate ->
        val shown = displayCandidateText(state, candidate)
        val visualWeight = shown.sumOf { ch -> if (ch.code > 127) 2 else 1 }
        val span = when {
            visualWeight >= 15 -> 4
            visualWeight >= 9 -> 2
            else -> 1
        }
        if (currentSpan + span > 4 && current.isNotEmpty()) {
            rows += current
            current = ArrayList(4)
            currentSpan = 0
        }
        current += PackedCandidate(index, shown, span)
        currentSpan += span
        if (currentSpan == 4) {
            rows += current
            current = ArrayList(4)
            currentSpan = 0
        }
    }
    if (current.isNotEmpty()) rows += current
    return rows
}

@Composable
private fun rememberBlinkingCursorVisible(resetKey: Any?, active: Boolean): Boolean {
    var visible by remember { mutableStateOf(active) }
    LaunchedEffect(resetKey, active) {
        if (!active) {
            visible = false
            return@LaunchedEffect
        }
        visible = true
        while (true) {
            delay(530L)
            visible = !visible
        }
    }
    return visible
}

@Composable
private fun AskPanel(state: UiState, palette: Palette, controller: KeyboardController) {
    Column(Modifier.sheet(palette)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AskIcon(palette.accent, Modifier.size(16.dp))
            Text(
                "AI 询问",
                color = palette.label,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 6.dp),
            )
            Spacer(Modifier.weight(1f))
            val thinkShape = RoundedCornerShape(8.dp)
            Text(
                "深度思考",
                color = if (state.askThinking) palette.accent else palette.subtle,
                fontSize = 11.5.sp,
                fontWeight = if (state.askThinking) FontWeight.SemiBold else FontWeight.Normal,
                modifier = Modifier
                    .clip(thinkShape)
                    .background(if (state.askThinking) palette.accentSoft else Color.Transparent)
                    .border(
                        width = 0.6.dp,
                        color = if (state.askThinking) palette.accent.copy(alpha = 0.35f) else palette.divider,
                        shape = thinkShape,
                    )
                    .clickable(onClick = controller::toggleThinking)
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            )
            Box(
                Modifier
                    .padding(start = 6.dp)
                    .size(24.dp)
                    .clip(CircleShape)
                    .clickable(onClick = controller::closeOverlay),
                contentAlignment = Alignment.Center,
            ) {
                CloseIcon(palette.subtle, Modifier.size(13.dp))
            }
        }
        val pending = if (state.engine.raw.isEmpty()) "" else state.engine.preedit.ifBlank { state.engine.raw }
        val attached = state.askAttached
        if (attached != null) {
            Row(
                Modifier
                    .padding(top = 5.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(palette.board)
                    .clickable(onClick = controller::clearAttach)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    "附带：${attached.replace('\n', ' ').take(34)}",
                    color = palette.subtle,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                CloseIcon(palette.subtle, Modifier.size(11.dp))
            }
        }
        if (state.askAnswer.isBlank() && !state.busy) {
            Row(
                Modifier
                    .padding(top = 5.dp)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                defaultAskPresets.forEach { preset ->
                    val chipShape = RoundedCornerShape(8.dp)
                    Text(
                        preset.label,
                        color = palette.subtle,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(chipShape)
                            .background(palette.board.copy(alpha = 0.72f))
                            .border(0.6.dp, palette.divider, chipShape)
                            .clickable { controller.applyAskPreset(preset) }
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
        }
        val safeCursor = snapDraftCursor(state.askDraft, state.askCursor)
        val showCursor = rememberBlinkingCursorVisible(
            resetKey = Triple(state.askDraft, safeCursor, pending),
            active = !state.busy,
        )
        val draftScroll = rememberScrollState()
        LaunchedEffect(state.askDraft, safeCursor, pending) {
            if (state.askAnswer.isBlank()) {
                draftScroll.scrollTo(draftScroll.maxValue)
            }
        }
        Column(
            Modifier
                .padding(top = 6.dp)
                .fillMaxWidth()
                .heightIn(min = 34.dp, max = 104.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(palette.board.copy(alpha = 0.72f))
                .padding(horizontal = 10.dp, vertical = 7.dp)
                .verticalScroll(draftScroll),
        ) {
            if (state.askDraft.isEmpty() && pending.isEmpty()) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                    if (showCursor) {
                        Box(
                            Modifier
                                .size(width = 2.dp, height = 18.dp)
                                .clip(RoundedCornerShape(1.dp))
                                .background(palette.accent),
                        )
                    }
                    Text(
                        "输入问题，按回车发送…",
                        color = palette.subtle,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(start = 3.dp),
                    )
                }
            } else {
                val annotated = remember(state.askDraft, safeCursor, pending, palette.label, palette.accent) {
                    buildAnnotatedString {
                        withStyle(SpanStyle(color = palette.label)) {
                            append(state.askDraft.substring(0, safeCursor))
                        }
                        if (pending.isNotEmpty()) {
                            withStyle(
                                SpanStyle(
                                    color = palette.accent,
                                    textDecoration = TextDecoration.Underline,
                                ),
                            ) {
                                append(pending)
                            }
                        }
                        withStyle(SpanStyle(color = palette.label)) {
                            append(state.askDraft.substring(safeCursor))
                        }
                    }
                }
                val caretOffset = (safeCursor + pending.length).coerceIn(0, annotated.length)
                var layoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
                Text(
                    text = annotated,
                    fontSize = 14.5.sp,
                    lineHeight = 20.sp,
                    onTextLayout = { layoutResult = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .drawWithContent {
                            drawContent()
                            val layout = layoutResult
                            if (showCursor && layout != null) {
                                val rect = layout.getCursorRect(caretOffset)
                                val strokeW = 2.dp.toPx()
                                val inset = 1.dp.toPx()
                                val x = rect.left.coerceIn(strokeW * 0.5f, (size.width - strokeW * 0.5f).coerceAtLeast(strokeW * 0.5f))
                                val top = rect.top + inset
                                val bottom = (rect.bottom - inset).coerceAtLeast(top + 1f)
                                drawLine(
                                    color = palette.accent,
                                    start = Offset(x, top),
                                    end = Offset(x, bottom),
                                    strokeWidth = strokeW,
                                    cap = StrokeCap.Round,
                                )
                            }
                        }
                        .pointerInput(state.askDraft, pending) {
                            detectTapGestures { offset ->
                                if (pending.isEmpty()) {
                                    layoutResult?.getOffsetForPosition(offset)?.let(controller::setAskCursor)
                                }
                            }
                        },
                )
            }
            if (state.askReason.isNotBlank()) {
                Text(
                    state.askReason,
                    color = palette.subtle,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    modifier = Modifier.padding(top = 5.dp),
                )
            }
            if (state.askAnswer.isNotBlank()) {
                Text(
                    state.askAnswer,
                    color = palette.label,
                    fontSize = 14.5.sp,
                    lineHeight = 20.sp,
                    modifier = Modifier.padding(top = 5.dp),
                )
            }
        }
        state.note?.let {
            Text(it, color = palette.accent, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
        }
        Row(
            Modifier
                .padding(top = 8.dp)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val askPrimaryLabel = when {
                state.busy -> "生成中"
                state.askAnswer.isNotBlank() || state.note != null -> "重试"
                else -> "发送"
            }
            ActionText(askPrimaryLabel, palette, controller::sendAsk, primary = true)
            ActionText("粘贴", palette, controller::pasteIntoDraft)
            ActionText("插入", palette, controller::insertResult)
            ActionText("复制", palette, controller::copyResult)
            ActionText("关闭", palette, controller::closeOverlay)
        }
    }
}

@Composable
private fun NeedKeyPanel(state: UiState, palette: Palette, controller: KeyboardController) {
    Column(Modifier.sheet(palette)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            KeyIcon(palette.accent, Modifier.size(16.dp))
            Text(
                "DeepSeek 密钥",
                color = palette.label,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 6.dp),
            )
            Spacer(Modifier.weight(1f))
            Box(
                Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .clickable(onClick = controller::closeOverlay),
                contentAlignment = Alignment.Center,
            ) {
                CloseIcon(palette.subtle, Modifier.size(13.dp))
            }
        }
        val showKeyCursor = rememberBlinkingCursorVisible(resetKey = state.keyDraft, active = true)
        Box(
            Modifier
                .padding(top = 7.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(palette.board)
                .border(0.8.dp, palette.divider, RoundedCornerShape(10.dp))
                .padding(horizontal = 11.dp, vertical = 9.dp),
        ) {
            if (state.keyDraft.isBlank()) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                    if (showKeyCursor) {
                        Box(
                            Modifier
                                .size(width = 2.dp, height = 18.dp)
                                .clip(RoundedCornerShape(1.dp))
                                .background(palette.accent),
                        )
                    }
                    Text(
                        "用下方键盘输入或粘贴 sk-…",
                        color = palette.subtle,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(start = 3.dp),
                    )
                }
            } else {
                val masked = "•".repeat(state.keyDraft.length)
                var keyLayout by remember { mutableStateOf<TextLayoutResult?>(null) }
                Text(
                    masked,
                    color = palette.label,
                    fontSize = 14.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { keyLayout = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .drawWithContent {
                            drawContent()
                            val layout = keyLayout
                            if (showKeyCursor && layout != null) {
                                val rect = layout.getCursorRect(masked.length)
                                val strokeW = 2.dp.toPx()
                                val inset = 1.dp.toPx()
                                val x = rect.left.coerceIn(strokeW * 0.5f, (size.width - strokeW * 0.5f).coerceAtLeast(strokeW * 0.5f))
                                val top = rect.top + inset
                                val bottom = (rect.bottom - inset).coerceAtLeast(top + 1f)
                                drawLine(
                                    color = palette.accent,
                                    start = Offset(x, top),
                                    end = Offset(x, bottom),
                                    strokeWidth = strokeW,
                                    cap = StrokeCap.Round,
                                )
                            }
                        },
                )
            }
        }
        state.note?.let {
            Text(it, color = palette.accent, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
        }
        Row(
            Modifier.padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ActionText("保存", palette, controller::saveKey, primary = true)
            ActionText("粘贴", palette, controller::pasteIntoDraft)
            ActionText("关闭", palette, controller::closeOverlay)
        }
    }
}

@Composable
private fun ResultPanel(kind: ResultKind, state: UiState, palette: Palette, controller: KeyboardController) {
    if (kind == ResultKind.Translate) {
        TranslatePanel(state, palette, controller)
        return
    }
    Column(Modifier.sheet(palette)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PolishIcon(palette.accent, Modifier.size(16.dp))
            Text(
                "润色",
                color = palette.label,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 6.dp),
            )
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier.weight(1f),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    PolishTone.entries.forEach { tone ->
                        val on = state.polishTone == tone
                        val toneShape = RoundedCornerShape(9.dp)
                        Text(
                            tone.label,
                            color = if (on) palette.accent else palette.subtle,
                            fontSize = 12.sp,
                            fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            modifier = Modifier
                                .alpha(if (state.busy && !on) 0.5f else 1f)
                                .clip(toneShape)
                                .background(if (on) palette.accentSoft else Color.Transparent)
                                .border(
                                    width = 0.6.dp,
                                    color = if (on) palette.accent.copy(alpha = 0.38f) else palette.divider,
                                    shape = toneShape,
                                )
                                .clickable(enabled = !state.busy) { controller.polish(tone) }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        }
        if (state.resultSource.isNotBlank()) {
            Text(
                "原文：${state.resultSource.replace('\n', ' ')}",
                color = palette.subtle,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        when {
            state.polishCandidates.isNotEmpty() -> Column(
                Modifier
                    .padding(top = 6.dp)
                    .heightIn(max = 132.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                state.polishCandidates.forEachIndexed { index, candidate ->
                    val on = index == state.polishSelected
                    val cardShape = RoundedCornerShape(10.dp)
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(cardShape)
                            .background(if (on) palette.key else palette.board.copy(alpha = 0.68f))
                            .border(
                                width = if (on) 1.dp else 0.6.dp,
                                color = if (on) palette.accent.copy(alpha = 0.55f) else palette.divider,
                                shape = cardShape,
                            )
                            .clickable { controller.selectPolishCandidate(index) }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                candidate.tag,
                                color = palette.accent,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(palette.accentSoft)
                                    .padding(horizontal = 6.dp, vertical = 1.5.dp),
                            )
                            if (on) {
                                Spacer(Modifier.weight(1f))
                                CheckIcon(palette.accent, Modifier.size(13.dp))
                            }
                        }
                        Text(
                            candidate.text,
                            color = palette.label,
                            fontSize = 14.5.sp,
                            lineHeight = 20.sp,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
            state.busy -> Box(
                Modifier
                    .padding(top = 6.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(palette.board.copy(alpha = 0.68f))
                    .padding(horizontal = 10.dp, vertical = 10.dp),
            ) {
                Text("正在识别语境并润色…", color = palette.subtle, fontSize = 14.5.sp)
            }
            else -> state.note?.let {
                Text(it, color = palette.subtle, fontSize = 14.sp, modifier = Modifier.padding(vertical = 8.dp))
            }
        }
        if (state.polishCandidates.isNotEmpty()) {
            state.note?.let {
                Text(it, color = palette.accent, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
            }
        }
        Row(
            Modifier
                .padding(top = 8.dp)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ActionText("替换", palette, controller::replaceResult, primary = true)
            ActionText("插入", palette, controller::insertResult)
            ActionText("复制", palette, controller::copyResult)
            ActionText("重试", palette, controller::retryPolish, enabled = !state.busy)
            ActionText("关闭", palette, controller::closeOverlay)
        }
    }
}

@Composable
private fun TranslatePanel(state: UiState, palette: Palette, controller: KeyboardController) {
    Column(Modifier.sheet(palette)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TranslateIcon(palette.accent, Modifier.size(16.dp))
            Text(
                "翻译",
                color = palette.label,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 6.dp),
            )
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier.weight(1f),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    TranslateTarget.entries.forEach { target ->
                        val on = state.translateTarget == target
                        val targetShape = RoundedCornerShape(9.dp)
                        Text(
                            target.label,
                            color = if (on) palette.accent else palette.subtle,
                            fontSize = 12.sp,
                            fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            modifier = Modifier
                                .alpha(if (state.busy && !on) 0.5f else 1f)
                                .clip(targetShape)
                                .background(if (on) palette.accentSoft else Color.Transparent)
                                .border(
                                    width = 0.6.dp,
                                    color = if (on) palette.accent.copy(alpha = 0.38f) else palette.divider,
                                    shape = targetShape,
                                )
                                .clickable(enabled = !state.busy) { controller.translate(target) }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }
            Box(
                Modifier
                    .padding(start = 4.dp)
                    .size(24.dp)
                    .clip(CircleShape)
                    .clickable(onClick = controller::closeOverlay),
                contentAlignment = Alignment.Center,
            ) {
                CloseIcon(palette.subtle, Modifier.size(13.dp))
            }
        }
        if (state.resultSource.isNotBlank()) {
            Text(
                "原文：${state.resultSource.replace('\n', ' ')}",
                color = palette.subtle,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 3.dp),
            )
        }
        Box(
            Modifier
                .padding(top = 6.dp)
                .fillMaxWidth()
                .heightIn(min = 36.dp, max = 88.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(palette.board.copy(alpha = 0.72f))
                .padding(horizontal = 10.dp, vertical = 8.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            Text(
                when {
                    state.resultText.isNotBlank() -> state.resultText
                    state.busy -> "正在生成…"
                    else -> state.note ?: ""
                },
                color = if (state.resultText.isNotBlank()) palette.label else palette.subtle,
                fontSize = 15.sp,
                lineHeight = 21.sp,
            )
        }
        if (state.resultText.isNotBlank()) {
            state.note?.let {
                Text(it, color = palette.accent, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
            }
        }
        Row(
            Modifier
                .padding(top = 8.dp)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ActionText("替换", palette, controller::replaceResult, primary = true)
            ActionText("插入", palette, controller::insertResult)
            ActionText("复制", palette, controller::copyResult)
            ActionText("重试", palette, controller::retryTranslate, enabled = !state.busy)
            ActionText("关闭", palette, controller::closeOverlay)
        }
    }
}

private fun Modifier.sheet(palette: Palette): Modifier = this
    .fillMaxWidth()
    .padding(horizontal = 8.dp, vertical = 4.dp)
    .clip(RoundedCornerShape(16.dp))
    .background(palette.sheet)
    .border(0.8.dp, palette.divider, RoundedCornerShape(16.dp))
    .padding(horizontal = 13.dp, vertical = 10.dp)

@Composable
private fun ActionText(
    label: String,
    palette: Palette,
    onClick: () -> Unit,
    primary: Boolean = label == "替换" || label == "发送" || label.startsWith("生成中") || label.startsWith("保存"),
    enabled: Boolean = true,
) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        Modifier
            .alpha(if (enabled) 1f else 0.5f)
            .clip(shape)
            .background(if (primary) palette.accent else palette.key)
            .then(if (primary) Modifier else Modifier.border(0.6.dp, palette.keyBorder, shape))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (primary) palette.onAccent else palette.label,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}
