package dev.cheng.keyboard.ime.ui

import android.content.Context
import android.os.Build
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.ui.graphics.Color
import dev.cheng.keyboard.model.ThemeStyle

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
    val keyTopHighlight: Color,
    val divider: Color,
    val borderless: Boolean = false,
)

private val ClassicDarkPalette = Palette(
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
    keyShadow = Color(0x5206080D),
    keyBorder = Color(0x14FFFFFF),
    keyTopHighlight = Color(0x1EFFFFFF),
    divider = Color(0x1FFFFFFF),
)

private val ClassicLightPalette = Palette(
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
    keyShadow = Color(0x20141A29),
    keyBorder = Color(0x10141A29),
    keyTopHighlight = Color(0x99FFFFFF),
    divider = Color(0x17182030),
)

private val OledDarkPalette = Palette(
    board = Color(0xFF000000),
    key = Color(0xFF16181F),
    funcKey = Color(0xFF0E1015),
    pressed = Color(0xFF252A36),
    funcPressed = Color(0xFF1D222D),
    label = Color(0xFFF4F6FA),
    hint = Color(0xFF707A91),
    accent = Color(0xFF5B9BFF),
    accentPressed = Color(0xFF3F80EB),
    accentSoft = Color(0x2E5B9BFF),
    onAccent = Color(0xFFFFFFFF),
    icon = Color(0xFFE6EAF2),
    subtle = Color(0xFF8D96AA),
    sheet = Color(0xFF0F1117),
    sheetElevated = Color(0xFF1D212C),
    keyShadow = Color(0x33000000),
    keyBorder = Color(0x1CFFFFFF),
    keyTopHighlight = Color(0x18FFFFFF),
    divider = Color(0x22FFFFFF),
)

private val OledLightPalette = Palette(
    board = Color(0xFFF2F4F8),
    key = Color(0xFFFFFFFF),
    funcKey = Color(0xFFE1E5ED),
    pressed = Color(0xFFD2D8E4),
    funcPressed = Color(0xFFC6CDD9),
    label = Color(0xFF0D1017),
    hint = Color(0xFF778196),
    accent = Color(0xFF1D5CD6),
    accentPressed = Color(0xFF1549B0),
    accentSoft = Color(0x1E1D5CD6),
    onAccent = Color(0xFFFFFFFF),
    icon = Color(0xFF181D29),
    subtle = Color(0xFF525B6E),
    sheet = Color(0xFFFAFBFD),
    sheetElevated = Color(0xFFFFFFFF),
    keyShadow = Color(0x24101522),
    keyBorder = Color(0x14101522),
    keyTopHighlight = Color(0xB3FFFFFF),
    divider = Color(0x1A101522),
)

private val WarmPaperDarkPalette = Palette(
    board = Color(0xFF181512),
    key = Color(0xFF2A2520),
    funcKey = Color(0xFF211D19),
    pressed = Color(0xFF3E372F),
    funcPressed = Color(0xFF332C25),
    label = Color(0xFFF4EFE8),
    hint = Color(0xFF9C9082),
    accent = Color(0xFFE07A52),
    accentPressed = Color(0xFFCC6840),
    accentSoft = Color(0x2CE07A52),
    onAccent = Color(0xFFFFFFFF),
    icon = Color(0xFFE6DDD2),
    subtle = Color(0xFFAD9F8E),
    sheet = Color(0xFF221E1A),
    sheetElevated = Color(0xFF342E28),
    keyShadow = Color(0x52080604),
    keyBorder = Color(0x14FFF3E6),
    keyTopHighlight = Color(0x1AFFF3E6),
    divider = Color(0x1EFFF3E6),
)

private val WarmPaperLightPalette = Palette(
    board = Color(0xFFEFE9DF),
    key = Color(0xFFFFFDF8),
    funcKey = Color(0xFFE2D9CB),
    pressed = Color(0xFFD5CABC),
    funcPressed = Color(0xFFC8BCAB),
    label = Color(0xFF2A241E),
    hint = Color(0xFF8C8072),
    accent = Color(0xFFC85A32),
    accentPressed = Color(0xFFB04B27),
    accentSoft = Color(0x1FC85A32),
    onAccent = Color(0xFFFFFFFF),
    icon = Color(0xFF383028),
    subtle = Color(0xFF6B5F52),
    sheet = Color(0xFFF7F3EC),
    sheetElevated = Color(0xFFFFFDF8),
    keyShadow = Color(0x1E302416),
    keyBorder = Color(0x12302416),
    keyTopHighlight = Color(0xA6FFFFFF),
    divider = Color(0x1A302416),
)

private val BorderlessDarkPalette = Palette(
    board = Color(0xFF12141B),
    key = Color.Transparent,
    funcKey = Color.Transparent,
    pressed = Color(0x2EFFFFFF),
    funcPressed = Color(0x22FFFFFF),
    label = Color(0xFFF2F4F8),
    hint = Color(0xFF7D869C),
    accent = Color(0xFF4D8DF7),
    accentPressed = Color(0xFF3B78DF),
    accentSoft = Color(0x2E4D8DF7),
    onAccent = Color(0xFFFFFFFF),
    icon = Color(0xFFE1E6F0),
    subtle = Color(0xFF8F99AF),
    sheet = Color(0xFF1C1F2A),
    sheetElevated = Color(0xFF2B3040),
    keyShadow = Color.Transparent,
    keyBorder = Color.Transparent,
    keyTopHighlight = Color.Transparent,
    divider = Color(0x1AFFFFFF),
    borderless = true,
)

private val BorderlessLightPalette = Palette(
    board = Color(0xFFF3F5F9),
    key = Color.Transparent,
    funcKey = Color.Transparent,
    pressed = Color(0x1A182030),
    funcPressed = Color(0x14182030),
    label = Color(0xFF161A24),
    hint = Color(0xFF858FA3),
    accent = Color(0xFF2B6DE8),
    accentPressed = Color(0xFF1F58C6),
    accentSoft = Color(0x1E2B6DE8),
    onAccent = Color(0xFFFFFFFF),
    icon = Color(0xFF232837),
    subtle = Color(0xFF626C80),
    sheet = Color(0xFFFFFFFF),
    sheetElevated = Color(0xFFFFFFFF),
    keyShadow = Color.Transparent,
    keyBorder = Color.Transparent,
    keyTopHighlight = Color.Transparent,
    divider = Color(0x14182030),
    borderless = true,
)

internal fun resolvePalette(context: Context, dark: Boolean, style: ThemeStyle): Palette = when (style) {
    ThemeStyle.Classic -> if (dark) ClassicDarkPalette else ClassicLightPalette
    ThemeStyle.Oled -> if (dark) OledDarkPalette else OledLightPalette
    ThemeStyle.WarmPaper -> if (dark) WarmPaperDarkPalette else WarmPaperLightPalette
    ThemeStyle.Borderless -> if (dark) BorderlessDarkPalette else BorderlessLightPalette
    ThemeStyle.Dynamic -> resolveDynamicPalette(context, dark)
}

private fun resolveDynamicPalette(context: Context, dark: Boolean): Palette {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
        return if (dark) ClassicDarkPalette else ClassicLightPalette
    }
    val scheme = if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    val board = scheme.surfaceContainerLow
    val key = if (dark) scheme.surfaceContainerHighest else scheme.surfaceContainerLowest
    val funcKey = if (dark) scheme.surfaceContainer else scheme.surfaceContainerHigh
    return Palette(
        board = board,
        key = key,
        funcKey = funcKey,
        pressed = if (dark) scheme.onSurface.copy(alpha = 0.20f) else scheme.outlineVariant,
        funcPressed = if (dark) scheme.onSurface.copy(alpha = 0.16f) else scheme.outline.copy(alpha = 0.28f),
        label = scheme.onSurface,
        hint = scheme.onSurfaceVariant.copy(alpha = 0.80f),
        accent = scheme.primary,
        accentPressed = scheme.primary.copy(alpha = 0.86f),
        accentSoft = scheme.primary.copy(alpha = if (dark) 0.22f else 0.14f),
        onAccent = scheme.onPrimary,
        icon = scheme.onSurface,
        subtle = scheme.onSurfaceVariant,
        sheet = scheme.surfaceContainer,
        sheetElevated = scheme.surfaceContainerHighest,
        keyShadow = if (dark) Color(0x4D000000) else Color(0x1C000000),
        keyBorder = scheme.outlineVariant.copy(alpha = if (dark) 0.45f else 0.55f),
        keyTopHighlight = if (dark) Color(0x1AFFFFFF) else Color(0x99FFFFFF),
        divider = scheme.outlineVariant.copy(alpha = 0.65f),
    )
}
