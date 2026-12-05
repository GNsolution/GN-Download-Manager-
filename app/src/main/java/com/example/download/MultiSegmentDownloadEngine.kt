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
import com.example.security.UrlSecurityValidator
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
    private val okHttpClient: OkHttpClient = DownloadProber.defaultOkHttpClient()
) {
    private val hlsAndSplitExecutor by lazy {
        HlsAndSplitTransferExecutor(
            okHttpClient = okHttpClient,
            repository = repository,
            storageExporter = storageExporter,
            mediaStudioEngine = mediaStudioEngine
        )
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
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
                extractAudioAfterDownload = extractAudioAfterDownload && !variant.isAudioOnly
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
            headersJson = encodeHeadersJson(variant.headers)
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
        extractAudioAfterDownload: Boolean = false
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
                headersJson = encodeHeadersJson(requestHeaders)
            )
            val taskId = repository.createTask(task, emptyList())
            if (safeTarget) {
                startTask(taskId)
            }
            return taskId
        }

        val probe = preProbed ?: prober.probe(url, requestHeaders)
        if (requestHeaders.isNotEmpty()) {
            cachedHeaders[probe.finalUrl] = requestHeaders
        }
        val segmentTarget = (requestedSegments ?: prefs.defaultSegmentCount).coerceIn(1, 8)
        val effectiveSegments = if (probe.supportsRange && probe.totalBytes >= MIN_SPLIT_BYTES) {
            segmentTarget
        } else {
            1
        }
        val finalName = customFileName?.takeIf { it.isNotBlank() } ?: probe.fileName
        val tempFile = storageExporter.createPartialFile(finalName)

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
            errorMessage = probe.error,
            taskMode = DownloadTaskMode.DIRECT,
            extractAudioAfterDownload = extractAudioAfterDownload,
            headersJson = encodeHeadersJson(requestHeaders)
        )

        val segments = buildSegments(0L, probe.totalBytes, effectiveSegments)
        val taskId = repository.createTask(task, segments)

        if (probe.error == null) {
            startTask(taskId)
        } else {
            repository.updateTaskStatus(taskId, DownloadStatus.FAILED, probe.error)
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
                repository.updateTaskStatus(
                    taskId,
                    DownloadStatus.FAILED,
                    e.message ?: "Unexpected transfer failure"
                )
            } finally {
                activeJobs.remove(taskId)
                activeSpeeds.remove(taskId)
                activeNames.remove(taskId)
                activeProgress.remove(taskId)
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
        var taskWithSegments = repository.getTaskWithSegments(taskId) ?: return
        var task = taskWithSegments.task
        if (!UrlSecurityValidator.isSafeNetworkTarget(task.url)) {
            repository.updateTaskStatus(taskId, DownloadStatus.FAILED, "Blocked restricted or unsafe URL.")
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

        // Re-probe if size wasn't resolved yet
        if (task.totalBytes <= 0L) {
            repository.updateTaskStatus(taskId, DownloadStatus.PROBING, null)
            val headers = persistedHeaders
            val probed = prober.probe(task.url, headers)
            if (headers.isNotEmpty()) {
                cachedHeaders[probed.finalUrl] = headers
            }
            if (probed.error != null) {
                repository.updateTaskStatus(taskId, DownloadStatus.FAILED, probed.error)
                return
            }
            val newSegCount = if (probed.supportsRange && probed.totalBytes >= MIN_SPLIT_BYTES) {
                task.segmentCount
            } else 1
            val updated = task.copy(
                url = probed.finalUrl,
                totalBytes = probed.totalBytes,
                supportsRange = probed.supportsRange,
                segmentCount = newSegCount
            )
            repository.updateTask(updated)
            if (taskWithSegments.segments.isEmpty()) {
                repository.replaceSegments(taskId, buildSegments(taskId, probed.totalBytes, newSegCount))
            }
            taskWithSegments = repository.getTaskWithSegments(taskId) ?: return
            task = taskWithSegments.task
        }

        val candidateTemp = File(task.localTempPath)
        val tempFile = if (storageExporter.isConfinedPartialFile(candidateTemp)) {
            candidateTemp
        } else {
            storageExporter.createPartialFile(task.fileName)
        }.apply {
            parentFile?.mkdirs()
        }

        if (task.totalBytes > 0L) {
            RandomAccessFile(tempFile, "rw").use { raf ->
                if (raf.length() != task.totalBytes) {
                    raf.setLength(task.totalBytes)
                }
            }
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
        activeNames[taskId] = task.fileName
        emitSummary()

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
            } finally {
                monitorJob.cancel()
            }
        }

        // Flush final segment state
        val finalDownloaded = sumAtomic(segmentBytes)
        val actualFinalSize = if (task.totalBytes > 0L) task.totalBytes else tempFile.length()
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
            totalBytes = actualFinalSize.coerceAtLeast(finalDownloaded),
            outputUri = exportedUri.toString()
        )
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
        val alreadyWritten = segmentBytes.get(segmentIndex)
        val startOffset = segment.startByte + alreadyWritten
        val hasBoundedEnd = segment.endByte >= segment.startByte

        val effectiveHeaders = if (headers.isNotEmpty()) headers else cachedHeaders[task.url].orEmpty()
        val reqBuilder = Request.Builder()
            .url(task.url)
            .header("User-Agent", effectiveHeaders["User-Agent"] ?: DownloadProber.DESKTOP_UA)
            .header("Accept", "*/*")
        effectiveHeaders.forEach { (k, v) ->
            if (k.isNotBlank() && v.isNotBlank() && !k.equals("User-Agent", true)) reqBuilder.header(k, v)
        }

        if (task.supportsRange && hasBoundedEnd) {
            reqBuilder.header("Range", "bytes=$startOffset-${segment.endByte}")
        } else if (alreadyWritten > 0L && task.supportsRange) {
            reqBuilder.header("Range", "bytes=$startOffset-")
        }

        okHttpClient.newCall(reqBuilder.build()).execute().use { response ->
            if (!response.isSuccessful && response.code != 206) {
                throw IOException("HTTP ${response.code} while reading segment $segmentIndex")
            }
            if (response.code != 206 && segmentIndex > 0) {
                // Server ignored Range mid-download; let segment 0 write full response cleanly
                return@coroutineScope
            }
            val body = response.body ?: throw IOException("Empty response body")
            val writeOffset = if (response.code == 206) startOffset else {
                // Server ignored Range and restarted from byte 0
                segmentBytes.set(segmentIndex, 0L)
                0L
            }

            RandomAccessFile(tempFile, "rw").use { raf ->
                raf.seek(writeOffset)
                body.byteStream().use { input ->
                    val buffer = ByteArray(32 * 1024)
                    var bytesRead: Int
                    while (isActive) {
                        bytesRead = input.read(buffer)
                        if (bytesRead == -1) break
                        raf.write(buffer, 0, bytesRead)
                        segmentBytes.addAndGet(segmentIndex, bytesRead.toLong())
                    }
                }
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
