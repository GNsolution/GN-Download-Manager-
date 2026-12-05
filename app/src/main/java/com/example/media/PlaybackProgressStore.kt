package com.example.media

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class PlaybackResumeInfo(
    val positionMs: Long,
    val durationMs: Long
) {
    val progressFraction: Float
        get() = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f

    val isStarted: Boolean
        get() = positionMs >= 3_000L

    val isFinished: Boolean
        get() = durationMs > 0L && progressFraction >= 0.94f
}

/**
 * Lightweight MX-Player-style playback resume tracker backed by SharedPreferences
 * so completed downloads display watched progress bars and resume where left off.
 */
object PlaybackProgressStore {
    private const val PREF_NAME = "gn_playback_progress"

    private val _progressMap = MutableStateFlow<Map<String, PlaybackResumeInfo>>(emptyMap())
    val progressMap: StateFlow<Map<String, PlaybackResumeInfo>> = _progressMap.asStateFlow()

    @Volatile
    private var initialized = false
    private var prefs: SharedPreferences? = null

    fun initIfNeeded(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val sp = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            prefs = sp
            val loaded = buildMap {
                sp.all.forEach { (key, value) ->
                    val raw = value as? String ?: return@forEach
                    val parts = raw.split('|')
                    val pos = parts.getOrNull(0)?.toLongOrNull() ?: return@forEach
                    val dur = parts.getOrNull(1)?.toLongOrNull() ?: 0L
                    put(key, PlaybackResumeInfo(positionMs = pos, durationMs = dur))
                }
            }
            _progressMap.value = loaded
            initialized = true
        }
    }

    fun savePosition(context: Context, mediaKey: String, positionMs: Long, durationMs: Long) {
        if (mediaKey.isBlank()) return
        initIfNeeded(context)
        val clampedDur = durationMs.coerceAtLeast(0L)
        val clampedPos = positionMs.coerceAtLeast(0L)
        val info = PlaybackResumeInfo(positionMs = clampedPos, durationMs = clampedDur)
        _progressMap.value = _progressMap.value + (mediaKey to info)
        prefs?.edit()?.putString(mediaKey, "$clampedPos|$clampedDur")?.apply()
    }

    fun getResumePosition(context: Context, mediaKey: String): Long {
        if (mediaKey.isBlank()) return 0L
        initIfNeeded(context)
        val info = _progressMap.value[mediaKey] ?: return 0L
        return if (info.isStarted && !info.isFinished) info.positionMs else 0L
    }

    fun clearEntry(context: Context, mediaKey: String) {
        if (mediaKey.isBlank()) return
        initIfNeeded(context)
        _progressMap.value = _progressMap.value - mediaKey
        prefs?.edit()?.remove(mediaKey)?.apply()
    }
}
