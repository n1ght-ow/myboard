package dev.cheng.keyboard.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.datastore.preferences.core.edit
import dev.cheng.keyboard.update.UpdateClient
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import java.security.MessageDigest

data class HotPackManifestEntry(
    val id: String,
    val name: String,
    val version: Int,
    val updatedAt: String,
    val wordCount: Int,
    val size: Long,
    val sha256: String,
    val url: String,
)

sealed interface HotPackSyncResult {
    data class Updated(val version: Int, val wordCount: Int, val updatedAt: String) : HotPackSyncResult
    data class UpToDate(val version: Int) : HotPackSyncResult
    data class Skipped(val reason: String) : HotPackSyncResult
    data class Failed(val message: String) : HotPackSyncResult
}

/**
 * Silent subscription updater for the online hot-word dictionary pack (`sub_hot_live.tsv`).
 * Reuses [UpdateClient]'s multi-route mirror downloader and validates every payload strictly
 * through [DictPackCodec] before atomically replacing local storage and bumping `lexiconEpoch`.
 */
object HotPackUpdater {
    const val OFFICIAL_MANIFEST_URL =
        "https://github.com/n1ght-ow/myboard/releases/download/hot-pack-latest/packs-manifest.json"
    const val DEFAULT_AUTO_UPDATE = true
    const val AUTO_CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L
    const val INITIAL_RETRY_INTERVAL_MS = 15L * 60L * 1000L

    fun isPackEnabled(autoUpdatePref: Boolean?, disabledPacksRaw: String?): Boolean {
        val autoEnabled = autoUpdatePref ?: DEFAULT_AUTO_UPDATE
        return autoEnabled && (DictPackStore.SUBSCRIBED_HOT_PACK_ID !in DictPackStore.disabledSet(disabledPacksRaw))
    }

    fun effectiveDisabledPacks(autoUpdatePref: Boolean?, disabledPacksRaw: String?): Set<String> {
        val disabled = DictPackStore.disabledSet(disabledPacksRaw)
        return if (isPackEnabled(autoUpdatePref, disabledPacksRaw)) {
            disabled
        } else {
            disabled + DictPackStore.SUBSCRIBED_HOT_PACK_ID
        }
    }

    fun checkIntervalMs(hasLocalFile: Boolean): Long =
        if (hasLocalFile) AUTO_CHECK_INTERVAL_MS else INITIAL_RETRY_INTERVAL_MS

    fun parseManifest(jsonText: String, targetId: String = DictPackStore.SUBSCRIBED_HOT_PACK_ID): HotPackManifestEntry? {
        return runCatching {
            val root = JSONObject(jsonText.removePrefix("\uFEFF"))
            val packs = root.optJSONArray("packs") ?: return null
            var fallback: HotPackManifestEntry? = null
            for (i in 0 until packs.length()) {
                val obj = packs.optJSONObject(i) ?: continue
                val id = obj.optString("id").trim()
                val url = obj.optString("url").trim()
                val version = obj.optInt("version", 0)
                if (url.isBlank() || version <= 0) continue
                val entry = HotPackManifestEntry(
                    id = id.ifEmpty { targetId },
                    name = obj.optString("name", "在线热词").ifBlank { "在线热词" },
                    version = version,
                    updatedAt = obj.optString("updatedAt").trim(),
                    wordCount = obj.optInt("wordCount", 0),
                    size = obj.optLong("size", 0L),
                    sha256 = obj.optString("sha256").trim(),
                    url = url,
                )
                if (id == targetId) return entry
                if (fallback == null) fallback = entry
            }
            fallback
        }.getOrNull()
    }

    fun sha256HexString(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val bytes = digest.digest(text.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun isOnUnmeteredWifi(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }.getOrDefault(false)

    suspend fun checkAndUpdate(context: Context, force: Boolean = false): HotPackSyncResult {
        val prefs = runCatching { context.settingsStore.data.first() }.getOrNull()
            ?: return HotPackSyncResult.Failed("读取设置失败")
        val autoUpdate = prefs[PrefKeys.hotPackAutoUpdate] ?: DEFAULT_AUTO_UPDATE
        val wifiOnly = prefs[PrefKeys.hotPackWifiOnly] ?: true
        val customUrl = prefs[PrefKeys.hotPackCustomUrl].orEmpty().trim()
        val localVersion = prefs[PrefKeys.hotPackVersion] ?: 0
        val lastCheckMs = prefs[PrefKeys.hotPackLastCheckMs] ?: 0L
        val now = System.currentTimeMillis()
        val localFile = DictPackStore.subscribedPackFile(context, DictPackStore.SUBSCRIBED_HOT_PACK_ID)

        if (!force) {
            if (!autoUpdate) return HotPackSyncResult.Skipped("自动更新未开启")
            val interval = checkIntervalMs(localFile.isFile)
            if (now - lastCheckMs < interval) return HotPackSyncResult.Skipped("未到检查间隔")
            if (wifiOnly && !isOnUnmeteredWifi(context)) return HotPackSyncResult.Skipped("当前非 Wi-Fi 网络")
        }

        // Persist check timestamp before probing so offline retries cannot spin.
        runCatching {
            context.settingsStore.edit { it[PrefKeys.hotPackLastCheckMs] = now }
        }

        val client = UpdateClient(context)
        val sourceUrl = customUrl.ifBlank { OFFICIAL_MANIFEST_URL }
        if (!sourceUrl.startsWith("https://", ignoreCase = true)) {
            return HotPackSyncResult.Failed("订阅地址必须使用 HTTPS")
        }

        val isDirectTsv = sourceUrl.substringBefore('?').endsWith(".tsv", ignoreCase = true)

        val (entry, rawTsv) = if (isDirectTsv) {
            val text = client.fetchText(sourceUrl, maxBytes = 1024 * 1024)
                ?: return HotPackSyncResult.Failed("无法下载热词包，请检查网络或地址")
            null to text
        } else {
            val manifestText = client.fetchText(sourceUrl, maxBytes = 256 * 1024)
                ?: return HotPackSyncResult.Failed("无法获取热词清单，请检查网络")
            val parsedEntry = parseManifest(manifestText)
                ?: return HotPackSyncResult.Failed("热词清单格式无效")
            if (!force && parsedEntry.version <= localVersion && localFile.isFile) {
                return HotPackSyncResult.UpToDate(localVersion)
            }
            if (!parsedEntry.url.startsWith("https://", ignoreCase = true)) {
                return HotPackSyncResult.Failed("热词包下载地址不安全")
            }
            val text = client.fetchText(parsedEntry.url, maxBytes = 1024 * 1024)
                ?: return HotPackSyncResult.Failed("热词包下载失败，请稍后重试")
            if (parsedEntry.sha256.isNotBlank()) {
                val actual = sha256HexString(text)
                if (!actual.equals(parsedEntry.sha256, ignoreCase = true)) {
                    return HotPackSyncResult.Failed("热词包校验失败（SHA-256 不匹配）")
                }
            }
            parsedEntry to text
        }

        val syllables = DictPackStore.readSyllables(context)
        if (syllables.isEmpty()) return HotPackSyncResult.Failed("音节表读取失败")
        val saved = DictPackStore.saveSubscribedPack(
            context = context,
            packId = DictPackStore.SUBSCRIBED_HOT_PACK_ID,
            rawText = rawTsv,
            validSyllables = syllables,
        )
        val pack = saved.pack ?: return HotPackSyncResult.Failed(saved.error ?: "热词包格式校验失败")
        val nextVersion = entry?.version ?: maxOf(pack.version, localVersion + 1)
        val nextUpdatedAt = entry?.updatedAt?.ifBlank { null } ?: ""

        runCatching {
            context.settingsStore.edit { values ->
                val disabled = DictPackStore.disabledSet(values[PrefKeys.disabledPacks]) - pack.id
                values[PrefKeys.disabledPacks] = DictPackStore.encodeDisabled(disabled)
                if (force) {
                    values[PrefKeys.hotPackAutoUpdate] = true
                }
                values[PrefKeys.hotPackVersion] = nextVersion
                values[PrefKeys.hotPackUpdatedAt] = nextUpdatedAt
                values[PrefKeys.lexiconEpoch] = (values[PrefKeys.lexiconEpoch] ?: 0L) + 1L
            }
        }
        return HotPackSyncResult.Updated(nextVersion, pack.rows.size, nextUpdatedAt)
    }
}
