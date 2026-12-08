package com.example.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.GnDownloaderApp
import com.example.data.db.DownloadStatus
import com.example.data.db.DownloadTaskWithSegments
import com.example.data.feed.ResolvedLinkResult
import com.example.download.ActiveTransferSummary
import com.example.download.UrlProbeResult
import com.example.media.ResolvedMediaVariant
import com.example.util.AppErrorHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class QueueFilter {
    ALL, ACTIVE, PAUSED, COMPLETED, FAILED
}

sealed class UrlProbeUiState {
    data object Idle : UrlProbeUiState()
    data object Probing : UrlProbeUiState()
    data class Ready(val result: UrlProbeResult) : UrlProbeUiState()
    data class QualityPickerReady(val resolved: ResolvedLinkResult) : UrlProbeUiState()
    data class Error(val message: String, val failedUrl: String = "") : UrlProbeUiState()
}

data class QueueUiState(
    val tasks: List<DownloadTaskWithSegments> = emptyList(),
    val selectedFilter: QueueFilter = QueueFilter.ALL,
    val summary: ActiveTransferSummary = ActiveTransferSummary(),
    val availableStorageBytes: Long = 0L,
    val defaultSegments: Int = 4,
    val recoverableCount: Int = 0,
    val failedCount: Int = 0,
    val engineModes: Map<Long, String> = emptyMap()
)

class QueueViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as GnDownloaderApp
    private val repository = app.repository
    private val engine = app.downloadEngine
    private val storageExporter = app.storageExporter
    private val prefsRepo = app.preferencesRepository
    private val linkResolver = app.mediaLinkResolver

    private val _selectedFilter = MutableStateFlow(QueueFilter.ALL)
    private val _probeState = MutableStateFlow<UrlProbeUiState>(UrlProbeUiState.Idle)
    val probeState: StateFlow<UrlProbeUiState> = _probeState.asStateFlow()

    private val _pendingSharedUrl = MutableStateFlow<String?>(null)
    val pendingSharedUrl: StateFlow<String?> = _pendingSharedUrl.asStateFlow()

    val uiState: StateFlow<QueueUiState> = combine(
        repository.allTasks,
        _selectedFilter,
        engine.summary,
        prefsRepo.preferences,
        engine.engineModes
    ) { allTasks, filter, summary, prefs, engineModes ->
        val filtered = when (filter) {
            QueueFilter.ALL -> allTasks
            QueueFilter.ACTIVE -> allTasks.filter {
                it.task.status in setOf(DownloadStatus.ACTIVE, DownloadStatus.QUEUED, DownloadStatus.PROBING)
            }
            QueueFilter.PAUSED -> allTasks.filter {
                it.task.status == DownloadStatus.PAUSED || it.task.status == DownloadStatus.RECOVERABLE
            }
            QueueFilter.COMPLETED -> allTasks.filter { it.task.status == DownloadStatus.COMPLETED }
            QueueFilter.FAILED -> allTasks.filter { it.task.status == DownloadStatus.FAILED }
        }
        val recoverable = allTasks.count { it.task.status == DownloadStatus.RECOVERABLE }
        val failed = allTasks.count { it.task.status == DownloadStatus.FAILED }
        val availableBytes = withContext(Dispatchers.IO) {
            storageExporter.availableStorageBytes()
        }
        QueueUiState(
            tasks = filtered,
            selectedFilter = filter,
            summary = summary,
            availableStorageBytes = availableBytes,
            defaultSegments = prefs.defaultSegmentCount,
            recoverableCount = recoverable,
            failedCount = failed,
            engineModes = engineModes
        )
    }.flowOn(Dispatchers.IO)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = QueueUiState()
        )

    fun setFilter(filter: QueueFilter) {
        _selectedFilter.value = filter
    }

    fun consumeSharedUrl(url: String?) {
        if (!url.isNullOrBlank()) {
            _pendingSharedUrl.value = url
        }
    }

    fun clearSharedUrl() {
        _pendingSharedUrl.value = null
    }

    fun resetProbe() {
        _probeState.value = UrlProbeUiState.Idle
    }

    fun probeUrl(url: String) {
        val trimmed = url.trim()
        if (trimmed.isBlank()) {
            _probeState.value = UrlProbeUiState.Error("Enter a valid HTTP or HTTPS URL.")
            return
        }
        _probeState.value = UrlProbeUiState.Probing
        viewModelScope.launch {
            val resolved = runCatching { linkResolver.resolveUrl(trimmed) }.getOrNull()
            if (resolved != null && (resolved.variants.isNotEmpty() || resolved.isProtectedBlobSite)) {
                _probeState.value = UrlProbeUiState.QualityPickerReady(resolved)
                return@launch
            }
            val res = engine.probeUrl(trimmed)
            _probeState.value = when {
                res.error != null -> {
                    val classified = AppErrorHandler.record(
                        source = "URL Probe",
                        rawMessage = res.error,
                        httpCode = res.statusCode.takeIf { it > 0 }
                    )
                    UrlProbeUiState.Error(
                        message = resolved?.noticeMessage ?: classified.toCompactMessage(),
                        failedUrl = trimmed
                    )
                }
                res.mimeType.contains("html", ignoreCase = true) -> UrlProbeUiState.Error(
                    message = resolved?.noticeMessage
                        ?: "This link opens a web page instead of a direct media file. Capture it in IDM Browser Mode while playing.",
                    failedUrl = trimmed
                )
                else -> UrlProbeUiState.Ready(res)
            }
        }
    }

    fun enqueueResolvedVariant(
        variant: ResolvedMediaVariant,
        title: String,
        segmentCount: Int,
        extractAudioAfter: Boolean
    ) {
        viewModelScope.launch {
            engine.enqueueResolvedVariant(
                variant = variant,
                title = title,
                requestedSegments = segmentCount,
                extractAudioAfterDownload = extractAudioAfter
            )
            _probeState.value = UrlProbeUiState.Idle
        }
    }

    fun enqueueDownload(
        url: String,
        customFileName: String?,
        segmentCount: Int,
        preProbed: UrlProbeResult?,
        requestHeaders: Map<String, String> = emptyMap(),
        sourcePageUrl: String? = null
    ) {
        viewModelScope.launch {
            engine.enqueueDownload(
                url = url,
                customFileName = customFileName,
                requestedSegments = segmentCount,
                preProbed = preProbed,
                requestHeaders = requestHeaders,
                sourcePageUrl = sourcePageUrl
            )
            _probeState.value = UrlProbeUiState.Idle
        }
    }

    fun pauseTask(taskId: Long) = engine.pauseTask(taskId)

    fun resumeOrRetryTask(taskId: Long) = engine.retryOrResumeTask(taskId)

    fun deleteTask(taskId: Long) = engine.deleteTask(taskId)

    fun pauseAll() = engine.pauseAll()

    fun resumeAllRecoverable() {
        viewModelScope.launch {
            repository.allTasks.first()
                .filter { it.task.status == DownloadStatus.RECOVERABLE || it.task.status == DownloadStatus.PAUSED }
                .forEach { engine.retryOrResumeTask(it.task.id) }
        }
    }

    fun retryAllFailed() {
        viewModelScope.launch {
            repository.allTasks.first()
                .filter { it.task.status == DownloadStatus.FAILED }
                .forEach { engine.retryOrResumeTask(it.task.id) }
        }
    }

    fun extractAudioFromTask(
        taskId: Long,
        onComplete: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        viewModelScope.launch {
            runCatching {
                engine.extractAudioFromCompletedTask(taskId)
            }.onSuccess { message ->
                onComplete(message)
            }.onFailure { err ->
                onError(err.message ?: "Unable to extract audio from this video.")
            }
        }
    }
}
