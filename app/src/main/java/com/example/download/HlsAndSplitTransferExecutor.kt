package com.example.download

import com.example.data.db.DownloadStatus
import com.example.data.db.DownloadTaskEntity
import com.example.data.repo.DownloadRepository
import com.example.media.AndroidMediaStudioEngine
import com.example.media.HlsMediaPlaylist
import com.example.media.ManifestParser
import com.example.nativeengine.MediaMagicType
import com.example.nativeengine.NativeTransferBridge
import com.example.security.UrlSecurityValidator
import com.example.util.AppErrorHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

data class TransferOutcome(
    val outputUri: android.net.Uri,
    val finalSizeBytes: Long
)

data class RefreshedStreamTarget(
    val videoUrl: String,
    val audioUrl: String? = null,
    val headers: Map<String, String> = emptyMap()
)

class HttpStreamExpiredException(
    val statusCode: Int,
    message: String
) : IOException(message)

class HlsAndSplitTransferExecutor(
    private val okHttpClient: OkHttpClient,
    private val repository: DownloadRepository,
    private val storageExporter: StorageExporter,
    private val mediaStudioEngine: AndroidMediaStudioEngine,
    private val streamRefresher: (suspend (DownloadTaskEntity) -> RefreshedStreamTarget?)? = null,
    private val chromiumStreamBridge: ChromiumStreamBridge? = null,
    private val onEngineModeChanged: (taskId: Long, modeLabel: String) -> Unit = { _, _ -> }
) {

    suspend fun executeHlsMerge(
        task: DownloadTaskEntity,
        headers: Map<String, String>,
        onProgressUpdate: (downloadedBytes: Long, speedBps: Long, percent: Int) -> Unit
    ): TransferOutcome {
        var currentTask = task
        var currentHeaders = headers
        var refreshes = 0
        while (true) {
            try {
                return executeHlsMergeAttempt(currentTask, currentHeaders, onProgressUpdate)
            } catch (exp: HttpStreamExpiredException) {
                val refresher = streamRefresher
                if (refreshes < 2 && refresher != null && !currentTask.sourcePageUrl.isNullOrBlank()) {
                    refreshes++
                    repository.updateTaskStatus(
                        currentTask.id,
                        DownloadStatus.PROBING,
                        "Refreshing expired stream link..."
                    )
                    val refreshed = runCatching { refresher.invoke(currentTask) }.getOrNull()
                    if (refreshed != null && refreshed.videoUrl.isNotBlank()) {
                        runCatching {
                            storageExporter.resolveConfinedFile(storageExporter.partialDir(), "hls_work_${currentTask.id}")
                                .deleteRecursively()
                        }
                        val mergedHeaders = refreshed.headers.ifEmpty { currentHeaders }
                        currentTask = currentTask.copy(
                            url = refreshed.videoUrl,
                            audioSourceUrl = refreshed.audioUrl ?: currentTask.audioSourceUrl,
                            headersJson = if (mergedHeaders.isEmpty()) null else JSONObject(mergedHeaders).toString(),
                            errorMessage = null,
                            updatedAt = System.currentTimeMillis()
                        )
                        currentHeaders = mergedHeaders
                        repository.updateTask(currentTask)
                        repository.updateTaskStatus(currentTask.id, DownloadStatus.ACTIVE, null)
                        continue
                    }
                }
                AppErrorHandler.record("HLS Transfer", exp)
                throw exp
            }
        }
    }

    private suspend fun executeHlsMergeAttempt(
        task: DownloadTaskEntity,
        headers: Map<String, String>,
        onProgressUpdate: (downloadedBytes: Long, speedBps: Long, percent: Int) -> Unit
    ): TransferOutcome = coroutineScope {
        val workDir = storageExporter.resolveConfinedFile(storageExporter.partialDir(), "hls_work_${task.id}").apply { mkdirs() }
        val isAudioOnly = task.mimeType.startsWith("audio/")
        onEngineModeChanged(task.id, if (NativeTransferBridge.isNativeLoaded) "HLS + C++ JNI" else "HLS MERGE")

        // 1. Resolve playlist (dereference master playlist if needed)
        var targetPlaylistUrl = task.url
        var playlistText = fetchTextResilient(task.id, targetPlaylistUrl, task.sourcePageUrl, headers)
            ?: throw IOException("Failed to fetch HLS playlist.")

        if (ManifestParser.isHlsMasterPlaylist(playlistText)) {
            val variants = ManifestParser.parseHlsMasterPlaylist(targetPlaylistUrl, playlistText, headers)
            val chosen = variants.firstOrNull { it.isAudioOnly == isAudioOnly }
                ?: variants.firstOrNull()
                ?: throw IOException("No playable HLS variants found in master playlist.")
            targetPlaylistUrl = chosen.videoUrl
            playlistText = fetchTextResilient(task.id, targetPlaylistUrl, task.sourcePageUrl, headers)
                ?: throw IOException("Failed to fetch selected HLS variant.")
        }

        val mediaPlaylist = ManifestParser.parseHlsMediaPlaylist(targetPlaylistUrl, playlistText)
        if (mediaPlaylist.hasUnsupportedDrm) {
            throw IllegalStateException("This HLS stream uses protected DRM (${mediaPlaylist.encryptionMethod}) and cannot be downloaded.")
        }
        if (mediaPlaylist.segments.isEmpty()) {
            throw IOException("HLS playlist contains zero downloadable media segments.")
        }

        val audioPlaylist = task.audioSourceUrl?.takeIf { it.isNotBlank() }?.let { aUrl ->
            fetchTextResilient(task.id, aUrl, task.sourcePageUrl, headers)?.let { ManifestParser.parseHlsMediaPlaylist(aUrl, it) }
        }

        val totalSegments = mediaPlaylist.segments.size + (audioPlaylist?.segments?.size ?: 0)
        val totalBytesDownloaded = AtomicLong(0L)
        val completedCount = AtomicLong(0L)
        val startTimeMs = System.currentTimeMillis()

        // 2. Download video (or primary) segments
        val videoDir = File(workDir, "video").apply { mkdirs() }
        val assembledPrimary = downloadAndConcatPlaylist(
            playlist = mediaPlaylist,
            destDir = videoDir,
            outputFile = File(workDir, if (mediaPlaylist.initSegmentUrl != null) "primary.mp4" else "primary.ts"),
            headers = headers,
            sourcePageUrl = task.sourcePageUrl,
            totalSegments = totalSegments,
            totalBytesDownloaded = totalBytesDownloaded,
            completedCount = completedCount,
            startTimeMs = startTimeMs,
            taskId = task.id,
            onProgressUpdate = onProgressUpdate
        )

        // 3. Download separate audio playlist segments if present
        val assembledAudio = if (audioPlaylist != null && audioPlaylist.segments.isNotEmpty() && !audioPlaylist.hasUnsupportedDrm) {
            val audioDir = File(workDir, "audio").apply { mkdirs() }
            downloadAndConcatPlaylist(
                playlist = audioPlaylist,
                destDir = audioDir,
                outputFile = File(workDir, if (audioPlaylist.initSegmentUrl != null) "audio.mp4" else "audio.ts"),
                headers = headers,
                sourcePageUrl = task.sourcePageUrl,
                totalSegments = totalSegments,
                totalBytesDownloaded = totalBytesDownloaded,
                completedCount = completedCount,
                startTimeMs = startTimeMs,
                taskId = task.id,
                onProgressUpdate = onProgressUpdate
            )
        } else null

        // 4. Remux/Transcode via MediaMuxer + MediaExtractor into single MP4 or M4A
        val outExt = if (isAudioOnly) "m4a" else "mp4"
        val outMime = if (isAudioOnly) "audio/mp4" else "video/mp4"
        val finalName = ensureExtension(task.fileName, outExt)
        val finalLocal = File(workDir, "merged_output.$outExt")

        repository.updateTaskStatus(task.id, DownloadStatus.ACTIVE, null)
        if (isAudioOnly) {
            mediaStudioEngine.extractAudioToFile(assembledPrimary, finalLocal) { p ->
                onProgressUpdate(totalBytesDownloaded.get(), 0L, (90 + (p * 10)).toInt().coerceIn(90, 99))
            }
        } else {
            mediaStudioEngine.remuxFilesToMp4(assembledPrimary, assembledAudio, finalLocal) { p ->
                onProgressUpdate(totalBytesDownloaded.get(), 0L, (90 + (p * 10)).toInt().coerceIn(90, 99))
            }
        }

        val finalSize = finalLocal.length().coerceAtLeast(totalBytesDownloaded.get())
        if (finalLocal.length() < DownloadProber.MIN_VALID_MEDIA_BYTES) {
            runCatching { workDir.deleteRecursively() }
            throw IOException("Merged HLS media output too small (${finalLocal.length()} B)")
        }
        val exportedUri = storageExporter.exportCompletedFile(
            tempFile = finalLocal,
            fileName = finalName,
            mimeType = outMime
        )
        runCatching { workDir.deleteRecursively() }
        TransferOutcome(exportedUri, finalSize)
    }

    suspend fun executeSplitMux(
        task: DownloadTaskEntity,
        headers: Map<String, String>,
        onProgressUpdate: (downloadedBytes: Long, speedBps: Long, percent: Int) -> Unit
    ): TransferOutcome {
        var currentTask = task
        var currentHeaders = headers
        var refreshes = 0
        while (true) {
            try {
                return executeSplitMuxAttempt(currentTask, currentHeaders, onProgressUpdate)
            } catch (exp: HttpStreamExpiredException) {
                val refresher = streamRefresher
                if (refreshes < 2 && refresher != null && !currentTask.sourcePageUrl.isNullOrBlank()) {
                    refreshes++
                    repository.updateTaskStatus(
                        currentTask.id,
                        DownloadStatus.PROBING,
                        "Refreshing expired stream link..."
                    )
                    val refreshed = runCatching { refresher.invoke(currentTask) }.getOrNull()
                    if (refreshed != null && refreshed.videoUrl.isNotBlank()) {
                        runCatching {
                            storageExporter.resolveConfinedFile(storageExporter.partialDir(), "mux_work_${currentTask.id}")
                                .deleteRecursively()
                        }
                        val mergedHeaders = refreshed.headers.ifEmpty { currentHeaders }
                        currentTask = currentTask.copy(
                            url = refreshed.videoUrl,
                            audioSourceUrl = refreshed.audioUrl ?: currentTask.audioSourceUrl,
                            headersJson = if (mergedHeaders.isEmpty()) null else JSONObject(mergedHeaders).toString(),
                            errorMessage = null,
                            updatedAt = System.currentTimeMillis()
                        )
                        currentHeaders = mergedHeaders
                        repository.updateTask(currentTask)
                        repository.updateTaskStatus(currentTask.id, DownloadStatus.ACTIVE, null)
                        continue
                    }
                }
                AppErrorHandler.record("DASH Mux Transfer", exp)
                throw exp
            }
        }
    }

    private suspend fun executeSplitMuxAttempt(
        task: DownloadTaskEntity,
        headers: Map<String, String>,
        onProgressUpdate: (downloadedBytes: Long, speedBps: Long, percent: Int) -> Unit
    ): TransferOutcome = coroutineScope {
        val audioUrl = task.audioSourceUrl?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Missing audio track URL for split-track muxing.")

        val workDir = storageExporter.resolveConfinedFile(storageExporter.partialDir(), "mux_work_${task.id}").apply { mkdirs() }
        val videoFile = File(workDir, "video_track.mp4")
        val audioFile = File(workDir, "audio_track.m4a")
        val isWebmTarget = task.mimeType.contains("webm", ignoreCase = true)
        val outExt = if (isWebmTarget) "webm" else "mp4"
        val outMime = if (isWebmTarget) "video/webm" else "video/mp4"
        val mergedFile = File(workDir, "merged_output.$outExt")

        onEngineModeChanged(task.id, if (NativeTransferBridge.isNativeLoaded) "C++ JNI MUX" else "DASH MUX")

        val initialBytes = (videoFile.takeIf { it.exists() }?.length() ?: 0L) +
            (audioFile.takeIf { it.exists() }?.length() ?: 0L)
        val bytesCount = AtomicLong(initialBytes)
        val startMs = System.currentTimeMillis()
        val lastDbPersistMs = AtomicLong(0L)
        val vClen = ChromiumStreamBridge.extractClenFromUrl(task.url).coerceAtLeast(0L)
        val aClen = ChromiumStreamBridge.extractClenFromUrl(audioUrl).coerceAtLeast(0L)
        val expectedTotal = if (task.totalBytes > 0L) {
            task.totalBytes
        } else {
            (vClen + aClen).takeIf { it > 0L } ?: -1L
        }
        if (task.totalBytes <= 0L && expectedTotal > 0L) {
            runCatching { repository.updateTask(task.copy(totalBytes = expectedTotal)) }
        }

        fun reportTransferProgress(forcePersist: Boolean = false) {
            val tot = bytesCount.get()
            val dtSec = ((System.currentTimeMillis() - startMs) / 1000L).coerceAtLeast(1L)
            val speed = tot / dtSec
            val pct = if (expectedTotal > 0L) {
                ((tot * 85L) / expectedTotal).toInt().coerceIn(2, 85)
            } else {
                ((tot.toDouble() / (tot + 8_000_000.0)) * 80.0).toInt().coerceIn(2, 80)
            }
            onProgressUpdate(tot, speed, pct)
            val now = System.currentTimeMillis()
            val prev = lastDbPersistMs.get()
            if (forcePersist || now - prev >= 350L) {
                if (lastDbPersistMs.compareAndSet(prev, now) || forcePersist) {
                    launch(Dispatchers.IO) {
                        runCatching { repository.updateTaskProgress(task.id, tot, speed) }
                    }
                }
            }
        }

        val vJob = async(Dispatchers.IO) {
            downloadBinaryWithResumeAndRetry(
                taskId = task.id,
                url = task.url,
                sourcePageUrl = task.sourcePageUrl,
                dest = videoFile,
                headers = headers
            ) { delta ->
                bytesCount.addAndGet(delta)
                reportTransferProgress(false)
            }
        }
        val aJob = async(Dispatchers.IO) {
            downloadBinaryWithResumeAndRetry(
                taskId = task.id,
                url = audioUrl,
                sourcePageUrl = task.sourcePageUrl,
                dest = audioFile,
                headers = headers
            ) { delta ->
                bytesCount.addAndGet(delta)
                reportTransferProgress(false)
            }
        }
        vJob.await()
        aJob.await()
        repository.updateTaskProgress(
            task.id,
            bytesCount.get(),
            bytesCount.get() / ((System.currentTimeMillis() - startMs) / 1000L).coerceAtLeast(1L)
        )

        if (NativeTransferBridge.inspectFileMagic(videoFile) == MediaMagicType.HTML ||
            NativeTransferBridge.inspectFileMagic(audioFile) == MediaMagicType.HTML
        ) {
            throw IOException("Server returned HTML page instead of media track")
        }
        if (videoFile.length() < DownloadProber.MIN_VALID_MEDIA_BYTES ||
            audioFile.length() < DownloadProber.MIN_VALID_MEDIA_BYTES
        ) {
            throw IOException("Downloaded track incomplete (${videoFile.length()} B video / ${audioFile.length()} B audio)")
        }

        mediaStudioEngine.remuxFilesToMp4(videoFile, audioFile, mergedFile) { p ->
            val pct = (85 + (p * 15)).toInt().coerceIn(85, 99)
            onProgressUpdate(bytesCount.get(), 0L, pct)
        }

        val finalSize = mergedFile.length().coerceAtLeast(bytesCount.get())
        if (mergedFile.length() < DownloadProber.MIN_VALID_MEDIA_BYTES) {
            throw IOException("Muxed output file too small (${mergedFile.length()} B)")
        }
        val finalName = ensureExtension(task.fileName, outExt)
        val exportedUri = storageExporter.exportCompletedFile(
            tempFile = mergedFile,
            fileName = finalName,
            mimeType = outMime
        )
        runCatching { workDir.deleteRecursively() }
        TransferOutcome(exportedUri, finalSize)
    }

    private suspend fun downloadAndConcatPlaylist(
        playlist: HlsMediaPlaylist,
        destDir: File,
        outputFile: File,
        headers: Map<String, String>,
        sourcePageUrl: String?,
        totalSegments: Int,
        totalBytesDownloaded: AtomicLong,
        completedCount: AtomicLong,
        startTimeMs: Long,
        taskId: Long,
        onProgressUpdate: (Long, Long, Int) -> Unit
    ): File = coroutineScope {
        val aesKeyBytes = playlist.keyUrl?.let { fetchBytes(taskId, it, sourcePageUrl, headers) }
        val initFile = playlist.initSegmentUrl?.let { initUrl ->
            val f = File(destDir, "init.mp4")
            if (!f.exists() || f.length() == 0L) {
                downloadBinaryWithResumeAndRetry(taskId, initUrl, sourcePageUrl, f, headers) {}
            }
            f
        }

        val sem = Semaphore(3)
        val segFiles = playlist.segments.map { seg ->
            async(Dispatchers.IO) {
                sem.withPermit {
                    if (!isActive) throw CancellationException()
                    val segFile = File(destDir, "seg_${seg.index.toString().padStart(5, '0')}.bin")
                    val doneMarker = File(destDir, "seg_${seg.index.toString().padStart(5, '0')}.done")
                    if (!doneMarker.exists() || !segFile.exists() || segFile.length() == 0L) {
                        val rawBytes = fetchBytesWithRetry(taskId, seg.url, sourcePageUrl, destDir, seg.index, headers)
                        val plainBytes = if (aesKeyBytes != null) {
                            decryptAes128(rawBytes, aesKeyBytes, playlist.keyIvHex, seg.index)
                        } else rawBytes
                        NativeTransferBridge.writeChunk(segFile, 0L, plainBytes, plainBytes.size)
                        doneMarker.writeText("ok")
                        totalBytesDownloaded.addAndGet(plainBytes.size.toLong())
                    } else {
                        totalBytesDownloaded.addAndGet(segFile.length())
                    }

                    val done = completedCount.incrementAndGet()
                    val bytesSoFar = totalBytesDownloaded.get()
                    val elapsedSec = ((System.currentTimeMillis() - startTimeMs) / 1000L).coerceAtLeast(1L)
                    val speed = bytesSoFar / elapsedSec
                    val pct = ((done * 90L) / totalSegments.coerceAtLeast(1)).toInt().coerceIn(1, 90)
                    repository.updateTaskProgress(taskId, bytesSoFar, speed)
                    onProgressUpdate(bytesSoFar, speed, pct)
                    segFile
                }
            }
        }.awaitAll()

        FileOutputStream(outputFile).use { out ->
            initFile?.takeIf { it.exists() }?.inputStream()?.use { it.copyTo(out) }
            segFiles.forEach { sf ->
                sf.inputStream().use { it.copyTo(out, bufferSize = 64 * 1024) }
            }
        }
        outputFile
    }

    private fun decryptAes128(
        cipherBytes: ByteArray,
        key: ByteArray,
        ivHex: String?,
        seqIndex: Int
    ): ByteArray {
        val iv = ByteArray(16)
        if (!ivHex.isNullOrBlank()) {
            val clean = ivHex.removePrefix("0x").removePrefix("0X").padStart(32, '0')
            for (i in 0 until 16) {
                iv[i] = clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
        } else {
            iv[12] = ((seqIndex ushr 24) and 0xFF).toByte()
            iv[13] = ((seqIndex ushr 16) and 0xFF).toByte()
            iv[14] = ((seqIndex ushr 8) and 0xFF).toByte()
            iv[15] = (seqIndex and 0xFF).toByte()
        }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(cipherBytes)
    }

    private suspend fun fetchTextResilient(
        taskId: Long,
        url: String,
        sourcePageUrl: String?,
        headers: Map<String, String>
    ): String? {
        if (!UrlSecurityValidator.isSafeNetworkTarget(url)) return null
        return try {
            DownloadProber.executeResilientCall(
                url = url,
                headers = headers,
                primaryClient = okHttpClient
            ).use { resp ->
                if (resp.code in EXPIRED_HTTP_CODES) {
                    throw HttpStreamExpiredException(resp.code, "HTTP ${resp.code} fetching HLS playlist")
                }
                if (resp.isSuccessful) resp.body?.string() else null
            }
        } catch (exp: HttpStreamExpiredException) {
            val bridge = chromiumStreamBridge ?: throw exp
            onEngineModeChanged(taskId, "CHROMIUM BRIDGE")
            bridge.fetchTextViaChromium(url, sourcePageUrl, headers)
        }
    }

    private suspend fun fetchBytes(
        taskId: Long,
        url: String,
        sourcePageUrl: String?,
        headers: Map<String, String>
    ): ByteArray? {
        if (!UrlSecurityValidator.isSafeNetworkTarget(url)) return null
        val direct = runCatching {
            DownloadProber.executeResilientCall(
                url = url,
                headers = headers,
                primaryClient = okHttpClient
            ).use { resp ->
                if (resp.isSuccessful) resp.body?.bytes() else null
            }
        }.getOrNull()
        if (direct != null) return direct
        val bridge = chromiumStreamBridge ?: return null
        onEngineModeChanged(taskId, "CHROMIUM BRIDGE")
        val tmp = storageExporter.resolveConfinedFile(storageExporter.partialDir(), "key_${taskId}_${System.nanoTime()}.bin")
        return runCatching {
            bridge.downloadUrlToFile(url, sourcePageUrl, tmp, headers)
            tmp.readBytes()
        }.also {
            runCatching { tmp.delete() }
        }.getOrNull()
    }

    private suspend fun fetchBytesWithRetry(
        taskId: Long,
        url: String,
        sourcePageUrl: String?,
        workDir: File,
        segIndex: Int,
        headers: Map<String, String>
    ): ByteArray {
        if (!UrlSecurityValidator.isSafeNetworkTarget(url)) {
            throw IOException("Blocked restricted HLS segment URL")
        }
        var lastErr: Exception? = null
        repeat(3) { attempt ->
            if (!currentCoroutineContext().isActive) throw CancellationException()
            try {
                DownloadProber.executeResilientCall(
                    url = url,
                    headers = headers,
                    primaryClient = okHttpClient
                ).use { resp ->
                    if (resp.code in EXPIRED_HTTP_CODES) {
                        throw HttpStreamExpiredException(resp.code, "HTTP ${resp.code} on HLS segment")
                    }
                    if (!resp.isSuccessful) throw IOException("HTTP ${resp.code} on segment")
                    return resp.body?.bytes() ?: throw IOException("Empty segment body")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (exp: HttpStreamExpiredException) {
                val bridge = chromiumStreamBridge ?: throw exp
                onEngineModeChanged(taskId, "CHROMIUM BRIDGE")
                val segTmp = File(workDir, "bridge_seg_$segIndex.tmp")
                return try {
                    bridge.downloadUrlToFile(url, sourcePageUrl, segTmp, headers)
                    segTmp.readBytes()
                } finally {
                    runCatching { segTmp.delete() }
                }
            } catch (e: Exception) {
                lastErr = e
                kotlinx.coroutines.delay(400L * (attempt + 1))
            }
        }
        throw lastErr ?: IOException("Failed to fetch HLS segment")
    }

    private suspend fun downloadBinaryWithResumeAndRetry(
        taskId: Long,
        url: String,
        sourcePageUrl: String?,
        dest: File,
        headers: Map<String, String>,
        onChunkBytes: (Long) -> Unit
    ) {
        if (!UrlSecurityValidator.isSafeNetworkTarget(url)) {
            throw IOException("Blocked restricted media track URL")
        }
        var lastError: Exception? = null
        repeat(3) { attempt ->
            if (!currentCoroutineContext().isActive) throw CancellationException()
            try {
                while (true) {
                    if (!currentCoroutineContext().isActive) throw CancellationException()
                    val existingBytes = if (dest.exists()) dest.length() else 0L
                    val rangeHeader = if (existingBytes > 0L) "bytes=$existingBytes-" else null

                    var needsNextChunk = false
                    DownloadProber.executeResilientCall(
                        url = url,
                        headers = headers,
                        rangeHeader = rangeHeader,
                        includeChunkedFallback = existingBytes == 0L,
                        primaryClient = okHttpClient
                    ).use { resp ->
                        if (resp.code == 416) {
                            if (existingBytes >= 64L) return
                            dest.delete()
                            throw IOException("HTTP 416 empty range mismatch")
                        }
                        if (resp.code in EXPIRED_HTTP_CODES) {
                            throw HttpStreamExpiredException(resp.code, "HTTP ${resp.code} downloading track")
                        }
                        if (!resp.isSuccessful && resp.code != 206) {
                            throw IOException("HTTP ${resp.code} downloading track")
                        }
                        val contentType = resp.header("Content-Type").orEmpty().lowercase()
                        if (DownloadProber.isNonMediaContentType(contentType)) {
                            if (dest.exists() && dest.length() == 0L) dest.delete()
                            throw IOException("Server returned non-media content ($contentType) instead of media track")
                        }

                        val body = resp.body ?: throw IOException("Empty track body")
                        var writeOffset = if (resp.code == 206 && existingBytes > 0L) existingBytes else {
                            if (dest.exists() && existingBytes > 0L) dest.delete()
                            0L
                        }
                        var checkedHeaderMagic = writeOffset > 0L

                        body.byteStream().use { input ->
                            val buf = ByteArray(32 * 1024)
                            var read: Int
                            while (currentCoroutineContext().isActive) {
                                read = input.read(buf)
                                if (read == -1) break
                                if (!checkedHeaderMagic && read > 0) {
                                    checkedHeaderMagic = true
                                    if (NativeTransferBridge.inspectHeaderMagic(buf, read) == MediaMagicType.HTML) {
                                        dest.delete()
                                        throw IOException("Server returned HTML page instead of media stream")
                                    }
                                }
                                val written = NativeTransferBridge.writeChunk(dest, writeOffset, buf, read)
                                if (written < 0L) throw IOException("Native C++ chunk write error ($written)")
                                writeOffset += written
                                onChunkBytes(written)
                            }
                            if (!currentCoroutineContext().isActive) throw CancellationException()
                        }

                        if (responseIsPartialWithRemaining(resp, dest)) {
                            needsNextChunk = true
                        }
                    }

                    if (!needsNextChunk) {
                        return
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (exp: HttpStreamExpiredException) {
                val bridge = chromiumStreamBridge ?: throw exp
                onEngineModeChanged(taskId, "CHROMIUM BRIDGE")
                val prevLen = if (dest.exists()) dest.length() else 0L
                if (prevLen > 0L) {
                    onChunkBytes(-prevLen)
                }
                if (dest.exists()) dest.delete()
                val expectedLen = ChromiumStreamBridge.extractClenFromUrl(url)
                bridge.downloadUrlToFile(
                    url = url,
                    sourcePageUrl = sourcePageUrl,
                    destFile = dest,
                    headers = headers,
                    offsetStart = 0L,
                    expectedTotalBytes = expectedLen,
                    preferQueryRange = url.contains("googlevideo.com", ignoreCase = true),
                    requireMinMediaBytes = true
                ) { delta, _, _ ->
                    onChunkBytes(delta)
                }
                return
            } catch (e: Exception) {
                lastError = e
                kotlinx.coroutines.delay(650L * (attempt + 1))
            }
        }
        throw lastError ?: IOException("Failed to download media track")
    }

    private fun responseIsPartialWithRemaining(resp: okhttp3.Response, dest: File): Boolean {
        if (resp.code != 206) return false
        val rangeMeta = parseContentRangeWindow(resp.header("Content-Range")) ?: return false
        return rangeMeta.second > 0L &&
            (rangeMeta.first + 1L) < rangeMeta.second &&
            dest.length() < rangeMeta.second
    }

    /** Returns Pair(rangeEndInclusive, totalBytes) if parseable from `Content-Range: bytes X-Y/TOTAL`. */
    private fun parseContentRangeWindow(header: String?): Pair<Long, Long>? {
        if (header.isNullOrBlank()) return null
        val match = Regex("bytes\\s+\\d+-(\\d+)/(\\d+)", RegexOption.IGNORE_CASE).find(header) ?: return null
        val end = match.groupValues.getOrNull(1)?.toLongOrNull() ?: return null
        val total = match.groupValues.getOrNull(2)?.toLongOrNull() ?: return null
        return end to total
    }

    private fun ensureExtension(name: String, ext: String): String {
        val base = name.substringBeforeLast('.').ifBlank { "gn_media_${System.currentTimeMillis()}" }
        return "$base.$ext"
    }

    companion object {
        val EXPIRED_HTTP_CODES = setOf(401, 403, 410)
    }
}
