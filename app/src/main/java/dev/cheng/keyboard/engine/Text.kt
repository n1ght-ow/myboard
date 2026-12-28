package dev.cheng.keyboard.engine

import dev.cheng.keyboard.model.ShiftState

data class SmartCommit(
    val deleteBefore: Int = 0,
    val text: String,
    val cursorOffsetBack: Int = 0,
)

private val pairedSymbols = setOf(
    "（）", "《》", "【】", "「」", "『』", "“”", "‘’", "()", "[]", "{}",
)

private const val MAX_WRAP_SELECTION_UNITS = 2000

fun isPairedSymbol(text: String): Boolean = text.length == 2 && text in pairedSymbols

fun wrapSelectedWithPair(selected: String, pair: String): String? {
    if (!isPairedSymbol(pair)) return null
    if (selected.isEmpty() || selected.length > MAX_WRAP_SELECTION_UNITS) return null
    if (hasUnpairedSurrogateInText(selected)) return null
    return "${pair[0]}$selected${pair[1]}"
}

private fun hasUnpairedSurrogateInText(text: String): Boolean {
    var index = 0
    while (index < text.length) {
        val ch = text[index]
        if (ch.isHighSurrogate()) {
            if (index + 1 >= text.length || !text[index + 1].isLowSurrogate()) return true
            index += 2
        } else if (ch.isLowSurrogate()) {
            return true
        } else {
            index++
        }
    }
    return false
}

fun resolveSmartCommit(before: String, text: String, composing: Boolean): SmartCommit {
    if (!composing && text.isNotEmpty() && text[0] in '0'..'9') {
        if (before.length >= 2 && before[before.length - 2] in '0'..'9') {
            when (before.last()) {
                '。' -> return SmartCommit(deleteBefore = 1, text = ".$text")
                '：' -> return SmartCommit(deleteBefore = 1, text = ":$text")
            }
        }
    }
    if (!composing) {
        if (text == "“") {
            val line = before.substringAfterLast('\n')
            if (line.lastIndexOf('“') > line.lastIndexOf('”')) {
                return SmartCommit(text = "”")
            }
        } else if (text == "‘") {
            val line = before.substringAfterLast('\n')
            if (line.lastIndexOf('‘') > line.lastIndexOf('’')) {
                return SmartCommit(text = "’")
            }
        } else if (text in pairedSymbols && text.length == 2) {
            return SmartCommit(text = text, cursorOffsetBack = 1)
        }
    }
    return SmartCommit(text = text)
}

fun extractTrailingCjk(text: String, maxChars: Int = 4): String {
    if (text.isEmpty() || maxChars <= 0) return ""
    val buf = StringBuilder()
    var idx = text.length - 1
    while (idx >= 0 && buf.length < maxChars) {
        val ch = text[idx]
        if (isCjkChar(ch)) {
            buf.append(ch)
            idx--
        } else {
            break
        }
    }
    return buf.reverse().toString()
}

fun isCjkChar(ch: Char): Boolean = ch.code in 0x4E00..0x9FFF || ch.code in 0x3400..0x4DBF

fun applyCase(suggestion: String, typed: String): String {
    if (suggestion.equals("i", ignoreCase = true)) return "I"
    if (suggestion.length >= 3 && suggestion.startsWith("i'", ignoreCase = true)) {
        return if (typed.length > 1 && typed.all { !it.isLetter() || it.isUpperCase() }) {
            suggestion.uppercase()
        } else {
            "I'" + suggestion.substring(2)
        }
    }
    if (
        typed.equals(suggestion, ignoreCase = true) &&
        typed.any { it.isLowerCase() } &&
        typed.drop(1).any { it.isUpperCase() }
    ) {
        return typed
    }
    if (typed.length > 1 && typed.all { !it.isLetter() || it.isUpperCase() } && typed.any { it.isUpperCase() }) {
        return suggestion.uppercase()
    }
    if (typed.firstOrNull()?.isUpperCase() == true) {
        return suggestion.replaceFirstChar { char ->
            if (char.isLowerCase()) char.uppercaseChar() else char
        }
    }
    return suggestion
}

fun previousWordUnits(before: String): Int {
    if (before.isEmpty()) return 0
    var index = before.length
    while (index > 0 && before[index - 1].isWhitespace()) index--
    while (index > 0 && !before[index - 1].isWhitespace()) index--
    if (index > 0 && before[index - 1].isWhitespace()) index--
    return before.length - index
}

data class AskDraftState(val text: String, val cursor: Int = text.length)

fun snapDraftCursor(text: String, offset: Int): Int {
    val clamped = offset.coerceIn(0, text.length)
    if (text.isEmpty() || clamped == 0 || clamped == text.length) return clamped
    val matcher = DRAFT_GRAPHEME_CLUSTER.toPattern().matcher(text)
    while (matcher.find()) {
        val start = matcher.start()
        val end = matcher.end()
        if (clamped == start || clamped == end) return clamped
        if (clamped in (start + 1) until end) {
            return if (clamped - start <= end - clamped) start else end
        }
    }
    return clamped
}

fun moveDraftCursor(text: String, cursor: Int, delta: Int): Int {
    val safe = snapDraftCursor(text, cursor)
    if (text.isEmpty() || delta == 0) return safe
    val boundaries = ArrayList<Int>()
    boundaries += 0
    val matcher = DRAFT_GRAPHEME_CLUSTER.toPattern().matcher(text)
    while (matcher.find()) {
        boundaries += matcher.end()
    }
    if (boundaries.last() != text.length) boundaries += text.length
    val currentIndex = boundaries.indexOf(safe).takeIf { it >= 0 } ?: boundaries.lastIndex
    val nextIndex = (currentIndex + delta).coerceIn(0, boundaries.lastIndex)
    return boundaries[nextIndex]
}

fun editAskDraft(state: AskDraftState, cmds: List<Cmd>): AskDraftState {
    var text = state.text
    var cursor = snapDraftCursor(text, state.cursor)
    for (cmd in cmds) {
        when (cmd) {
            is Cmd.Commit -> {
                val insert = cmd.text.replace("\n", "")
                if (insert.isNotEmpty()) {
                    text = text.substring(0, cursor) + insert + text.substring(cursor)
                    cursor += insert.length
                }
            }
            Cmd.DeleteOne -> {
                val head = dropLastGrapheme(text.substring(0, cursor))
                text = head + text.substring(cursor)
                cursor = head.length
            }
            is Cmd.DeleteCount -> {
                if (cmd.count > 0) {
                    val remove = cmd.count.coerceAtMost(cursor)
                    val newCursor = cursor - remove
                    text = text.substring(0, newCursor) + text.substring(cursor)
                    cursor = snapDraftCursor(text, newCursor)
                }
            }
            Cmd.DeleteWord -> {
                val head = text.substring(0, cursor)
                val count = previousWordUnits(head)
                if (count > 0) {
                    val nextHead = head.dropLast(count)
                    text = nextHead + text.substring(cursor)
                    cursor = nextHead.length
                }
            }
            is Cmd.MoveCursor -> cursor = moveDraftCursor(text, cursor, cmd.delta)
            Cmd.ClearInput -> {
                text = ""
                cursor = 0
            }
            else -> Unit
        }
    }
    return AskDraftState(text, cursor)
}

fun applyAskDraft(draft: String, cmds: List<Cmd>): String =
    editAskDraft(AskDraftState(draft, draft.length), cmds).text

private val DRAFT_GRAPHEME_CLUSTER = Regex("\\X")

fun dropLastGrapheme(text: String): String {
    if (text.isEmpty()) return text
    // A suffix can start inside a combining cluster or lose the pairing of regional indicators.
    val matcher = DRAFT_GRAPHEME_CLUSTER.toPattern().matcher(text)
    while (matcher.find()) {
        if (matcher.end() == text.length) return text.substring(0, matcher.start())
    }
    return text
}

fun stripWrapped(text: String): String {
    var value = text.trim()
    val pairs = listOf("\"" to "\"", "“" to "”", "「" to "」")
    for ((open, close) in pairs) {
        if (value.length >= open.length + close.length && value.startsWith(open) && value.endsWith(close)) {
            value = value.substring(open.length, value.length - close.length).trim()
            break
        }
    }
    val prefixes = listOf("译文：", "翻译：", "润色：", "Translation:", "Polished:")
    for (prefix in prefixes) {
        if (value.startsWith(prefix)) value = value.removePrefix(prefix).trim()
    }
    return value
}
