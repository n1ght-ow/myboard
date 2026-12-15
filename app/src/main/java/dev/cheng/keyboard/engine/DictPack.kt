package dev.cheng.keyboard.engine

import dev.cheng.keyboard.model.LexRow

data class DictPack(
    val id: String,
    val name: String,
    val description: String,
    val version: Int,
    val source: String,
    val rows: List<LexRow>,
    val builtin: Boolean = false,
)

data class DictPackParseResult(
    val pack: DictPack? = null,
    val error: String? = null,
)

object DictPackCodec {
    const val MAX_ROWS = 5_000
    const val MAX_FREQ = 2_000_000
    const val DEFAULT_FREQ = 50_000
    const val MAX_TEXT_CODE_POINTS = 16
    const val MAX_FILE_CHARS = 512 * 1024

    fun sanitizeId(raw: String, fallback: String = "pack"): String {
        val cleaned = raw.trim().lowercase()
            .map { ch -> if (ch in 'a'..'z' || ch in '0'..'9' || ch == '_' || ch == '-') ch else '_' }
            .joinToString("")
            .trim('_')
            .take(32)
        if (cleaned.isNotEmpty()) return cleaned
        val fb = fallback.trim().lowercase()
            .map { ch -> if (ch in 'a'..'z' || ch in '0'..'9' || ch == '_' || ch == '-') ch else '_' }
            .joinToString("")
            .trim('_')
            .take(32)
        return fb.ifEmpty { "pack" }
    }

    fun userImportId(packId: String): String {
        val base = sanitizeId(packId.removePrefix("user_"))
        return "user_" + base.take(27)
    }

    fun parse(
        text: String,
        fallbackId: String,
        builtin: Boolean = false,
        validSyllables: Set<String>? = null,
        maxRows: Int = MAX_ROWS,
    ): DictPackParseResult {
        if (text.length > MAX_FILE_CHARS) {
            return DictPackParseResult(error = "词包文件过大（上限 ${MAX_FILE_CHARS / 1024} KB）")
        }
        val header = HashMap<String, String>()
        val rows = LinkedHashMap<String, LexRow>()
        var lineNo = 0
        for (rawLine in text.removePrefix("\uFEFF").lineSequence()) {
            lineNo++
            val line = rawLine.trimEnd('\r')
            if (line.isBlank()) continue
            if (line.startsWith("#")) {
                val body = line.removePrefix("#").trim()
                val eq = body.indexOf('=')
                if (eq > 0) {
                    header[body.substring(0, eq).trim().lowercase()] = body.substring(eq + 1).trim()
                }
                continue
            }
            val cells = line.split('\t')
            if (cells.size < 2) return DictPackParseResult(error = "第 $lineNo 行缺少拼音列")
            val word = cells[0].trim()
            val syllables = UserLearningPolicy.normalizeSyllables(cells[1])
            val freqText = cells.getOrNull(2)?.trim().orEmpty()
            val freq = if (freqText.isEmpty()) DEFAULT_FREQ else freqText.toIntOrNull()
                ?: return DictPackParseResult(error = "第 $lineNo 行频次无效：$freqText")
            if (freq !in 1..MAX_FREQ) {
                return DictPackParseResult(error = "第 $lineNo 行频次需在 1..$MAX_FREQ")
            }
            if (word.isEmpty() || !isAllHan(word)) {
                return DictPackParseResult(error = "第 $lineNo 行词条必须是非空汉字")
            }
            val cpCount = word.codePointCount(0, word.length)
            if (cpCount > MAX_TEXT_CODE_POINTS) {
                return DictPackParseResult(error = "第 $lineNo 行词条过长（上限 $MAX_TEXT_CODE_POINTS 字）")
            }
            val parts = syllables.split(' ').filter { it.isNotEmpty() }
            if (parts.isEmpty() || parts.size != cpCount) {
                return DictPackParseResult(error = "第 $lineNo 行拼音音节数与字数不一致")
            }
            if (parts.any { part -> part.any { it !in 'a'..'z' } }) {
                return DictPackParseResult(error = "第 $lineNo 行拼音只能包含小写字母")
            }
            if (validSyllables != null) {
                val invalid = parts.firstOrNull { it !in validSyllables }
                if (invalid != null) {
                    return DictPackParseResult(error = "第 $lineNo 行包含无效音节：$invalid")
                }
            }
            val normalizedSyl = parts.joinToString(" ")
            val letters = parts.joinToString("")
            val key = word + "\u0000" + letters
            val previous = rows[key]
            if (previous == null || freq > previous.freq) {
                rows[key] = LexRow(word, normalizedSyl, letters, freq)
            }
            if (rows.size > maxRows) {
                return DictPackParseResult(error = "词包词条超过上限 $maxRows")
            }
        }
        if (rows.isEmpty()) return DictPackParseResult(error = "词包没有有效词条")
        val id = sanitizeId(header["id"] ?: fallbackId, fallbackId)
        val name = header["name"]?.takeIf { it.isNotBlank() } ?: id
        val description = header["description"].orEmpty()
        val version = header["version"]?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val source = header["source"].orEmpty()
        val sorted = rows.values.sortedWith(compareByDescending<LexRow> { it.freq }.thenBy { it.letters }.thenBy { it.text })
        return DictPackParseResult(
            pack = DictPack(
                id = id,
                name = name,
                description = description,
                version = version,
                source = source,
                rows = sorted,
                builtin = builtin,
            ),
        )
    }

    fun encode(pack: DictPack): String = buildString {
        append("# id=").append(pack.id).append('\n')
        append("# name=").append(pack.name.replace('\n', ' ')).append('\n')
        if (pack.description.isNotBlank()) {
            append("# description=").append(pack.description.replace('\n', ' ')).append('\n')
        }
        append("# version=").append(pack.version.coerceAtLeast(1)).append('\n')
        if (pack.source.isNotBlank()) {
            append("# source=").append(pack.source.replace('\n', ' ')).append('\n')
        }
        for (row in pack.rows) {
            append(row.text).append('\t').append(row.syllables).append('\t').append(row.freq).append('\n')
        }
    }

    private fun isAllHan(text: String): Boolean {
        var index = 0
        while (index < text.length) {
            val cp = text.codePointAt(index)
            if (Character.UnicodeScript.of(cp) != Character.UnicodeScript.HAN) return false
            index += Character.charCount(cp)
        }
        return true
    }
}
