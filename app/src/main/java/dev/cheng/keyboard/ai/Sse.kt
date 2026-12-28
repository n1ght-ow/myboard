package dev.cheng.keyboard.ai

data class SseDelta(
    val content: String? = null,
    val reasoning: String? = null,
    val done: Boolean = false,
)

fun parseSseLine(line: String): SseDelta? {
    val trimmed = line.trim()
    if (!trimmed.startsWith("data:")) return null
    val payload = trimmed.removePrefix("data:").trim()
    if (payload.isEmpty()) return null
    if (payload == "[DONE]") return SseDelta(done = true)
    return SseDelta(
        content = jsonString(payload, "content"),
        reasoning = jsonString(payload, "reasoning_content"),
    )
}

internal fun jsonString(json: String, field: String): String? {
    var cursor = 0
    while (cursor < json.length) {
        if (json[cursor] != '"') {
            cursor++
            continue
        }
        val tokenEnd = jsonStringEnd(json, cursor)
        if (tokenEnd < 0) return null
        var colon = tokenEnd + 1
        while (colon < json.length && json[colon].isWhitespace()) colon++
        if (colon >= json.length || json[colon] != ':') {
            cursor = tokenEnd + 1
            continue
        }
        if (json.substring(cursor + 1, tokenEnd) != field) {
            cursor = tokenEnd + 1
            continue
        }
        var valueStart = colon + 1
        while (valueStart < json.length && json[valueStart].isWhitespace()) valueStart++
        if (valueStart >= json.length) return null
        if (json.startsWith("null", valueStart)) return null
        if (json[valueStart] != '"') return null
        return jsonStringValue(json, valueStart)
    }
    return null
}

private fun jsonStringEnd(json: String, quote: Int): Int {
    var cursor = quote + 1
    while (cursor < json.length) {
        when (json[cursor]) {
            '\\' -> {
                if (cursor + 1 >= json.length) return -1
                cursor += if (json[cursor + 1] == 'u') {
                    if (cursor + 5 >= json.length) return -1
                    6
                } else {
                    2
                }
            }
            '"' -> return cursor
            else -> cursor++
        }
    }
    return -1
}

private fun jsonStringValue(json: String, quote: Int): String? {
    val out = StringBuilder()
    var cursor = quote + 1
    while (cursor < json.length) {
        val ch = json[cursor]
        if (ch == '"') return out.toString()
        if (ch != '\\') {
            out.append(ch)
            cursor++
            continue
        }
        if (cursor + 1 >= json.length) return null
        when (val escaped = json[cursor + 1]) {
            '"' -> out.append('"')
            '\\' -> out.append('\\')
            '/' -> out.append('/')
            'b' -> out.append('\b')
            'f' -> out.append('\u000C')
            'n' -> out.append('\n')
            'r' -> out.append('\r')
            't' -> out.append('\t')
            'u' -> {
                if (cursor + 5 >= json.length) return null
                val hex = json.substring(cursor + 2, cursor + 6)
                out.append(hex.toIntOrNull(16)?.toChar() ?: '?')
                cursor += 6
                continue
            }
            else -> out.append(escaped)
        }
        cursor += 2
    }
    return null
}

const val MODEL_FLASH = "deepseek-flash"
const val MODEL_PRO = "deepseek-v4-pro"

const val TRANSLATE_PROMPT =
    "你是翻译。判断用户文字主要是中文还是英文。中文就译成自然的英文，英文就译成自然的简体中文。只输出译文，不要引号，不要解释。保留换行、人名、数字和代码。"

enum class TranslateTarget(val label: String, val systemPrompt: String) {
    Auto("中英互译", TRANSLATE_PROMPT),
    English("英语", "你是翻译。将用户文字译成自然地道的英文。只输出译文，不要引号，不要解释。保留换行、人名、数字和代码。"),
    Chinese("中文", "你是翻译。将用户文字译成自然流畅的简体中文。只输出译文，不要引号，不要解释。保留换行、人名、数字和代码。"),
    Japanese("日语", "你是翻译。将用户文字译成自然地道的日语。只输出译文，不要引号，不要解释。保留换行、人名、数字和代码。"),
    Korean("韩语", "你是翻译。将用户文字译成自然地道的韩语。只输出译文，不要引号，不要解释。保留换行、人名、数字和代码。"),
    French("法语", "你是翻译。将用户文字译成自然地道的法语。只输出译文，不要引号，不要解释。保留换行、人名、数字和代码。"),
    German("德语", "你是翻译。将用户文字译成自然地道的德语。只输出译文，不要引号，不要解释。保留换行、人名、数字和代码。"),
}

data class AskPreset(val label: String, val prompt: String)

val defaultAskPresets: List<AskPreset> = listOf(
    AskPreset("总结要点", "请用简明要点总结核心内容"),
    AskPreset("改写邮件", "请改写成专业得体的邮件"),
    AskPreset("检查语病", "请检查错别字与语病，并给出修改后的完整版本"),
    AskPreset("更简洁", "请保留原意，把表达压缩得更简短清晰"),
    AskPreset("扩写细化", "请把内容补充得更完整、有条理"),
)

const val ASK_PROMPT = "你是写作和表达助手。回答简洁、可以直接使用。不要用多余的客套。"
