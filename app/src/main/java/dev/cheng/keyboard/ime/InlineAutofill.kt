package dev.cheng.keyboard.ime

import android.content.Context
import android.graphics.Color
import android.os.Build
import android.util.Size
import android.view.inputmethod.InlineSuggestionsRequest
import android.widget.inline.InlinePresentationSpec
import androidx.annotation.RequiresApi
import androidx.autofill.inline.UiVersions
import androidx.autofill.inline.common.ImageViewStyle
import androidx.autofill.inline.common.TextViewStyle
import androidx.autofill.inline.common.ViewStyle
import androidx.autofill.inline.v1.InlineSuggestionUi
import kotlin.math.roundToInt

@RequiresApi(Build.VERSION_CODES.R)
internal fun buildInlineSuggestionsRequest(
    context: Context,
    dark: Boolean,
    maxCount: Int = 6,
): InlineSuggestionsRequest {
    val density = context.resources.displayMetrics.density
    fun dp(value: Int): Int = (value * density).roundToInt().coerceAtLeast(1)

    val chipBg = if (dark) Color.parseColor("#2B2F3B") else Color.parseColor("#FFFFFF")
    val textColor = if (dark) Color.parseColor("#F2F4F8") else Color.parseColor("#161922")
    val subtleColor = if (dark) Color.parseColor("#96A0B5") else Color.parseColor("#5D6679")

    val style = InlineSuggestionUi.newStyleBuilder()
        .setSingleIconChipStyle(
            ViewStyle.Builder()
                .setBackgroundColor(chipBg)
                .setPadding(dp(6), dp(2), dp(6), dp(2))
                .build(),
        )
        .setChipStyle(
            ViewStyle.Builder()
                .setBackgroundColor(chipBg)
                .setPadding(dp(10), dp(4), dp(10), dp(4))
                .build(),
        )
        .setStartIconStyle(ImageViewStyle.Builder().setLayoutMargin(0, 0, dp(4), 0).build())
        .setTitleStyle(
            TextViewStyle.Builder()
                .setTextColor(textColor)
                .setTextSize(13f)
                .build(),
        )
        .setSubtitleStyle(
            TextViewStyle.Builder()
                .setTextColor(subtleColor)
                .setTextSize(11f)
                .build(),
        )
        .setEndIconStyle(ImageViewStyle.Builder().setLayoutMargin(dp(4), 0, 0, 0).build())
        .build()

    val stylesBundle = UiVersions.newStylesBuilder()
        .addStyle(style)
        .build()

    val minSize = Size(dp(64), dp(34))
    val maxSize = Size(dp(220), dp(38))
    val specs = List(maxCount) {
        InlinePresentationSpec.Builder(minSize, maxSize)
            .setStyle(stylesBundle)
            .build()
    }
    return InlineSuggestionsRequest.Builder(specs)
        .setMaxSuggestionCount(maxCount)
        .build()
}
