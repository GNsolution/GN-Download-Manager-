package com.example.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.gnDataStore: DataStore<Preferences> by preferencesDataStore(name = "gn_engine_prefs")

enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK
}

enum class AppLanguage(val tag: String, val nativeLabel: String) {
    SYSTEM("", "System Default"),
    EN("en", "English"),
    ES("es", "Español"),
    AR("ar", "العربية"),
    HI("hi", "हिन्दी"),
    UR("ur", "اردو")
}

data class EnginePreferences(
    val defaultSegmentCount: Int = 4,
    val maxConcurrentDownloads: Int = 2,
    val wifiOnly: Boolean = false,
    val autoRetryCount: Int = 3,
    val desktopUserAgent: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.DARK,
    val dynamicColor: Boolean = false,
    val appLanguage: AppLanguage = AppLanguage.SYSTEM,
    val inlineLivePreview: Boolean = true,
    val defaultPlaybackSpeed: Float = 1.0f,
    val autoRecoverOnLaunch: Boolean = true
)

class PreferencesRepository(private val context: Context) {

    private object Keys {
        val DEFAULT_SEGMENTS = intPreferencesKey("default_segments")
        val MAX_CONCURRENT = intPreferencesKey("max_concurrent")
        val WIFI_ONLY = booleanPreferencesKey("wifi_only")
        val AUTO_RETRY = intPreferencesKey("auto_retry")
        val DESKTOP_UA = booleanPreferencesKey("desktop_ua")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val APP_LANGUAGE = stringPreferencesKey("app_language")
        val INLINE_PREVIEW = booleanPreferencesKey("inline_preview")
        val PLAYBACK_SPEED = floatPreferencesKey("playback_speed")
        val AUTO_RECOVER = booleanPreferencesKey("auto_recover")
    }

    val preferences: Flow<EnginePreferences> = context.gnDataStore.data.map { prefs ->
        val theme = runCatching {
            ThemeMode.valueOf(prefs[Keys.THEME_MODE] ?: ThemeMode.DARK.name)
        }.getOrDefault(ThemeMode.DARK)

        val language = runCatching {
            AppLanguage.valueOf(prefs[Keys.APP_LANGUAGE] ?: AppLanguage.SYSTEM.name)
        }.getOrDefault(AppLanguage.SYSTEM)

        EnginePreferences(
            defaultSegmentCount = (prefs[Keys.DEFAULT_SEGMENTS] ?: 4).coerceIn(1, 8),
            maxConcurrentDownloads = (prefs[Keys.MAX_CONCURRENT] ?: 2).coerceIn(1, 4),
            wifiOnly = prefs[Keys.WIFI_ONLY] ?: false,
            autoRetryCount = (prefs[Keys.AUTO_RETRY] ?: 3).coerceIn(0, 5),
            desktopUserAgent = prefs[Keys.DESKTOP_UA] ?: false,
            themeMode = theme,
            dynamicColor = prefs[Keys.DYNAMIC_COLOR] ?: false,
            appLanguage = language,
            inlineLivePreview = prefs[Keys.INLINE_PREVIEW] ?: true,
            defaultPlaybackSpeed = (prefs[Keys.PLAYBACK_SPEED] ?: 1.0f).coerceIn(0.5f, 2.0f),
            autoRecoverOnLaunch = prefs[Keys.AUTO_RECOVER] ?: true
        )
    }

    suspend fun setDefaultSegmentCount(count: Int) {
        context.gnDataStore.edit { it[Keys.DEFAULT_SEGMENTS] = count.coerceIn(1, 8) }
    }

    suspend fun setMaxConcurrentDownloads(count: Int) {
        context.gnDataStore.edit { it[Keys.MAX_CONCURRENT] = count.coerceIn(1, 4) }
    }

    suspend fun setWifiOnly(enabled: Boolean) {
        context.gnDataStore.edit { it[Keys.WIFI_ONLY] = enabled }
    }

    suspend fun setAutoRetryCount(count: Int) {
        context.gnDataStore.edit { it[Keys.AUTO_RETRY] = count.coerceIn(0, 5) }
    }

    suspend fun setDesktopUserAgent(enabled: Boolean) {
        context.gnDataStore.edit { it[Keys.DESKTOP_UA] = enabled }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.gnDataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setDynamicColor(enabled: Boolean) {
        context.gnDataStore.edit { it[Keys.DYNAMIC_COLOR] = enabled }
    }

    suspend fun setAppLanguage(language: AppLanguage) {
        context.gnDataStore.edit { it[Keys.APP_LANGUAGE] = language.name }
    }

    suspend fun setInlineLivePreview(enabled: Boolean) {
        context.gnDataStore.edit { it[Keys.INLINE_PREVIEW] = enabled }
    }

    suspend fun setDefaultPlaybackSpeed(speed: Float) {
        context.gnDataStore.edit { it[Keys.PLAYBACK_SPEED] = speed.coerceIn(0.5f, 2.0f) }
    }

    suspend fun setAutoRecoverOnLaunch(enabled: Boolean) {
        context.gnDataStore.edit { it[Keys.AUTO_RECOVER] = enabled }
    }
}
