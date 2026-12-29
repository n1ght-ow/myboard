package dev.cheng.keyboard.ime.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.cheng.keyboard.engine.applyCase
import dev.cheng.keyboard.ime.KeyboardController
import dev.cheng.keyboard.ime.UiState
import dev.cheng.keyboard.ime.assist.TypingAssistKind
import dev.cheng.keyboard.ime.assist.TypingSuggestion
import dev.cheng.keyboard.model.Candidate
import dev.cheng.keyboard.model.Language
import dev.cheng.keyboard.model.ShiftState

private enum class CandidateFilter(val label: String) {
    All("全部"),
    One("单字"),
    Two("二字"),
    Long("三字+"),
}

@Composable
internal fun CandidateStrip(
    state: UiState,
    palette: Palette,
    controller: KeyboardController,
    typingSuggestionScrollKeyOf: (String, String, List<TypingSuggestion>) -> Any,
    typingSuggestionChip: @Composable (TypingSuggestion) -> Unit,
    startPad: Dp = 8.dp,
    endPad: Dp = 8.dp,
) {
    val raw = state.engine.raw
    val preedit = state.engine.preedit.ifBlank { raw }
    val rawCursor = state.engine.rawCursor
    val lastPartial = state.engine.partialSegments.lastOrNull()
        ?.takeIf { state.engine.partialText.endsWith(it.text) }
    val toolbarHeight = with(LocalDensity.current) {
        maxOf(ToolbarHeight, 14.sp.toDp() + 20.sp.toDp() + 10.dp)
    }
    Column(Modifier.fillMaxWidth().height(toolbarHeight).padding(start = startPad, end = endPad)) {
        if (preedit.isNotEmpty() || lastPartial != null) {
            Row(
                Modifier.fillMaxWidth().padding(start = 6.dp, top = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (lastPartial != null) {
                    Text(
                        "↩ ${lastPartial.text}",
                        color = palette.accent,
                        fontSize = 11.sp,
                        lineHeight = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(palette.accentSoft)
                            .semantics {
                                contentDescription = "撤回已选词${lastPartial.text}"
                                role = Role.Button
                            }
                            .clickable(onClick = controller::undoPartialSegment)
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
                if (preedit.isNotEmpty()) {
                    EditablePreeditText(
                        preedit = preedit,
                        rawCursor = rawCursor,
                        rawLength = raw.length,
                        palette = palette,
                        onTapOffset = { offset -> controller.setPreeditCursor(offset, preedit) },
                    )
                }
            }
        }
        val candidateScroll = rememberLazyListState()
        val suggestionScrollKey = if (state.typingSuggestions.isEmpty()) {
            null
        } else {
            typingSuggestionScrollKeyOf(state.engine.raw, state.engine.preedit, state.typingSuggestions)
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
                    typingSuggestionChip(suggestion)
                }
                val candidateOffset = if (primaryCandidateFirst) 1 else 0
                val count = state.engine.candidates.size - candidateOffset
                items(count) { offset ->
                    val index = offset + candidateOffset
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (offset > 0 && !(index == 1 && !state.engine.associating)) {
                            Box(
                                Modifier
                                    .padding(horizontal = 2.dp)
                                    .size(width = 0.7.dp, height = 14.dp)
                                    .background(palette.divider),
                            )
                        }
                        CandidateChip(state, palette, controller, index)
                    }
                }
            }
            if (state.engine.candidates.isNotEmpty()) {
                Box(
                    Modifier
                        .padding(start = 4.dp)
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(if (state.expanded) palette.accentSoft else palette.funcKey.copy(alpha = 0.7f))
                        .semantics {
                            contentDescription = if (state.expanded) "收起候选词" else "展开候选词"
                            role = Role.Button
                        }
                        .clickable(onClick = controller::toggleExpanded),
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
private fun EditablePreeditText(
    preedit: String,
    rawCursor: Int,
    rawLength: Int,
    palette: Palette,
    onTapOffset: (Int) -> Unit,
) {
    var layoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
    val showCursor = rawCursor in 0 until rawLength
    val visualCursor = if (showCursor) mapRawCursorToPreedit(preedit, rawCursor) else -1
    val annotated = remember(preedit, visualCursor, palette.accent) {
        buildAnnotatedString {
            if (visualCursor in 0..preedit.length) {
                append(preedit.substring(0, visualCursor))
                withStyle(SpanStyle(color = palette.accent, fontWeight = FontWeight.Bold)) {
                    append("|")
                }
                append(preedit.substring(visualCursor))
            } else {
                append(preedit)
            }
        }
    }
    Text(
        text = annotated,
        color = palette.accent,
        fontSize = 11.sp,
        lineHeight = 13.sp,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { layoutResult = it },
        modifier = Modifier
            .pointerInput(preedit, visualCursor) {
                detectTapGestures { offset ->
                    val layout = layoutResult ?: return@detectTapGestures
                    val hit = layout.getOffsetForPosition(offset)
                    val adjusted = if (visualCursor in 0..preedit.length && hit > visualCursor) hit - 1 else hit
                    onTapOffset(adjusted.coerceIn(0, preedit.length))
                }
            }
            .padding(horizontal = 2.dp),
    )
}

internal fun mapRawCursorToPreedit(preedit: String, rawCursor: Int): Int {
    if (rawCursor <= 0) return 0
    var seenLetters = 0
    for (i in preedit.indices) {
        val ch = preedit[i]
        if (ch != '\'') {
            if (seenLetters == rawCursor) return i
            seenLetters++
        }
    }
    return preedit.length
}

internal fun mapPreeditOffsetToRaw(preedit: String, preeditOffset: Int, raw: String): Int {
    val clamped = preeditOffset.coerceIn(0, preedit.length)
    var lettersBefore = 0
    for (i in 0 until clamped) {
        if (preedit[i] != '\'') lettersBefore++
    }
    if (lettersBefore <= 0) return 0
    var seen = 0
    for (i in raw.indices) {
        if (raw[i] != '\'') {
            if (seen == lettersBefore) return i
            seen++
        }
    }
    return raw.length
}

@Composable
internal fun CandidateChip(state: UiState, palette: Palette, controller: KeyboardController, index: Int) {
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
internal fun CandidateGrid(
    state: UiState,
    palette: Palette,
    controller: KeyboardController,
    keyHeight: Dp,
    panelHeight: Dp = keyHeight * 4 + 30.dp,
) {
    var filter by remember(state.engine.raw, state.engine.associating) { mutableStateOf(CandidateFilter.All) }
    var selectedSyllable by remember(state.engine.raw, state.engine.associating) { mutableStateOf<String?>(null) }

    val availableSyllables = remember(state.engine.candidates, state.engine.language) {
        if (state.engine.language != Language.Chinese || state.engine.associating) {
            emptyList()
        } else {
            state.engine.candidates
                .mapNotNull { it.syllables.substringBefore(' ').takeIf { s -> s.isNotEmpty() } }
                .distinct()
                .take(8)
        }
    }

    val showFilterBar = state.engine.language == Language.Chinese && state.engine.candidates.size >= 6
    val filteredIndices = remember(state.engine.candidates, filter, selectedSyllable) {
        state.engine.candidates.indices.filter { idx ->
            val cand = state.engine.candidates[idx]
            val sylOk = selectedSyllable == null || cand.syllables.substringBefore(' ') == selectedSyllable
            if (!sylOk) return@filter false
            val charLen = cand.text.codePointCount(0, cand.text.length)
            when (filter) {
                CandidateFilter.All -> true
                CandidateFilter.One -> charLen == 1
                CandidateFilter.Two -> charLen == 2
                CandidateFilter.Long -> charLen >= 3
            }
        }
    }
    val rows = remember(state, filteredIndices) { packCandidateRows(state, filteredIndices) }

    Column(
        Modifier
            .fillMaxWidth()
            .height(panelHeight)
            .padding(horizontal = 6.dp, vertical = 4.dp),
    ) {
        if (showFilterBar) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CandidateFilter.entries.forEach { option ->
                    val active = filter == option
                    FilterPill(option.label, active, palette) { filter = option }
                }
                if (availableSyllables.size >= 2) {
                    availableSyllables.forEach { syl ->
                        val active = selectedSyllable == syl
                        FilterPill(syl, active, palette) {
                            selectedSyllable = if (active) null else syl
                        }
                    }
                }
            }
        }
        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (rows.isEmpty()) {
                Box(Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center) {
                    Text("无匹配候选", color = palette.subtle, fontSize = 13.sp)
                }
            } else {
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
    }
}

@Composable
private fun FilterPill(label: String, active: Boolean, palette: Palette, onClick: () -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Text(
        label,
        color = if (active) palette.accent else palette.subtle,
        fontSize = 12.sp,
        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
        maxLines = 1,
        modifier = Modifier
            .clip(shape)
            .background(if (active) palette.accentSoft else palette.funcKey)
            .border(
                width = 0.6.dp,
                color = if (active) palette.accent.copy(alpha = 0.45f) else palette.divider,
                shape = shape,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 4.dp),
    )
}

internal data class PackedCandidate(val index: Int, val shown: String, val span: Int)

internal fun packCandidateRows(
    state: UiState,
    indices: List<Int> = state.engine.candidates.indices.toList(),
): List<List<PackedCandidate>> {
    val rows = ArrayList<List<PackedCandidate>>()
    var current = ArrayList<PackedCandidate>(4)
    var currentSpan = 0
    for (index in indices) {
        val candidate = state.engine.candidates.getOrNull(index) ?: continue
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

@OptIn(ExperimentalFoundationApi::class)
internal fun Modifier.candidateTap(onClick: () -> Unit, onLongClick: () -> Unit): Modifier =
    this.combinedClickable(onClick = onClick, onLongClick = onLongClick)

internal fun displayCandidateText(state: UiState, candidate: Candidate): String {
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
