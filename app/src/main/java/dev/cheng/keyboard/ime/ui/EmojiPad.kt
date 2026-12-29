package dev.cheng.keyboard.ime.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import dev.cheng.keyboard.ime.KeyboardController
import dev.cheng.keyboard.ime.UiState
import dev.cheng.keyboard.ime.emoji.emojiCategories
import dev.cheng.keyboard.ime.gesture.BackspaceHint

@Composable
internal fun EmojiPad(
    state: UiState,
    palette: Palette,
    controller: KeyboardController,
    keyHeight: Dp,
) {
    val activeCategoryIndex = state.emojiIndex.coerceIn(0, emojiCategories.lastIndex)
    val category = emojiCategories[activeCategoryIndex]
    val emojis = if (state.emojiRecent) state.recentEmojis else category.emojis
    val stripShape = RoundedCornerShape(11.dp)
    val gridState = rememberLazyGridState()

    LaunchedEffect(activeCategoryIndex, state.emojiRecent) {
        gridState.scrollToItem(0)
    }

    Column(
        Modifier
            .fillMaxWidth()
            .height(keyHeight * 4 + 30.dp)
            .padding(horizontal = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(34.dp)
                .clip(stripShape)
                .background(palette.sheet)
                .border(0.6.dp, palette.divider, stripShape)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 4.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            EmojiCategoryPill(
                label = "最近",
                selected = state.emojiRecent,
                palette = palette,
                onClick = controller::selectRecentEmojis,
            )
            emojiCategories.forEachIndexed { index, item ->
                val selected = !state.emojiRecent && activeCategoryIndex == index
                EmojiCategoryPill(
                    label = if (selected) "${item.icon} ${item.name}" else item.icon,
                    selected = selected,
                    contentDesc = item.name,
                    palette = palette,
                    onClick = { controller.selectEmojiCategory(index) },
                )
            }
        }

        if (emojis.isEmpty()) {
            val emptyShape = RoundedCornerShape(11.dp)
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(emptyShape)
                    .background(palette.sheet)
                    .border(0.6.dp, palette.divider, emptyShape),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    StackIcon(palette.subtle, Modifier.size(22.dp))
                    Text("还没有用过的表情", color = palette.subtle, fontSize = 13.5.sp)
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(7),
                state = gridState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                items(emojis, key = { it }) { emoji ->
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(42.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { controller.insertEmoji(emoji) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            emoji,
                            fontSize = 24.sp,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }

        Row(
            Modifier.fillMaxWidth().height(keyHeight),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            EmojiActionKey(
                label = "返回",
                palette = palette,
                modifier = Modifier.weight(1.45f),
                onClick = controller::closeSymbols,
            )
            EmojiActionKey(
                label = "符号",
                palette = palette,
                modifier = Modifier.weight(1.45f),
                onClick = controller::openSymbolPage,
            )
            EmojiSpaceKey(
                palette = palette,
                modifier = Modifier.weight(3.8f),
                onClick = controller::spaceFromSymbols,
            )
            Box(Modifier.weight(1.55f).fillMaxHeight()) {
                SymbolDeleteButton(
                    palette = palette,
                    modifier = Modifier.fillMaxSize(),
                    controller = controller,
                )
                val hint by remember(controller) { derivedStateOf { controller.touchState.backspaceHint } }
                if (hint != BackspaceHint.None) {
                    BackspaceHintPill(
                        hint = hint,
                        palette = palette,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .offset(y = (-32).dp)
                            .size(width = 96.dp, height = 28.dp)
                            .zIndex(2f),
                    )
                }
            }
        }
    }
}

@Composable
private fun EmojiCategoryPill(
    label: String,
    selected: Boolean,
    palette: Palette,
    contentDesc: String = label,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(8.dp)
    Box(
        Modifier
            .fillMaxHeight()
            .clip(shape)
            .background(if (selected) palette.accentSoft else Color.Transparent)
            .border(
                width = if (selected) 0.6.dp else 0.dp,
                color = if (selected) palette.accent.copy(alpha = 0.45f) else Color.Transparent,
                shape = shape,
            )
            .semantics {
                contentDescription = contentDesc
                role = Role.Button
            }
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (selected) palette.accent else palette.label,
            fontSize = if (label.length <= 2) 15.sp else 12.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
private fun EmojiActionKey(
    label: String,
    palette: Palette,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(8.5.dp)
    Box(
        modifier
            .fillMaxHeight()
            .clip(shape)
            .background(palette.keyShadow)
            .padding(bottom = 1.dp)
            .clip(shape)
            .background(palette.funcKey)
            .border(0.5.dp, palette.keyBorder, shape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = palette.label,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
private fun EmojiSpaceKey(
    palette: Palette,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(8.5.dp)
    Box(
        modifier
            .fillMaxHeight()
            .clip(shape)
            .background(palette.keyShadow)
            .padding(bottom = 1.dp)
            .clip(shape)
            .background(palette.key)
            .border(0.5.dp, palette.keyBorder, shape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "空格",
            color = palette.subtle,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 4.dp)
                .width(24.dp)
                .height(2.dp)
                .clip(CircleShape)
                .background(palette.divider),
        )
    }
}
