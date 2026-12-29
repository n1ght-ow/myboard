package dev.cheng.keyboard.ime.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import dev.cheng.keyboard.R
import dev.cheng.keyboard.model.SoundProfile
import java.util.concurrent.ConcurrentHashMap

enum class KeySoundKind { Standard, Space, Delete, Action }

class KeySoundPlayer(context: Context) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val pool = SoundPool.Builder()
        .setMaxStreams(6)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build(),
        )
        .build()
    private val sampleIds = ConcurrentHashMap<Pair<SoundProfile, KeySoundKind>, Int>()
    private val loadedIds = ConcurrentHashMap.newKeySet<Int>()
    @Volatile
    private var pendingPlay: Pair<Int, Float>? = null
    @Volatile
    private var released = false

    init {
        pool.setOnLoadCompleteListener { _, sampleId, status ->
            if (status == 0 && !released) {
                loadedIds.add(sampleId)
                val pending = pendingPlay
                if (pending != null && pending.first == sampleId) {
                    pendingPlay = null
                    playLoaded(sampleId, pending.second)
                }
            }
        }
    }

    fun preload(profile: SoundProfile) {
        if (released || profile == SoundProfile.Off) return
        for (kind in KeySoundKind.entries) {
            ensureLoaded(profile, kind)
        }
    }

    fun play(
        profile: SoundProfile,
        volume: Float,
        kind: KeySoundKind,
        ignoreRingerMode: Boolean = false,
    ) {
        if (released || profile == SoundProfile.Off) return
        if (!ignoreRingerMode && audioManager?.ringerMode != AudioManager.RINGER_MODE_NORMAL) return
        val safeVolume = volume.coerceIn(0f, 1f)
        if (safeVolume <= 0.001f) return
        val sampleId = ensureLoaded(profile, kind) ?: return
        if (sampleId in loadedIds) {
            playLoaded(sampleId, safeVolume)
        } else {
            pendingPlay = sampleId to safeVolume
        }
    }

    fun release() {
        if (released) return
        released = true
        pendingPlay = null
        loadedIds.clear()
        sampleIds.clear()
        runCatching { pool.release() }
    }

    private fun ensureLoaded(profile: SoundProfile, kind: KeySoundKind): Int? {
        val key = profile to kind
        sampleIds[key]?.let { return it }
        val resId = soundResId(profile, kind) ?: return null
        val id = synchronized(this) {
            if (released) return null
            sampleIds.getOrPut(key) { pool.load(appContext, resId, 1) }
        }
        return id
    }

    private fun playLoaded(sampleId: Int, volume: Float) {
        runCatching { pool.play(sampleId, volume, volume, 1, 0, 1f) }
    }

    private fun soundResId(profile: SoundProfile, kind: KeySoundKind): Int? = when (profile) {
        SoundProfile.Off -> null
        SoundProfile.Crisp -> when (kind) {
            KeySoundKind.Standard -> R.raw.key_crisp_std
            KeySoundKind.Space -> R.raw.key_crisp_space
            KeySoundKind.Delete -> R.raw.key_crisp_del
            KeySoundKind.Action -> R.raw.key_crisp_action
        }
        SoundProfile.Mechanical -> when (kind) {
            KeySoundKind.Standard -> R.raw.key_mech_std
            KeySoundKind.Space -> R.raw.key_mech_space
            KeySoundKind.Delete -> R.raw.key_mech_del
            KeySoundKind.Action -> R.raw.key_mech_action
        }
        SoundProfile.Topre -> when (kind) {
            KeySoundKind.Standard -> R.raw.key_topre_std
            KeySoundKind.Space -> R.raw.key_topre_space
            KeySoundKind.Delete -> R.raw.key_topre_del
            KeySoundKind.Action -> R.raw.key_topre_action
        }
    }
}
