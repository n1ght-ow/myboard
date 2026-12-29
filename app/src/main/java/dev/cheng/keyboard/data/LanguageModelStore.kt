package dev.cheng.keyboard.data

import android.content.Context
import android.net.Uri
import androidx.datastore.preferences.core.edit
import dev.cheng.keyboard.engine.GramLM
import dev.cheng.keyboard.update.UpdateClient
import dev.cheng.keyboard.update.UpdateDownload
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

data class ExternalLmStatus(
    val installed: Boolean,
    val enabled: Boolean,
    val name: String,
    val source: String,
    val sizeBytes: Long,
    val partialBytes: Long,
    val ramBudgetMb: Int = 9,
)

sealed interface ExternalLmResult {
    data class Ok(val name: String, val sizeBytes: Long) : ExternalLmResult
    data class Failed(val message: String) : ExternalLmResult
}

/**
 * Manages optional external high-order `Rime::Grammar/1.0` (`.gram`) models stored in `filesDir/lm`.
 * Loaded via [GramLM] using positional `pread` + bounded 8.5 MB LRU cache (zero `mmap` bloat).
 */
object LanguageModelStore {
    const val WANXIANG_URL = "https://github.com/amzxyz/RIME-LMDG/releases/download/LTS/wanxiang-lts-zh-hans.gram"
    const val WANXIANG_DISPLAY_NAME = "万象高阶文法模型 (LTS)"
    const val WANXIANG_APPROX_BYTES = 383_997_996L

    private const val DIR_NAME = "lm"
    private const val MODEL_FILE_NAME = "external.gram"
    private const val PART_FILE_NAME = "external.gram.part"
    private const val IMPORT_TMP_NAME = "external.gram.import.tmp"
    private const val META_FILE_NAME = "external_lm.json"
    private const val MAX_IMPORT_BYTES = 2L * 1024L * 1024L * 1024L

    fun modelFile(context: Context): File = File(File(context.filesDir, DIR_NAME), MODEL_FILE_NAME)
    fun partialFile(context: Context): File = File(File(context.filesDir, DIR_NAME), PART_FILE_NAME)
    private fun metaFile(context: Context): File = File(File(context.filesDir, DIR_NAME), META_FILE_NAME)

    fun status(context: Context, enabledPref: Boolean): ExternalLmStatus {
        val model = modelFile(context)
        val part = partialFile(context)
        val installed = model.isFile && model.length() > GramLM.HEADER_BYTES
        val meta = if (installed) readMeta(context) else null
        return ExternalLmStatus(
            installed = installed,
            enabled = installed && enabledPref,
            name = meta?.optString("name")?.takeIf { it.isNotBlank() } ?: WANXIANG_DISPLAY_NAME,
            source = meta?.optString("source").orEmpty(),
            sizeBytes = if (installed) model.length() else 0L,
            partialBytes = if (!installed && part.isFile) part.length() else 0L,
        )
    }

    fun activeGramFile(context: Context, enabledPref: Boolean): File? {
        if (!enabledPref) return null
        val file = modelFile(context)
        if (!file.isFile || file.length() <= GramLM.HEADER_BYTES) return null
        return if (GramLM.validateFile(file) == null) file else null
    }

    internal suspend fun downloadWanxiang(
        context: Context,
        client: UpdateClient,
        onProgress: (percent: Int, routeLabel: String, readBytes: Long, totalBytes: Long) -> Unit,
    ): ExternalLmResult {
        val dest = modelFile(context)
        val dl = client.downloadFile(
            url = WANXIANG_URL,
            dest = dest,
            expectedSize = WANXIANG_APPROX_BYTES,
            headerValidator = { bytes, len ->
                if (GramLM.hasGrammarHeader(bytes, len)) null else "返回内容不是合法的 .gram 文法模型"
            },
            fileValidator = GramLM::validateFile,
            onProgress = onProgress,
        )
        return when (dl) {
            is UpdateDownload.Ok -> {
                writeMeta(context, WANXIANG_DISPLAY_NAME, "RIME-LMDG LTS", dl.file.length())
                runCatching {
                    context.settingsStore.edit { prefs ->
                        prefs[PrefKeys.externalLmEnabled] = true
                        prefs[PrefKeys.lexiconEpoch] = (prefs[PrefKeys.lexiconEpoch] ?: 0L) + 1L
                    }
                }
                ExternalLmResult.Ok(WANXIANG_DISPLAY_NAME, dl.file.length())
            }
            is UpdateDownload.Failed -> ExternalLmResult.Failed(dl.message)
        }
    }

    suspend fun importLocalGram(context: Context, uri: Uri): ExternalLmResult {
        val dir = File(context.filesDir, DIR_NAME).apply { mkdirs() }
        val tmp = File(dir, IMPORT_TMP_NAME)
        val dest = modelFile(context)
        return try {
            val stream = context.contentResolver.openInputStream(uri)
                ?: return ExternalLmResult.Failed("无法读取所选文件")
            stream.use { input ->
                FileOutputStream(tmp, false).use { output ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_IMPORT_BYTES) {
                            tmp.delete()
                            return ExternalLmResult.Failed("文件过大（超过 2 GB 上限）")
                        }
                        output.write(buf, 0, n)
                    }
                    output.flush()
                    runCatching { output.fd.sync() }
                }
            }
            val err = GramLM.validateFile(tmp)
            if (err != null) {
                tmp.delete()
                return ExternalLmResult.Failed(err)
            }
            if (dest.exists()) dest.delete()
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
            partialFile(context).delete()
            val displayName = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.endsWith(".gram", true) }
                ?: "本地导入文法模型"
            writeMeta(context, displayName, "本地文件导入", dest.length())
            context.settingsStore.edit { prefs ->
                prefs[PrefKeys.externalLmEnabled] = true
                prefs[PrefKeys.lexiconEpoch] = (prefs[PrefKeys.lexiconEpoch] ?: 0L) + 1L
            }
            ExternalLmResult.Ok(displayName, dest.length())
        } catch (e: Exception) {
            runCatching { tmp.delete() }
            ExternalLmResult.Failed("导入失败：${e.message ?: "存储读写错误"}")
        }
    }

    suspend fun setEnabled(context: Context, enabled: Boolean) {
        context.settingsStore.edit { prefs ->
            prefs[PrefKeys.externalLmEnabled] = enabled
            prefs[PrefKeys.lexiconEpoch] = (prefs[PrefKeys.lexiconEpoch] ?: 0L) + 1L
        }
    }

    suspend fun delete(context: Context) {
        runCatching {
            modelFile(context).delete()
            partialFile(context).delete()
            metaFile(context).delete()
        }
        context.settingsStore.edit { prefs ->
            prefs[PrefKeys.externalLmEnabled] = false
            prefs[PrefKeys.lexiconEpoch] = (prefs[PrefKeys.lexiconEpoch] ?: 0L) + 1L
        }
    }

    private fun readMeta(context: Context): JSONObject? = runCatching {
        val f = metaFile(context)
        if (!f.isFile) null else JSONObject(f.readText(Charsets.UTF_8))
    }.getOrNull()

    private fun writeMeta(context: Context, name: String, source: String, sizeBytes: Long) {
        runCatching {
            val dir = File(context.filesDir, DIR_NAME).apply { mkdirs() }
            val json = JSONObject()
                .put("name", name)
                .put("source", source)
                .put("sizeBytes", sizeBytes)
                .put("installedAt", System.currentTimeMillis())
            File(dir, META_FILE_NAME).writeText(json.toString(), Charsets.UTF_8)
        }
    }
}
