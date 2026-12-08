package com.example.download

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.core.content.ContextCompat
import com.example.data.db.DownloadSegmentEntity
import com.example.data.db.DownloadStatus
import com.example.data.db.DownloadTaskEntity
import com.example.data.db.DownloadTaskMode
import com.example.data.db.DownloadTaskWithSegments
import com.example.data.db.SegmentStatus
import com.example.data.prefs.EnginePreferences
import com.example.data.prefs.PreferencesRepository
import com.example.data.repo.DownloadRepository
import com.example.media.AndroidMediaStudioEngine
import com.example.media.ResolvedMediaVariant
import com.example.media.StreamKind
import com.example.nativeengine.MediaMagicType
import com.example.nativeengine.NativeTransferBridge
import com.example.security.UrlSecurityValidator
import com.example.util.AppErrorHandler
import com.example.util.FormatUtils
import org.json.JSONObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLongArray

data class ActiveTransferSummary(
    val activeCount: Int = 0,
    val aggregateSpeedBytesPerSec: Long = 0L,
    val primaryFileName: String = "",
    val overallProgressPercent: Int = 0
)

class MultiSegmentDownloadEngine(
    private val context: Context,
    private val repository: DownloadRepository,
    private val preferencesRepository: PreferencesRepository,
    private val storageExporter: StorageExporter,
    private val mediaStudioEngine: AndroidMediaStudioEngine = AndroidMediaStudioEngine(context, storageExporter),
    private val prober: DownloadProber = DownloadProber(),
    private val okHttpClient: OkHttpClient = DownloadProber.defaultOkHttpClient(),
    private val chromiumStreamBridge: ChromiumStreamBridge? = null
) {
    var streamRefresher: (suspend (DownloadTaskEntity) -> RefreshedStreamTarget?)? = null

    private val _engineModes = MutableStateFlow<Map<Long, String>>(emptyMap())
    val engineModes: StateFlow<Map<Long, String>> = _engineModes.asStateFlow()

    private fun updateEngineMode(taskId: Long, label: String?) {
        val current = _engineModes.value.toMutableMap()
        if (label == null) current.remove(taskId) else current[taskId] = label
        _engineModes.value = current
    }

    private val hlsAndSplitExecutor by lazy {
        HlsAndSplitTransferExecutor(
            okHttpClient = okHttpClient,
            repository = repository,
            storageExporter = storageExporter,
            mediaStudioEngine = mediaStudioEngine,
            streamRefresher = { task -> streamRefresher?.invoke(task) },
            chromiumStreamBridge = chromiumStreamBridge,
            onEngineModeChanged = { id, label -> updateEngineMode(id, label) }
        )
    }
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + AppErrorHandler.createCoroutineExceptionHandler("DownloadEngine")
    )
    private val activeJobs = ConcurrentHashMap<Long, Job>()
    private val activeSpeeds = ConcurrentHashMap<Long, Long>()
    private val activeNames = ConcurrentHashMap<Long, String>()
    private val activeProgress = ConcurrentHashMap<Long, Int>()
    private val cachedHeaders = ConcurrentHashMap<String, Map<String, String>>()
    private var queueSemaphore = Semaphore(2)

    private val _summary = MutableStateFlow(ActiveTransferSummary())
    val summary: StateFlow<ActiveTransferSummary> = _summary.asStateFlow()

    init {
        scope.launch {
            preferencesRepository.preferences.collect { prefs ->
                queueSemaphore = Semaphore(prefs.maxConcurrentDownloads.coerceIn(1, 4))
            }
        }
    }

    suspend fun recoverInterruptedOnColdStart(): Int {
        return repository.reconcileInterruptedTasks()
    }

    suspend fun probeUrl(
        url: String,
        headers: Map<String, String> = emptyMap()
    ): UrlProbeResult {
        if (headers.isNotEmpty()) {
            cachedHeaders[url] = headers
        }
        return prober.probe(url, headers)
    }

    suspend fun enqueueResolvedVariant(
        variant: ResolvedMediaVariant,
        title: String,
        requestedSegments: Int? = null,
        extractAudioAfterDownload: Boolean = false
    ): Long {
        val prefs = preferencesRepository.preferences.first()
        val ext = when {
            variant.isAudioOnly && variant.mimeType.contains("mpeg") -> "mp3"
            variant.isAudioOnly -> "m4a"
            variant.mimeType.contains("webm") -> "webm"
            variant.mimeType.contains("matroska") -> "mkv"
            else -> "mp4"
        }
        val rawTitle = title.ifBlank { "gn_media" }.take(56).trim()
        val baseTitle = rawTitle.replace(
            Regex("\\.(mp4|m4v|mkv|webm|mov|mp3|m4a|aac|ogg|flac|m3u8|mpd)$", RegexOption.IGNORE_CASE),
            ""
        )
        val cleanBase = FormatUtils.sanitizeFileName(baseTitle.ifBlank { "gn_media" }).ifBlank { "gn_media" }
        val finalName = "$cleanBase.$ext"

        if (variant.streamKind == StreamKind.PROGRESSIVE && variant.audioUrl.isNullOrBlank()) {
            return enqueueDownload(
                url = variant.videoUrl,
                customFileName = finalName,
                requestedSegments = requestedSegments,
                requestHeaders = variant.headers,
                extractAudioAfterDownload = extractAudioAfterDownload && !variant.isAudioOnly,
                sourcePageUrl = variant.sourcePageUrl,
                preferredHeight = variant.height
            )
        }

        if (!UrlSecurityValidator.isSafeNetworkTarget(variant.videoUrl) ||
            (!variant.audioUrl.isNullOrBlank() && !UrlSecurityValidator.isSafeNetworkTarget(variant.audioUrl))
        ) {
            throw IllegalArgumentException("Blocked restricted or non-HTTP(S) media URL.")
        }

        val mode = when {
            variant.streamKind == StreamKind.HLS -> DownloadTaskMode.HLS_MERGE
            !variant.audioUrl.isNullOrBlank() -> DownloadTaskMode.SPLIT_MUX
            else -> DownloadTaskMode.DIRECT
        }
        if (variant.headers.isNotEmpty()) {
            cachedHeaders[variant.videoUrl] = variant.headers
        }
        val tempFile = storageExporter.createPartialFile(finalName)
        val segCount = (requestedSegments ?: prefs.defaultSegmentCount).coerceIn(1, 8)
        val task = DownloadTaskEntity(
            url = variant.videoUrl,
            fileName = finalName,
            mimeType = if (variant.isAudioOnly && ext == "m4a") "audio/mp4" else variant.mimeType,
            totalBytes = variant.sizeBytes,
            downloadedBytes = 0L,
            speedBytesPerSec = 0L,
            segmentCount = segCount,
            supportsRange = mode == DownloadTaskMode.DIRECT,
            status = DownloadStatus.QUEUED,
            localTempPath = tempFile.absolutePath,
            outputUri = null,
            errorMessage = null,
            taskMode = mode,
            audioSourceUrl = variant.audioUrl,
            extractAudioAfterDownload = extractAudioAfterDownload && !variant.isAudioOnly,
            headersJson = encodeHeadersJson(variant.headers),
            sourcePageUrl = variant.sourcePageUrl,
            preferredHeight = variant.height
        )
        val taskId = repository.createTask(task, emptyList())
        startTask(taskId)
        return taskId
    }

    suspend fun enqueueDownload(
        url: String,
        customFileName: String? = null,
        requestedSegments: Int? = null,
        preProbed: UrlProbeResult? = null,
        requestHeaders: Map<String, String> = emptyMap(),
        extractAudioAfterDownload: Boolean = false,
        sourcePageUrl: String? = null,
        preferredHeight: Int = 0
    ): Long {
        if (requestHeaders.isNotEmpty()) {
            cachedHeaders[url] = requestHeaders
        }
        val prefs = preferencesRepository.preferences.first()
        val isDirectHls = url.lowercase().contains(".m3u8") || url.lowercase().contains("mpegurl")
        if (isDirectHls) {
            val hlsTitle = customFileName?.takeIf { it.isNotBlank() }
                ?: url.substringAfterLast('/').substringBefore('?').substringBeforeLast('.').ifBlank { "hls_video" }
            val finalName = FormatUtils.sanitizeFileName("$hlsTitle.mp4")
            val tempFile = storageExporter.createPartialFile(finalName)
            val safeTarget = UrlSecurityValidator.isSafeNetworkTarget(url)
            val task = DownloadTaskEntity(
                url = url,
                fileName = finalName,
                mimeType = "video/mp4",
                totalBytes = -1L,
                downloadedBytes = 0L,
                speedBytesPerSec = 0L,
                segmentCount = (requestedSegments ?: prefs.defaultSegmentCount).coerceIn(1, 8),
                supportsRange = false,
                status = if (safeTarget) DownloadStatus.QUEUED else DownloadStatus.FAILED,
                localTempPath = tempFile.absolutePath,
                outputUri = null,
                errorMessage = if (safeTarget) null else "Only public HTTP and HTTPS URLs are supported.",
                taskMode = DownloadTaskMode.HLS_MERGE,
                extractAudioAfterDownload = extractAudioAfterDownload,
                headersJson = encodeHeadersJson(requestHeaders),
                sourcePageUrl = sourcePageUrl,
                preferredHeight = preferredHeight
            )
            val taskId = repository.createTask(task, emptyList())
            if (safeTarget) {
                startTask(taskId)
            }
            return taskId
        }

        val probe = preProbed ?: prober.probe(url, requestHeaders)
        val effectiveStoredHeaders = probe.effectiveHeaders.ifEmpty { requestHeaders }
        if (effectiveStoredHeaders.isNotEmpty()) {
            cachedHeaders[probe.finalUrl] = effectiveStoredHeaders
        }
        val segmentTarget = (requestedSegments ?: prefs.defaultSegmentCount).coerceIn(1, 8)
        val effectiveSegments = if (probe.supportsRange && probe.totalBytes >= MIN_SPLIT_BYTES) {
            segmentTarget
        } else {
            1
        }
        val finalName = customFileName?.takeIf { it.isNotBlank() } ?: probe.fileName
        val tempFile = storageExporter.createPartialFile(finalName)

        val canAutoRefreshExpired = probe.error != null &&
            probe.statusCode in HlsAndSplitTransferExecutor.EXPIRED_HTTP_CODES &&
            (!sourcePageUrl.isNullOrBlank() || chromiumStreamBridge != null)

        val task = DownloadTaskEntity(
            url = probe.finalUrl,
            fileName = finalName,
            mimeType = probe.mimeType,
            totalBytes = probe.totalBytes,
            downloadedBytes = 0L,
            speedBytesPerSec = 0L,
            segmentCount = effectiveSegments,
            supportsRange = probe.supportsRange,
            status = DownloadStatus.QUEUED,
            localTempPath = tempFile.absolutePath,
            outputUri = null,
            errorMessage = if (canAutoRefreshExpired) null else probe.error,
            taskMode = DownloadTaskMode.DIRECT,
            extractAudioAfterDownload = extractAudioAfterDownload,
            headersJson = encodeHeadersJson(effectiveStoredHeaders),
            sourcePageUrl = sourcePageUrl,
            preferredHeight = preferredHeight
        )

        val segments = buildSegments(0L, probe.totalBytes, effectiveSegments)
        val taskId = repository.createTask(task, segments)

        if (probe.error == null || canAutoRefreshExpired) {
            startTask(taskId)
        } else {
            val classified = AppErrorHandler.record(
                source = "Download Probe",
                rawMessage = probe.error,
                httpCode = probe.statusCode.takeIf { it > 0 }
            )
            repository.updateTaskStatus(taskId, DownloadStatus.FAILED, classified.toCompactMessage())
        }
        return taskId
    }

    fun startTask(taskId: Long) {
        if (activeJobs.containsKey(taskId)) return
        ensureForegroundServiceRunning()

        val job = scope.launch {
            try {
                val prefs = preferencesRepository.preferences.first()
                if (prefs.wifiOnly && !isOnUnmeteredOrWifi()) {
                    repository.updateTaskStatus(
                        taskId,
                        DownloadStatus.PAUSED,
                        "Waiting for Wi-Fi (Wi-Fi only mode enabled)"
                    )
                    return@launch
                }

                repository.updateTaskStatus(taskId, DownloadStatus.QUEUED, null)
                queueSemaphore.withPermit {
                    executeTask(taskId, prefs)
                }
            } catch (_: CancellationException) {
                // Handled by pause/cancel methods
            } catch (e: Exception) {
                val classified = AppErrorHandler.record("Download Engine", e)
                repository.updateTaskStatus(
                    taskId,
                    DownloadStatus.FAILED,
                    classified.toCompactMessage()
                )
            } finally {
                activeJobs.remove(taskId)
                activeSpeeds.remove(taskId)
                activeNames.remove(taskId)
                activeProgress.remove(taskId)
                updateEngineMode(taskId, null)
                emitSummary()
            }
        }
        activeJobs[taskId] = job
    }

    fun pauseTask(taskId: Long) {
        scope.launch {
            activeJobs.remove(taskId)?.cancel()
            activeSpeeds.remove(taskId)
            activeNames.remove(taskId)
            activeProgress.remove(taskId)
            updateEngineMode(taskId, null)
            val data = repository.getTaskWithSegments(taskId)
            if (data != null && data.task.status != DownloadStatus.COMPLETED) {
                data.segments.filter { it.status == SegmentStatus.ACTIVE }.forEach { seg ->
                    repository.updateSegmentProgress(seg.id, seg.downloadedBytes, SegmentStatus.PAUSED)
                }
                val totalSaved = data.segments.sumOf { it.downloadedBytes }
                    .coerceAtLeast(data.task.downloadedBytes)
                repository.updateTaskProgress(taskId, totalSaved, 0L)
                repository.updateTaskStatus(taskId, DownloadStatus.PAUSED, null)
            }
            emitSummary()
        }
    }

    fun pauseAll() {
        val ids = activeJobs.keys().toList()
        ids.forEach { pauseTask(it) }
    }

    fun retryOrResumeTask(taskId: Long) {
        startTask(taskId)
    }

    fun deleteTask(taskId: Long) {
        scope.launch {
            activeJobs.remove(taskId)?.cancel()
            activeSpeeds.remove(taskId)
            activeNames.remove(taskId)
            activeProgress.remove(taskId)
            updateEngineMode(taskId, null)
            val data = repository.getTaskWithSegments(taskId)
            if (data != null) {
                val partialFile = File(data.task.localTempPath)
                if (storageExporter.isConfinedPartialFile(partialFile)) {
                    runCatching { partialFile.delete() }
                }
                runCatching {
                    storageExporter.resolveConfinedFile(storageExporter.partialDir(), "hls_work_${data.task.id}")
                        .deleteRecursively()
                }
                runCatching {
                    storageExporter.resolveConfinedFile(storageExporter.partialDir(), "mux_work_${data.task.id}")
                        .deleteRecursively()
                }
            }
            repository.deleteTask(taskId)
            emitSummary()
        }
    }

    private suspend fun executeTask(taskId: Long, prefs: EnginePreferences) {
        var refreshesRemaining = 2
        while (true) {
            var taskWithSegments = repository.getTaskWithSegments(taskId) ?: return
            var task = taskWithSegments.task
            if (!UrlSecurityValidator.isSafeNetworkTarget(task.url)) {
                repository.updateTaskStatus(taskId, DownloadStatus.FAILED, "Blocked restricted or unsafe URL.")
                return
            }
            if (com.example.browser.SnifferUrlMatcher.isSabrOrUmpEnvelopeUrl(task.url) ||
                com.example.browser.SnifferUrlMatcher.isSabrOrUmpMime(task.mimeType)
            ) {
                repository.updateTaskStatus(
                    taskId,
                    DownloadStatus.FAILED,
                    "Skipped non-media UMP/SABR control stream. Pick a video resolution (e.g. 720p/360p) instead."
                )
                return
            }
            val persistedHeaders = cachedHeaders[task.url] ?: parseHeadersJson(task.headersJson)
            if (persistedHeaders.isNotEmpty()) {
                cachedHeaders[task.url] = persistedHeaders
            }

            if (task.taskMode == DownloadTaskMode.HLS_MERGE || task.taskMode == DownloadTaskMode.SPLIT_MUX) {
                repository.updateTaskStatus(taskId, DownloadStatus.ACTIVE, null)
                activeNames[taskId] = task.fileName
                emitSummary()

                val outcome = if (task.taskMode == DownloadTaskMode.HLS_MERGE) {
                    hlsAndSplitExecutor.executeHlsMerge(task, persistedHeaders) { _, speed, pct ->
                        activeSpeeds[taskId] = speed
                        activeProgress[taskId] = pct
                        emitSummary()
                    }
                } else {
                    hlsAndSplitExecutor.executeSplitMux(task, persistedHeaders) { _, speed, pct ->
                        activeSpeeds[taskId] = speed
                        activeProgress[taskId] = pct
                        emitSummary()
                    }
                }

                if (task.extractAudioAfterDownload && !task.mimeType.startsWith("audio/")) {
                    runCatching {
                        extractAndRegisterAudio(outcome.outputUri, task.fileName)
                    }
                }
                repository.markTaskCompleted(
                    taskId = taskId,
                    totalBytes = outcome.finalSizeBytes,
                    outputUri = outcome.outputUri.toString()
                )
                return
            }

            var skipOkHttpReprobe = false
            // Re-probe if size wasn't resolved yet
            if (task.totalBytes <= 0L) {
                repository.updateTaskStatus(taskId, DownloadStatus.PROBING, null)
                val headers = persistedHeaders
                val probed = prober.probe(task.url, headers)
                val effectiveHdrs = probed.effectiveHeaders.ifEmpty { headers }
                if (effectiveHdrs.isNotEmpty()) {
                    cachedHeaders[probed.finalUrl] = effectiveHdrs
                }
                if (probed.error != null) {
                    if (probed.statusCode in HlsAndSplitTransferExecutor.EXPIRED_HTTP_CODES) {
                        if (chromiumStreamBridge != null) {
                            skipOkHttpReprobe = true
                        } else if (refreshesRemaining > 0 && !task.sourcePageUrl.isNullOrBlank()) {
                            val refreshed = refreshTaskStreamUrl(task, effectiveHdrs)
                            if (refreshed != null) {
                                refreshesRemaining--
                                continue
                            }
                        }
                    }
                    if (!skipOkHttpReprobe) {
                        val classified = AppErrorHandler.record(
                            source = "Download Re-probe",
                            rawMessage = probed.error,
                            httpCode = probed.statusCode.takeIf { it > 0 }
                        )
                        repository.updateTaskStatus(taskId, DownloadStatus.FAILED, classified.toCompactMessage())
                        return
                    }
                } else {
                    val newSegCount = if (probed.supportsRange && probed.totalBytes >= MIN_SPLIT_BYTES) {
                        task.segmentCount
                    } else 1
                    val updated = task.copy(
                        url = probed.finalUrl,
                        totalBytes = probed.totalBytes,
                        supportsRange = probed.supportsRange,
                        segmentCount = newSegCount,
                        headersJson = encodeHeadersJson(effectiveHdrs)
                    )
                    repository.updateTask(updated)
                    if (taskWithSegments.segments.isEmpty()) {
                        repository.replaceSegments(taskId, buildSegments(taskId, probed.totalBytes, newSegCount))
                    }
                    taskWithSegments = repository.getTaskWithSegments(taskId) ?: return
                    task = taskWithSegments.task
                }
            }

            val candidateTemp = File(task.localTempPath)
            val tempFile = if (storageExporter.isConfinedPartialFile(candidateTemp)) {
                candidateTemp
            } else {
                storageExporter.createPartialFile(task.fileName)
            }.apply {
                parentFile?.mkdirs()
            }

            if (skipOkHttpReprobe && chromiumStreamBridge != null) {
                val bridgeRes = runCatching {
                    downloadDirectViaChromiumBridge(task, tempFile, persistedHeaders)
                }
                if (bridgeRes.isSuccess) {
                    val actualSize = bridgeRes.getOrThrow().coerceAtLeast(tempFile.length())
                    if (NativeTransferBridge.inspectFileMagic(tempFile) == MediaMagicType.HTML ||
                        isUndersizedMediaPayload(task, actualSize)
                    ) {
                        tempFile.delete()
                        if (refreshesRemaining > 0 && !task.sourcePageUrl.isNullOrBlank()) {
                            val refreshed = refreshTaskStreamUrl(task, persistedHeaders)
                            if (refreshed != null) {
                                refreshesRemaining--
                                continue
                            }
                        }
                        throw IOException("Downloaded payload too small ($actualSize B) — stream host returned an error envelope")
                    }
                    val exportedUri = storageExporter.exportCompletedFile(
                        tempFile = tempFile,
                        fileName = task.fileName,
                        mimeType = task.mimeType
                    )
                    if (task.extractAudioAfterDownload && !task.mimeType.startsWith("audio/")) {
                        runCatching { extractAndRegisterAudio(exportedUri, task.fileName) }
                    }
                    repository.markTaskCompleted(
                        taskId = taskId,
                        totalBytes = actualSize.coerceAtLeast(1L),
                        outputUri = exportedUri.toString()
                    )
                    return
                } else {
                    val bridgeErr = bridgeRes.exceptionOrNull()
                    if (bridgeErr is CancellationException) throw bridgeErr
                    if (bridgeErr is HttpStreamExpiredException && refreshesRemaining > 0 && !task.sourcePageUrl.isNullOrBlank()) {
                        val refreshed = refreshTaskStreamUrl(task, persistedHeaders)
                        if (refreshed != null) {
                            refreshesRemaining--
                            continue
                        }
                    }
                    throw bridgeErr ?: IOException("Chromium bridge transfer failed")
                }
            }

            if (task.totalBytes > 0L) {
                NativeTransferBridge.preallocateFile(tempFile, task.totalBytes)
            }

            val segments = taskWithSegments.segments.sortedBy { it.segmentIndex }
            if (segments.isEmpty()) {
                val fallbackSeg = buildSegments(taskId, task.totalBytes, 1)
                repository.replaceSegments(taskId, fallbackSeg)
                taskWithSegments = repository.getTaskWithSegments(taskId) ?: return
            }

            val currentSegments = taskWithSegments.segments.sortedBy { it.segmentIndex }
            val segmentBytes = AtomicLongArray(currentSegments.size)
            currentSegments.forEachIndexed { idx, seg ->
                segmentBytes.set(idx, seg.downloadedBytes)
            }

            repository.updateTaskStatus(taskId, DownloadStatus.ACTIVE, null)
            updateEngineMode(taskId, if (NativeTransferBridge.isNativeLoaded) "C++ JNI" else "DIRECT")
            activeNames[taskId] = task.fileName
            emitSummary()

            var expiredException: HttpStreamExpiredException? = null
            // Progress reporter coroutine
            coroutineScope {
                val monitorJob = launch {
                    var lastBytes = sumAtomic(segmentBytes)
                    var lastTime = System.currentTimeMillis()
                    while (isActive) {
                        delay(400L)
                        val now = System.currentTimeMillis()
                        val currentTotal = sumAtomic(segmentBytes)
                        val dt = (now - lastTime).coerceAtLeast(1L)
                        val speed = ((currentTotal - lastBytes).coerceAtLeast(0L) * 1000L) / dt
                        lastBytes = currentTotal
                        lastTime = now

                        repository.updateTaskProgress(taskId, currentTotal, speed)
                        currentSegments.forEachIndexed { idx, seg ->
                            val cur = segmentBytes.get(idx)
                            val targetSize = if (seg.endByte >= seg.startByte) seg.endByte - seg.startByte + 1 else -1L
                            val segStatus = when {
                                targetSize > 0L && cur >= targetSize -> SegmentStatus.COMPLETED
                                else -> SegmentStatus.ACTIVE
                            }
                            repository.updateSegmentProgress(seg.id, cur, segStatus)
                        }

                        activeSpeeds[taskId] = speed
                        activeProgress[taskId] = if (task.totalBytes > 0L) {
                            ((currentTotal * 100L) / task.totalBytes).toInt().coerceIn(0, 100)
                        } else 0
                        emitSummary()
                    }
                }

                try {
                    val workerResults = currentSegments.mapIndexed { idx, seg ->
                        async(Dispatchers.IO) {
                            downloadSegmentWithRetry(
                                task = task,
                                segment = seg,
                                segmentIndex = idx,
                                segmentBytes = segmentBytes,
                                tempFile = tempFile,
                                headers = persistedHeaders,
                                maxRetries = prefs.autoRetryCount
                            )
                        }
                    }
                    workerResults.awaitAll()
                } catch (exp: HttpStreamExpiredException) {
                    expiredException = exp
                } finally {
                    monitorJob.cancel()
                }
            }

            if (expiredException != null) {
                currentSegments.forEachIndexed { idx, seg ->
                    val cur = segmentBytes.get(idx)
                    val targetSize = if (seg.endByte >= seg.startByte) seg.endByte - seg.startByte + 1 else -1L
                    val segStatus = if (targetSize > 0L && cur >= targetSize) SegmentStatus.COMPLETED else SegmentStatus.PAUSED
                    repository.updateSegmentProgress(seg.id, cur, segStatus)
                }
                repository.updateTaskProgress(taskId, sumAtomic(segmentBytes), 0L)

                if (chromiumStreamBridge != null) {
                    val bridgeAttempt = runCatching {
                        downloadDirectViaChromiumBridge(task, tempFile, persistedHeaders)
                    }
                    if (bridgeAttempt.isSuccess) {
                        val finalSize = bridgeAttempt.getOrThrow().coerceAtLeast(tempFile.length()).coerceAtLeast(1L)
                        currentSegments.forEachIndexed { idx, seg ->
                            val targetSize = if (seg.endByte >= seg.startByte) seg.endByte - seg.startByte + 1 else finalSize
                            repository.updateSegmentProgress(seg.id, targetSize, SegmentStatus.COMPLETED)
                        }
                        val exportedUri = storageExporter.exportCompletedFile(
                            tempFile = tempFile,
                            fileName = task.fileName,
                            mimeType = task.mimeType
                        )
                        if (task.extractAudioAfterDownload && !task.mimeType.startsWith("audio/")) {
                            runCatching { extractAndRegisterAudio(exportedUri, task.fileName) }
                        }
                        repository.markTaskCompleted(
                            taskId = taskId,
                            totalBytes = finalSize,
                            outputUri = exportedUri.toString()
                        )
                        return
                    } else {
                        val bridgeErr = bridgeAttempt.exceptionOrNull()
                        if (bridgeErr is CancellationException) throw bridgeErr
                    }
                }

                if (refreshesRemaining > 0 && !task.sourcePageUrl.isNullOrBlank()) {
                    val refreshed = refreshTaskStreamUrl(task, persistedHeaders)
                    if (refreshed != null) {
                        refreshesRemaining--
                        continue
                    }
                }
                throw expiredException
            }

            if (NativeTransferBridge.inspectFileMagic(tempFile) == MediaMagicType.HTML) {
                tempFile.delete()
                throw IOException("Server returned HTML page instead of media stream")
            }

            // Flush final segment state
            val finalDownloaded = sumAtomic(segmentBytes)
            val actualFinalSize = if (task.totalBytes > 0L) task.totalBytes else tempFile.length()
            val resolvedBytes = actualFinalSize.coerceAtLeast(finalDownloaded).coerceAtLeast(tempFile.length())
            if (isUndersizedMediaPayload(task, resolvedBytes)) {
                tempFile.delete()
                if (refreshesRemaining > 0 && !task.sourcePageUrl.isNullOrBlank()) {
                    val refreshed = refreshTaskStreamUrl(task, persistedHeaders)
                    if (refreshed != null) {
                        refreshesRemaining--
                        continue
                    }
                }
                throw IOException("Downloaded media file too small ($resolvedBytes B) — stream host returned an error envelope")
            }

            currentSegments.forEachIndexed { idx, seg ->
                repository.updateSegmentProgress(seg.id, segmentBytes.get(idx), SegmentStatus.COMPLETED)
            }

            val exportedUri = storageExporter.exportCompletedFile(
                tempFile = tempFile,
                fileName = task.fileName,
                mimeType = task.mimeType
            )
            if (task.extractAudioAfterDownload && !task.mimeType.startsWith("audio/")) {
                runCatching {
                    extractAndRegisterAudio(exportedUri, task.fileName)
                }
            }
            repository.markTaskCompleted(
                taskId = taskId,
                totalBytes = resolvedBytes,
                outputUri = exportedUri.toString()
            )
            return
        }
    }

    private suspend fun downloadDirectViaChromiumBridge(
        task: DownloadTaskEntity,
        tempFile: File,
        headers: Map<String, String>
    ): Long {
        val bridge = chromiumStreamBridge ?: throw IOException("Chromium bridge unavailable")
        repository.updateTaskStatus(task.id, DownloadStatus.ACTIVE, null)
        updateEngineMode(task.id, "CHROMIUM BRIDGE")
        activeNames[task.id] = task.fileName
        emitSummary()
        if (tempFile.exists()) tempFile.delete()

        var effectiveTotal = task.totalBytes.takeIf { it > 0L }
            ?: ChromiumStreamBridge.extractClenFromUrl(task.url)
        val updatedTotalOnce = java.util.concurrent.atomic.AtomicBoolean(task.totalBytes > 0L)
        if (effectiveTotal > 0L && updatedTotalOnce.compareAndSet(false, true)) {
            repository.updateTask(task.copy(totalBytes = effectiveTotal, errorMessage = null))
        }

        val startMs = System.currentTimeMillis()
        val lastUiMs = java.util.concurrent.atomic.AtomicLong(0L)
        return bridge.downloadUrlToFile(
            url = task.url,
            sourcePageUrl = task.sourcePageUrl,
            destFile = tempFile,
            headers = headers,
            offsetStart = 0L,
            expectedTotalBytes = effectiveTotal,
            preferQueryRange = task.url.contains("googlevideo.com", ignoreCase = true),
            requireMinMediaBytes = isMediaMime(task.mimeType)
        ) { _, totalWritten, expectedTotal ->
            if (expectedTotal > 0L && effectiveTotal <= 0L) {
                effectiveTotal = expectedTotal
                if (updatedTotalOnce.compareAndSet(false, true)) {
                    scope.launch {
                        repository.getTaskWithSegments(task.id)?.task?.let { cur ->
                            if (cur.totalBytes <= 0L) {
                                repository.updateTask(cur.copy(totalBytes = expectedTotal))
                            }
                        }
                    }
                }
            }
            val now = System.currentTimeMillis()
            val prev = lastUiMs.get()
            if (now - prev >= 350L && lastUiMs.compareAndSet(prev, now)) {
                val dtSec = ((now - startMs) / 1000L).coerceAtLeast(1L)
                val speed = totalWritten / dtSec
                val denom = expectedTotal.takeIf { it > 0L } ?: effectiveTotal
                val pct = if (denom > 0L) ((totalWritten * 100L) / denom).toInt().coerceIn(0, 100) else 0
                activeSpeeds[task.id] = speed
                activeProgress[task.id] = pct
                scope.launch { repository.updateTaskProgress(task.id, totalWritten, speed) }
                emitSummary()
            }
        }
    }

    private fun isMediaMime(mimeType: String?): Boolean {
        val m = mimeType?.lowercase().orEmpty()
        return m.startsWith("video/") || m.startsWith("audio/") || m.contains("vnd.yt-ump")
    }

    private fun isUndersizedMediaPayload(task: DownloadTaskEntity, byteCount: Long): Boolean {
        if (!isMediaMime(task.mimeType)) return false
        return byteCount < DownloadProber.MIN_VALID_MEDIA_BYTES
    }

    private suspend fun refreshTaskStreamUrl(
        task: DownloadTaskEntity,
        currentHeaders: Map<String, String>
    ): RefreshedStreamTarget? {
        val refresher = streamRefresher ?: return null
        repository.updateTaskStatus(task.id, DownloadStatus.PROBING, "Refreshing expired stream link...")
        val refreshed = runCatching { refresher.invoke(task) }.getOrNull() ?: return null
        if (refreshed.videoUrl.isBlank() || !UrlSecurityValidator.isSafeNetworkTarget(refreshed.videoUrl)) {
            return null
        }
        val mergedHeaders = refreshed.headers.ifEmpty { currentHeaders }
        if (mergedHeaders.isNotEmpty()) {
            cachedHeaders[refreshed.videoUrl] = mergedHeaders
        }
        val updated = task.copy(
            url = refreshed.videoUrl,
            audioSourceUrl = refreshed.audioUrl ?: task.audioSourceUrl,
            headersJson = encodeHeadersJson(mergedHeaders),
            errorMessage = null,
            updatedAt = System.currentTimeMillis()
        )
        repository.updateTask(updated)
        return refreshed
    }

    suspend fun extractAudioFromCompletedTask(taskId: Long): String {
        val data = repository.getTaskWithSegments(taskId)
            ?: throw IllegalStateException("Download item not found.")
        val uriStr = data.task.outputUri
            ?: throw IllegalStateException("File URI unavailable.")
        val outcome = extractAndRegisterAudio(android.net.Uri.parse(uriStr), data.task.fileName)
        return outcome.outputFileName
    }

    private suspend fun extractAndRegisterAudio(
        sourceUri: android.net.Uri,
        sourceName: String
    ): com.example.media.MediaOperationOutcome {
        val outcome = mediaStudioEngine.extractAudio(sourceUri, sourceName) {}
        val inspectedSize = runCatching {
            mediaStudioEngine.inspectUri(outcome.outputUri).fileSizeBytes
        }.getOrDefault(-1L).coerceAtLeast(1L)
        val audioTaskId = repository.createTask(
            DownloadTaskEntity(
                url = outcome.outputUri.toString(),
                fileName = outcome.outputFileName,
                mimeType = "audio/mp4",
                totalBytes = inspectedSize,
                downloadedBytes = inspectedSize,
                speedBytesPerSec = 0L,
                segmentCount = 1,
                supportsRange = false,
                status = DownloadStatus.COMPLETED,
                localTempPath = "",
                outputUri = outcome.outputUri.toString(),
                errorMessage = null
            ),
            emptyList()
        )
        repository.markTaskCompleted(
            taskId = audioTaskId,
            totalBytes = inspectedSize,
            outputUri = outcome.outputUri.toString()
        )
        return outcome
    }

    private suspend fun downloadSegmentWithRetry(
        task: DownloadTaskEntity,
        segment: DownloadSegmentEntity,
        segmentIndex: Int,
        segmentBytes: AtomicLongArray,
        tempFile: File,
        headers: Map<String, String>,
        maxRetries: Int
    ) {
        val targetLength = if (segment.endByte >= segment.startByte) {
            segment.endByte - segment.startByte + 1L
        } else {
            -1L
        }
        if (targetLength > 0L && segment.downloadedBytes >= targetLength) {
            repository.updateSegmentProgress(segment.id, targetLength, SegmentStatus.COMPLETED)
            return
        }

        var attempt = 0
        var lastError: Exception? = null
        while (attempt <= maxRetries) {
            try {
                downloadSegmentOnce(task, segment, segmentIndex, segmentBytes, tempFile, headers)
                repository.updateSegmentProgress(segment.id, segmentBytes.get(segmentIndex), SegmentStatus.COMPLETED)
                return
            } catch (ce: CancellationException) {
                throw ce
            } catch (exp: HttpStreamExpiredException) {
                throw exp
            } catch (e: Exception) {
                lastError = e
                attempt++
                if (attempt <= maxRetries) {
                    delay(800L * attempt)
                }
            }
        }
        repository.updateSegmentProgress(segment.id, segmentBytes.get(segmentIndex), SegmentStatus.FAILED)
        throw lastError ?: IOException("Segment $segmentIndex failed")
    }

    private suspend fun downloadSegmentOnce(
        task: DownloadTaskEntity,
        segment: DownloadSegmentEntity,
        segmentIndex: Int,
        segmentBytes: AtomicLongArray,
        tempFile: File,
        headers: Map<String, String>
    ) = coroutineScope {
        val effectiveHeaders = if (headers.isNotEmpty()) headers else cachedHeaders[task.url].orEmpty()
        val hasBoundedEnd = segment.endByte >= segment.startByte

        while (true) {
            if (!isActive) throw CancellationException()
            val alreadyWritten = segmentBytes.get(segmentIndex)
            val startOffset = segment.startByte + alreadyWritten
            if (hasBoundedEnd && startOffset > segment.endByte) {
                return@coroutineScope
            }

            val rangeHeader = when {
                task.supportsRange && hasBoundedEnd -> "bytes=$startOffset-${segment.endByte}"
                alreadyWritten > 0L && (task.supportsRange || segmentIndex == 0) -> "bytes=$startOffset-"
                else -> null
            }

            var needsNextChunk = false
            DownloadProber.executeResilientCall(
                url = task.url,
                headers = effectiveHeaders,
                rangeHeader = rangeHeader,
                includeChunkedFallback = (rangeHeader == null && segmentIndex == 0),
                primaryClient = okHttpClient
            ).use { response ->
                if (response.code == 416 && alreadyWritten > 0L) {
                    return@coroutineScope
                }
                if (response.code in HlsAndSplitTransferExecutor.EXPIRED_HTTP_CODES) {
                    throw HttpStreamExpiredException(
                        response.code,
                        "HTTP ${response.code} while reading segment $segmentIndex"
                    )
                }
                if (!response.isSuccessful && response.code != 206) {
                    throw IOException("HTTP ${response.code} while reading segment $segmentIndex")
                }
                val contentType = response.header("Content-Type").orEmpty().lowercase()
                if (DownloadProber.isNonMediaContentType(contentType)) {
                    throw IOException("Server returned non-media content ($contentType) instead of media file")
                }
                if (response.code != 206 && segmentIndex > 0) {
                    // Server ignored Range mid-download; let segment 0 write full response cleanly
                    return@coroutineScope
                }
                val body = response.body ?: throw IOException("Empty response body")
                var writeOffset = if (response.code == 206) startOffset else {
                    segmentBytes.set(segmentIndex, 0L)
                    0L
                }

                body.byteStream().use { input ->
                    val buffer = ByteArray(32 * 1024)
                    var bytesRead: Int
                    var checkedMagic = writeOffset > 0L
                    while (isActive) {
                        bytesRead = input.read(buffer)
                        if (bytesRead == -1) break
                        if (!checkedMagic && bytesRead > 0) {
                            checkedMagic = true
                            if (NativeTransferBridge.inspectHeaderMagic(buffer, bytesRead) == MediaMagicType.HTML) {
                                throw IOException("Server returned HTML page instead of media stream")
                            }
                        }
                        val written = NativeTransferBridge.writeChunk(tempFile, writeOffset, buffer, bytesRead)
                        if (written < 0L) throw IOException("Native C++ chunk write error ($written)")
                        writeOffset += written
                        segmentBytes.addAndGet(segmentIndex, written)
                    }
                }

                if (response.code == 206) {
                    val contentRange = response.header("Content-Range")
                    val rangeMatch = contentRange?.let {
                        Regex("bytes\\s+\\d+-(\\d+)/(\\d+)", RegexOption.IGNORE_CASE).find(it)
                    }
                    val endInclusive = rangeMatch?.groupValues?.getOrNull(1)?.toLongOrNull()
                    val totalSize = rangeMatch?.groupValues?.getOrNull(2)?.toLongOrNull()
                    if (endInclusive != null && totalSize != null && (endInclusive + 1L) < totalSize) {
                        val expectedTargetEnd = if (hasBoundedEnd) minOf(segment.endByte, totalSize - 1L) else totalSize - 1L
                        if (endInclusive < expectedTargetEnd) {
                            needsNextChunk = true
                        }
                    }
                }
            }

            if (!needsNextChunk) {
                return@coroutineScope
            }
        }
    }

    private fun buildSegments(
        taskId: Long,
        totalBytes: Long,
        segmentCount: Int
    ): List<DownloadSegmentEntity> {
        if (totalBytes <= 0L || segmentCount <= 1) {
            return listOf(
                DownloadSegmentEntity(
                    taskId = taskId,
                    segmentIndex = 0,
                    startByte = 0L,
                    endByte = if (totalBytes > 0L) totalBytes - 1L else -1L,
                    downloadedBytes = 0L,
                    status = SegmentStatus.PENDING
                )
            )
        }
        val chunkSize = totalBytes / segmentCount
        return (0 until segmentCount).map { index ->
            val start = index * chunkSize
            val end = if (index == segmentCount - 1) totalBytes - 1L else ((index + 1) * chunkSize) - 1L
            DownloadSegmentEntity(
                taskId = taskId,
                segmentIndex = index,
                startByte = start,
                endByte = end,
                downloadedBytes = 0L,
                status = SegmentStatus.PENDING
            )
        }
    }

    private fun sumAtomic(arr: AtomicLongArray): Long {
        var sum = 0L
        for (i in 0 until arr.length()) {
            sum += arr.get(i)
        }
        return sum
    }

    private fun isOnUnmeteredOrWifi(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return true
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    private fun ensureForegroundServiceRunning() {
        val intent = Intent(context, DownloadForegroundService::class.java).apply {
            action = DownloadForegroundService.ACTION_START_OR_SYNC
        }
        ContextCompat.startForegroundService(context, intent)
    }

    private fun emitSummary() {
        val count = activeJobs.size
        val speed = activeSpeeds.values.sum()
        val firstName = activeNames.values.firstOrNull().orEmpty()
        val avgProgress = if (activeProgress.isNotEmpty()) {
            activeProgress.values.average().toInt()
        } else 0
        _summary.value = ActiveTransferSummary(
            activeCount = count,
            aggregateSpeedBytesPerSec = speed,
            primaryFileName = firstName,
            overallProgressPercent = avgProgress
        )
    }

    private fun encodeHeadersJson(headers: Map<String, String>): String? {
        if (headers.isEmpty()) return null
        return JSONObject(headers).toString()
    }

    private fun parseHeadersJson(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            buildMap {
                obj.keys().forEach { k ->
                    val v = obj.optString(k)
                    if (k.isNotBlank() && v.isNotBlank()) put(k, v)
                }
            }
        }.getOrDefault(emptyMap())
    }

    companion object {
        private const val MIN_SPLIT_BYTES = 256L * 1024L
    }
}
