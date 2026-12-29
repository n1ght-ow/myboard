package dev.cheng.keyboard.data

import android.content.Context
import dev.cheng.keyboard.engine.DictPack
import dev.cheng.keyboard.engine.DictPackCodec
import dev.cheng.keyboard.engine.DictPackParseResult
import dev.cheng.keyboard.model.LexRow
import java.io.File

object DictPackStore {
    const val SUBSCRIBED_HOT_PACK_ID = "sub_hot_live"
    private const val BUILTIN_ASSET_DIR = "dict/packs"
    private const val USER_DIR_NAME = "dict_packs"

    fun isSubscribedPack(id: String): Boolean = id.startsWith("sub_")

    fun readSyllables(context: Context): Set<String> = runCatching {
        context.assets.open("dict/syllables.txt").bufferedReader(Charsets.UTF_8).use { reader ->
            reader.readLines()
                .map { line -> line.replace("\uFEFF", "").trim().lowercase() }
                .filter { line -> line.isNotEmpty() && line.all { it in 'a'..'z' } }
                .toSet()
        }
    }.getOrDefault(emptySet())

    fun loadBuiltIn(context: Context, validSyllables: Set<String>): List<DictPack> {
        val names = runCatching {
            context.assets.list(BUILTIN_ASSET_DIR)
                ?.filter { it.endsWith(".tsv") }
                ?.sorted()
                .orEmpty()
        }.getOrDefault(emptyList())
        return names.mapNotNull { name ->
            runCatching {
                context.assets.open("$BUILTIN_ASSET_DIR/$name").bufferedReader(Charsets.UTF_8).use { reader ->
                    DictPackCodec.parse(
                        text = reader.readText(),
                        fallbackId = name.removeSuffix(".tsv"),
                        builtin = true,
                        validSyllables = validSyllables,
                    ).pack
                }
            }.getOrNull()
        }
    }

    fun loadImported(context: Context, validSyllables: Set<String>): List<DictPack> {
        val dir = File(context.filesDir, USER_DIR_NAME)
        if (!dir.isDirectory) return emptyList()
        val files = dir.listFiles { file -> file.isFile && file.name.endsWith(".tsv") }
            ?.sortedBy { it.name }
            .orEmpty()
        return files.mapNotNull { file ->
            runCatching {
                if (file.length() > DictPackCodec.MAX_FILE_CHARS * 2L) return@mapNotNull null
                val id = DictPackCodec.sanitizeId(file.name.removeSuffix(".tsv"))
                DictPackCodec.parse(
                    text = file.readText(Charsets.UTF_8),
                    fallbackId = id,
                    builtin = false,
                    validSyllables = validSyllables,
                ).pack?.copy(id = id, builtin = false)
            }.getOrNull()
        }
    }

    fun loadAll(context: Context, validSyllables: Set<String>): List<DictPack> =
        loadBuiltIn(context, validSyllables) + loadImported(context, validSyllables)

    fun disabledSet(raw: String?): Set<String> =
        raw?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet().orEmpty()

    fun encodeDisabled(ids: Collection<String>): String =
        ids.filter { it.isNotBlank() }.distinct().sorted().joinToString(",")

    fun enabledRows(packs: List<DictPack>, disabled: Set<String>): List<LexRow> =
        packs.asSequence()
            .filter { it.id !in disabled }
            .flatMap { it.rows.asSequence() }
            .toList()

    fun importPack(context: Context, rawText: String, validSyllables: Set<String>): DictPackParseResult {
        val parsed = DictPackCodec.parse(
            text = rawText,
            fallbackId = "imported",
            builtin = false,
            validSyllables = validSyllables,
        )
        val pack = parsed.pack ?: return parsed
        val id = DictPackCodec.userImportId(pack.id)
        val stored = pack.copy(id = id, builtin = false)
        return runCatching {
            val dir = File(context.filesDir, USER_DIR_NAME).apply { mkdirs() }
            val out = File(dir, "$id.tsv")
            out.writeText(DictPackCodec.encode(stored), Charsets.UTF_8)
            DictPackParseResult(pack = stored)
        }.getOrElse { DictPackParseResult(error = "保存词包失败，请检查存储空间") }
    }

    fun saveSubscribedPack(
        context: Context,
        packId: String,
        rawText: String,
        validSyllables: Set<String>,
    ): DictPackParseResult {
        val parsed = DictPackCodec.parse(
            text = rawText,
            fallbackId = packId,
            builtin = false,
            validSyllables = validSyllables,
        )
        val pack = parsed.pack ?: return parsed
        val id = DictPackCodec.sanitizeId(packId).let { if (it.startsWith("sub_")) it else "sub_${it.take(28)}" }
        val stored = pack.copy(id = id, builtin = false)
        return runCatching {
            val dir = File(context.filesDir, USER_DIR_NAME).apply { mkdirs() }
            val tmp = File(dir, "$id.tsv.tmp")
            val out = File(dir, "$id.tsv")
            tmp.writeText(DictPackCodec.encode(stored), Charsets.UTF_8)
            if (!tmp.renameTo(out)) {
                tmp.copyTo(out, overwrite = true)
                tmp.delete()
            }
            DictPackParseResult(pack = stored)
        }.getOrElse { DictPackParseResult(error = "保存在线词包失败，请检查存储空间") }
    }

    fun subscribedPackFile(context: Context, packId: String = SUBSCRIBED_HOT_PACK_ID): File =
        File(File(context.filesDir, USER_DIR_NAME), "${DictPackCodec.sanitizeId(packId)}.tsv")

    fun deleteImported(context: Context, packId: String): Boolean {
        val id = DictPackCodec.sanitizeId(packId)
        if (!id.startsWith("user_") && !id.startsWith("sub_")) return false
        val file = File(File(context.filesDir, USER_DIR_NAME), "$id.tsv")
        return runCatching { if (file.isFile) file.delete() else false }.getOrDefault(false)
    }
}
