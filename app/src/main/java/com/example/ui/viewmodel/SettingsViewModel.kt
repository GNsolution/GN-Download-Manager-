package com.example.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.GnDownloaderApp
import com.example.data.db.DownloadStatus
import com.example.data.prefs.AppLanguage
import com.example.data.prefs.EnginePreferences
import com.example.data.prefs.ThemeMode
import com.example.util.AppErrorHandler
import com.example.util.AppErrorRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class SettingsUiState(
    val preferences: EnginePreferences = EnginePreferences(),
    val completedCount: Int = 0,
    val sniffedCount: Int = 0,
    val availableStorageBytes: Long = 0L,
    val errorLogs: List<AppErrorRecord> = emptyList()
)

class SettingsViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as GnDownloaderApp
    private val repository = app.repository
    private val prefsRepo = app.preferencesRepository
    private val storageExporter = app.storageExporter

    val uiState: StateFlow<SettingsUiState> = combine(
        prefsRepo.preferences,
        repository.allTasks,
        repository.recentSniffedMedia,
        AppErrorHandler.recentErrors
    ) { prefs, tasks, sniffed, errors ->
        val availableBytes = withContext(Dispatchers.IO) {
            storageExporter.availableStorageBytes()
        }
        SettingsUiState(
            preferences = prefs,
            completedCount = tasks.count { it.task.status == DownloadStatus.COMPLETED },
            sniffedCount = sniffed.size,
            availableStorageBytes = availableBytes,
            errorLogs = errors
        )
    }.flowOn(Dispatchers.IO)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = SettingsUiState()
        )

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { prefsRepo.setThemeMode(mode) }
    }

    fun setDynamicColor(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setDynamicColor(enabled) }
    }

    fun setAppLanguage(language: AppLanguage) {
        viewModelScope.launch { prefsRepo.setAppLanguage(language) }
    }

    fun setInlineLivePreview(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setInlineLivePreview(enabled) }
    }

    fun setDefaultPlaybackSpeed(speed: Float) {
        viewModelScope.launch { prefsRepo.setDefaultPlaybackSpeed(speed) }
    }

    fun setDefaultSegments(count: Int) {
        viewModelScope.launch { prefsRepo.setDefaultSegmentCount(count) }
    }

    fun setMaxConcurrent(count: Int) {
        viewModelScope.launch { prefsRepo.setMaxConcurrentDownloads(count) }
    }

    fun setAutoRetry(count: Int) {
        viewModelScope.launch { prefsRepo.setAutoRetryCount(count) }
    }

    fun setWifiOnly(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setWifiOnly(enabled) }
    }

    fun setAutoRecoverOnLaunch(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setAutoRecoverOnLaunch(enabled) }
    }

    fun setDesktopUserAgent(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setDesktopUserAgent(enabled) }
    }

    fun clearCompletedDownloads() {
        viewModelScope.launch { repository.clearCompletedTasks() }
    }

    fun clearSniffedLog() {
        viewModelScope.launch { repository.clearSniffedMediaHistory() }
    }

    fun clearErrorLogs() {
        AppErrorHandler.clearHistory()
    }

    fun formatErrorDiagnostics(): String {
        return AppErrorHandler.formatDiagnosticsText()
    }
}
