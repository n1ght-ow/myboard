package dev.cheng.keyboard.ime.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.cheng.keyboard.data.ClipboardEntry
import dev.cheng.keyboard.data.MAX_RECENT_CLIPS
import dev.cheng.keyboard.data.clipboardDisplayEntries
import dev.cheng.keyboard.ime.KeyboardController
import dev.cheng.keyboard.ime.UiState
import dev.cheng.keyboard.model.OneHandMode

private val ClipboardStripHeight = 34.dp
private val ClipboardCardHeight = 58.dp
private val ClipboardMinimumPanelHeight = 140.dp
private val ClipboardDangerColor = Color(0xFFE05A5A)

private enum class ClipboardTab { All, Pinned }

@Composable
internal fun ClipboardPanel(
    state: UiState,
    palette: Palette,
    controller: KeyboardController,
    panelHeight: Dp = ClipboardMinimumPanelHeight,
) {
    val privateInput = state.engine.password || state.engine.noLearn
    val entries = if (privateInput) {
        emptyList()
    } else {
        clipboardDisplayEntries(state.clip, state.recentClips, state.pinnedClips, MAX_RECENT_CLIPS)
    }
    val pinnedCount = remember(entries) { entries.count { it.pinned } }

    var preview by remember(state.menu, state.engine.password, state.engine.noLearn) {
        mutableStateOf<String?>(null)
    }
    var activeTab by remember(state.menu, state.engine.password, state.engine.noLearn) {
        mutableStateOf(ClipboardTab.All)
    }

    LaunchedEffect(
        state.menu,
        state.engine.password,
        state.engine.noLearn,
        state.engine.page,
        state.overlay,
        state.engine.raw,
    ) {
        preview = null
    }
    LaunchedEffect(entries, preview) {
        if (preview != null && entries.none { it.text == preview }) preview = null
    }
    LaunchedEffect(pinnedCount) {
        if (pinnedCount == 0 && activeTab == ClipboardTab.Pinned) {
            activeTab = ClipboardTab.All
        }
    }

    val headerBg = if (palette.board == Color.Black) palette.key else palette.sheet
    val cardBg = if (palette.borderless) palette.sheet else palette.key
    val secondaryBtnBg = if (palette.borderless) palette.sheet else palette.funcKey

    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .height(panelHeight)
            .background(palette.board)
            .padding(horizontal = 4.dp),
    ) {
        val columns = if (maxWidth >= 520.dp) 3 else 2
        val selectedEntry = preview?.let { text -> entries.firstOrNull { it.text == text } }
        val visibleEntries = if (activeTab == ClipboardTab.Pinned) {
            entries.filter { it.pinned }
        } else {
            entries
        }
        Crossfade(
            targetState = selectedEntry,
            animationSpec = tween(durationMillis = 120, easing = FastOutSlowInEasing),
            label = "clipboardView",
        ) { detail ->
            if (detail == null) {
                ClipboardPrimaryView(
                    entries = visibleEntries,
                    totalCount = entries.size,
                    pinnedCount = pinnedCount,
                    activeTab = activeTab,
                    privateInput = privateInput,
                    canClearRecent = !privateInput && (state.recentClips.isNotEmpty() || state.clip != null),
                    oneHandMode = state.oneHandMode,
                    columns = columns,
                    palette = palette,
                    headerBg = headerBg,
                    cardBg = cardBg,
                    onSelectTab = { activeTab = it },
                    onClearRecent = controller::clearRecentClips,
                    onToggleOneHand = {
                        val next = when (state.oneHandMode) {
                            OneHandMode.Off -> OneHandMode.Right
                            OneHandMode.Right -> OneHandMode.Left
                            OneHandMode.Left -> OneHandMode.Off
                        }
                        controller.setOneHandMode(next)
                    },
                    onOpenSettings = controller::openSettings,
                    onPaste = controller::pasteText,
                    onPreview = { preview = it },
                )
            } else {
                ClipboardDetailView(
                    entry = detail,
                    palette = palette,
                    headerBg = headerBg,
                    cardBg = cardBg,
                    secondaryBtnBg = secondaryBtnBg,
                    onClose = { preview = null },
                    onPaste = { controller.pasteText(detail.text) },
                    onTogglePin = { controller.togglePinClip(detail.text) },
                    onDelete = {
                        controller.deleteClip(detail.text)
                        preview = null
                    },
                )
            }
        }
    }
}

@Composable
private fun ClipboardPrimaryView(
    entries: List<ClipboardEntry>,
    totalCount: Int,
    pinnedCount: Int,
    activeTab: ClipboardTab,
    privateInput: Boolean,
    canClearRecent: Boolean,
    oneHandMode: OneHandMode,
    columns: Int,
    palette: Palette,
    headerBg: Color,
    cardBg: Color,
    onSelectTab: (ClipboardTab) -> Unit,
    onClearRecent: () -> Unit,
    onToggleOneHand: () -> Unit,
    onOpenSettings: () -> Unit,
    onPaste: (String) -> Unit,
    onPreview: (String) -> Unit,
) {
    Column(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(ClipboardStripHeight)
                .clip(RoundedCornerShape(11.dp))
                .background(headerBg)
                .padding(horizontal = 4.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (privateInput) {
                    Row(
                        Modifier.padding(horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        LockIcon(palette.subtle, Modifier.size(13.dp), locked = true)
                        Text(
                            "隐私保护",
                            color = palette.subtle,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                        )
                    }
                } else {
                    ClipboardFilterPill(
                        label = if (totalCount > 0) "全部 $totalCount" else "全部",
                        selected = activeTab == ClipboardTab.All,
                        palette = palette,
                        onClick = { onSelectTab(ClipboardTab.All) },
                    )
                    if (pinnedCount > 0) {
                        ClipboardFilterPill(
                            label = "置顶 $pinnedCount",
                            selected = activeTab == ClipboardTab.Pinned,
                            palette = palette,
                            onClick = { onSelectTab(ClipboardTab.Pinned) },
                        )
                    }
                }
            }
            Row(
                Modifier.fillMaxHeight(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (canClearRecent) {
                    Box(
                        Modifier
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(8.dp))
                            .semantics {
                                contentDescription = "清空未置顶剪贴板"
                                role = Role.Button
                            }
                            .clickable(onClick = onClearRecent)
                            .padding(horizontal = 7.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "清空",
                            color = palette.accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                        )
                    }
                }
                val oneHandActive = oneHandMode != OneHandMode.Off
                val oneHandLabel = when (oneHandMode) {
                    OneHandMode.Off -> "单手"
                    OneHandMode.Left -> "左手"
                    OneHandMode.Right -> "右手"
                }
                Box(
                    Modifier
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (oneHandActive) palette.accentSoft else Color.Transparent)
                        .semantics {
                            contentDescription = "切换单手模式：$oneHandLabel"
                            role = Role.Button
                        }
                        .clickable(onClick = onToggleOneHand)
                        .padding(horizontal = 7.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        oneHandLabel,
                        color = if (oneHandActive) palette.accent else palette.subtle,
                        fontSize = 12.sp,
                        fontWeight = if (oneHandActive) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1,
                    )
                }
                Box(
                    Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .semantics {
                            contentDescription = "键盘设置"
                            role = Role.Button
                        }
                        .clickable(onClick = onOpenSettings),
                    contentAlignment = Alignment.Center,
                ) {
                    SettingsIcon(palette.subtle, Modifier.size(16.dp))
                }
            }
        }

        if (privateInput || entries.isEmpty()) {
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(headerBg),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (privateInput) {
                        LockIcon(palette.subtle, Modifier.size(20.dp), locked = true)
                    } else {
                        ClipboardIcon(palette.subtle, Modifier.size(20.dp))
                    }
                    Text(
                        if (privateInput) "当前输入不显示剪贴板" else "复制文字后，会显示在这里",
                        color = palette.subtle,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        if (privateInput) "密码与隐私输入场景自动隐藏" else "轻点粘贴 · 长按查看全文与管理",
                        color = palette.hint,
                        fontSize = 11.5.sp,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        } else {
            ClipboardGrid(
                entries = entries,
                palette = palette,
                cardBg = cardBg,
                columns = columns,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                onPaste = onPaste,
                onPreview = onPreview,
            )
        }
    }
}

@Composable
private fun ClipboardFilterPill(
    label: String,
    selected: Boolean,
    palette: Palette,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(8.dp)
    Box(
        Modifier
            .fillMaxHeight()
            .clip(shape)
            .background(if (selected) palette.accentSoft else Color.Transparent)
            .semantics {
                contentDescription = label
                role = Role.Button
                stateDescription = if (selected) "已选中" else "未选中"
            }
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (selected) palette.accent else palette.subtle,
            fontSize = 12.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ClipboardGrid(
    entries: List<ClipboardEntry>,
    palette: Palette,
    cardBg: Color,
    columns: Int,
    modifier: Modifier,
    onPaste: (String) -> Unit,
    onPreview: (String) -> Unit,
) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        modifier = modifier,
        contentPadding = PaddingValues(bottom = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items(entries, key = { "${if (it.pinned) "p" else "r"}:${it.text}" }) { entry ->
            val shape = RoundedCornerShape(12.dp)
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(ClipboardCardHeight)
                    .clip(shape)
                    .background(cardBg)
                    .combinedClickable(
                        onClick = { onPaste(entry.text) },
                        onLongClick = { onPreview(entry.text) },
                    )
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (entry.pinned) {
                    Box(
                        Modifier
                            .width(2.5.dp)
                            .height(26.dp)
                            .clip(CircleShape)
                            .background(palette.accent),
                    )
                }
                Text(
                    clipboardCardSummary(entry.text),
                    color = palette.label,
                    fontSize = 13.sp,
                    lineHeight = 17.5.sp,
                    fontWeight = FontWeight.Normal,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (entry.pinned) {
                    PinIcon(
                        color = palette.accent,
                        modifier = Modifier
                            .align(Alignment.Top)
                            .padding(top = 2.dp)
                            .size(12.dp),
                        pinned = true,
                    )
                }
            }
        }
    }
}

@Composable
private fun ClipboardDetailView(
    entry: ClipboardEntry,
    palette: Palette,
    headerBg: Color,
    cardBg: Color,
    secondaryBtnBg: Color,
    onClose: () -> Unit,
    onPaste: () -> Unit,
    onTogglePin: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(ClipboardStripHeight)
                .clip(RoundedCornerShape(11.dp))
                .background(headerBg)
                .padding(horizontal = 4.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                Modifier
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(8.dp))
                    .semantics {
                        contentDescription = "返回剪贴板列表"
                        role = Role.Button
                    }
                    .clickable(onClick = onClose)
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                BackIcon(palette.accent, Modifier.size(15.dp))
                Text(
                    "返回",
                    color = palette.accent,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
            Text(
                "${entry.text.length} 字",
                color = palette.subtle,
                fontSize = 11.5.sp,
                maxLines = 1,
            )
            if (entry.pinned) {
                Row(
                    Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(palette.accentSoft)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    PinIcon(palette.accent, Modifier.size(11.dp), pinned = true)
                    Text(
                        "已置顶",
                        color = palette.accent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            Box(
                Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .semantics {
                        contentDescription = "关闭完整内容"
                        role = Role.Button
                    }
                    .clickable(onClick = onClose),
                contentAlignment = Alignment.Center,
            ) {
                CloseIcon(palette.subtle, Modifier.size(14.dp))
            }
        }

        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(cardBg)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            SelectionContainer(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    entry.text,
                    color = palette.label,
                    fontSize = 13.5.sp,
                    lineHeight = 20.sp,
                )
            }
        }

        Row(
            Modifier
                .fillMaxWidth()
                .height(38.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(11.dp))
                    .background(if (entry.pinned) palette.accentSoft else secondaryBtnBg)
                    .semantics {
                        contentDescription = if (entry.pinned) "取消置顶" else "置顶"
                        role = Role.Button
                    }
                    .clickable(onClick = onTogglePin),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    PinIcon(
                        if (entry.pinned) palette.accent else palette.icon,
                        Modifier.size(15.dp),
                        pinned = entry.pinned,
                    )
                    Text(
                        if (entry.pinned) "取消置顶" else "置顶",
                        color = if (entry.pinned) palette.accent else palette.label,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }
            Box(
                Modifier
                    .weight(0.85f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(11.dp))
                    .background(secondaryBtnBg)
                    .semantics {
                        contentDescription = "删除"
                        role = Role.Button
                    }
                    .clickable(onClick = onDelete),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TrashIcon(ClipboardDangerColor, Modifier.size(15.dp))
                    Text(
                        "删除",
                        color = ClipboardDangerColor,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }
            Box(
                Modifier
                    .weight(1.3f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(11.dp))
                    .background(palette.accent)
                    .semantics {
                        contentDescription = "粘贴"
                        role = Role.Button
                    }
                    .clickable(onClick = onPaste),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "粘贴",
                    color = palette.onAccent,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }
    }
}

private fun clipboardCardSummary(text: String): String {
    val builder = StringBuilder(text.length)
    var pendingSpace = false
    for (char in text) {
        if (char.isWhitespace()) {
            pendingSpace = builder.isNotEmpty()
        } else {
            if (pendingSpace) builder.append(' ')
            builder.append(char)
            pendingSpace = false
        }
    }
    return builder.toString()
}
