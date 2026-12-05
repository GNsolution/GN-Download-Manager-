package com.example.download

import com.example.data.db.DownloadStatus
import com.example.data.db.DownloadTaskEntity
import com.example.data.repo.DownloadRepository
import com.example.media.AndroidMediaStudioEngine
import com.example.media.HlsMediaPlaylist
import com.example.media.ManifestParser
import com.example.security.UrlSecurityValidator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

import kotlinx.coroutines.currentCoroutineContext

data class TransferOutcome(
    val outputUri: android.net.Uri,
    val finalSizeBytes: Long
)

class HlsAndSplitTransferExecutor(
    private val okHttpClient: OkHttpClient,
    private val repository: DownloadRepository,
    private val storageExporter: StorageExporter,
    private val mediaStudioEngine: AndroidMediaStudioEngine
) {

    suspend fun executeHlsMerge(
        task: DownloadTaskEntity,
        headers: Map<String, String>,
        onProgressUpdate: (downloadedBytes: Long, speedBps: Long, percent: Int) -> Unit
    ): TransferOutcome = coroutineScope {
        val workDir = storageExporter.resolveConfinedFile(storageExporter.partialDir(), "hls_work_${task.id}").apply { mkdirs() }
        val isAudioOnly = task.mimeType.startsWith("audio/")

        // 1. Resolve playlist (dereference master playlist if needed)
        var targetPlaylistUrl = task.url
        var playlistText = fetchText(targetPlaylistUrl, headers)
            ?: throw IOException("Failed to fetch HLS playlist.")

        if (ManifestParser.isHlsMasterPlaylist(playlistText)) {
            val variants = ManifestParser.parseHlsMasterPlaylist(targetPlaylistUrl, playlistText, headers)
            val chosen = variants.firstOrNull { it.isAudioOnly == isAudioOnly }
                ?: variants.firstOrNull()
                ?: throw IOException("No playable HLS variants found in master playlist.")
            targetPlaylistUrl = chosen.videoUrl
            playlistText = fetchText(targetPlaylistUrl, headers)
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
            fetchText(aUrl, headers)?.let { ManifestParser.parseHlsMediaPlaylist(aUrl, it) }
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

        val finalSize = finalLocal.length().coerceAtLeast(totalBytesDownloaded.get()).coerceAtLeast(1L)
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

        val initialBytes = (videoFile.takeIf { it.exists() }?.length() ?: 0L) +
            (audioFile.takeIf { it.exists() }?.length() ?: 0L)
        val bytesCount = AtomicLong(initialBytes)
        val startMs = System.currentTimeMillis()
        val lastDbPersistMs = AtomicLong(0L)
        val expectedTotal = task.totalBytes

        suspend fun reportTransferProgress(forcePersist: Boolean = false) {
            val tot = bytesCount.get()
            val dtSec = ((System.currentTimeMillis() - startMs) / 1000L).coerceAtLeast(1L)
            val speed = tot / dtSec
            val pct = if (expectedTotal > 0L) {
                ((tot * 85L) / expectedTotal).toInt().coerceIn(2, 85)
            } else 45
            onProgressUpdate(tot, speed, pct)
            val now = System.currentTimeMillis()
            val prev = lastDbPersistMs.get()
            if (forcePersist || now - prev >= 350L) {
                if (lastDbPersistMs.compareAndSet(prev, now) || forcePersist) {
                    repository.updateTaskProgress(task.id, tot, speed)
                }
            }
        }

        val vJob = async(Dispatchers.IO) {
            downloadBinaryWithResumeAndRetry(task.url, videoFile, headers) { delta ->
                bytesCount.addAndGet(delta)
                reportTransferProgress(false)
            }
        }
        val aJob = async(Dispatchers.IO) {
            downloadBinaryWithResumeAndRetry(audioUrl, audioFile, headers) { delta ->
                bytesCount.addAndGet(delta)
                reportTransferProgress(false)
            }
        }
        vJob.await()
        aJob.await()
        reportTransferProgress(true)

        mediaStudioEngine.remuxFilesToMp4(videoFile, audioFile, mergedFile) { p ->
            val pct = (85 + (p * 15)).toInt().coerceIn(85, 99)
            onProgressUpdate(bytesCount.get(), 0L, pct)
        }

        val finalSize = mergedFile.length().coerceAtLeast(bytesCount.get()).coerceAtLeast(1L)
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
        totalSegments: Int,
        totalBytesDownloaded: AtomicLong,
        completedCount: AtomicLong,
        startTimeMs: Long,
        taskId: Long,
        onProgressUpdate: (Long, Long, Int) -> Unit
    ): File = coroutineScope {
        val aesKeyBytes = playlist.keyUrl?.let { fetchBytes(it, headers) }
        val initFile = playlist.initSegmentUrl?.let { initUrl ->
            val f = File(destDir, "init.mp4")
            if (!f.exists() || f.length() == 0L) {
                downloadBinaryWithResumeAndRetry(initUrl, f, headers) {}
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
                        val rawBytes = fetchBytesWithRetry(seg.url, headers)
                        val plainBytes = if (aesKeyBytes != null) {
                            decryptAes128(rawBytes, aesKeyBytes, playlist.keyIvHex, seg.index)
                        } else rawBytes
                        segFile.writeBytes(plainBytes)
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

    private fun fetchText(url: String, headers: Map<String, String>): String? {
        if (!UrlSecurityValidator.isSafeNetworkTarget(url)) return null
        return runCatching {
            val req = buildRequest(url, headers)
            okHttpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        }.getOrNull()
    }

    private fun fetchBytes(url: String, headers: Map<String, String>): ByteArray? {
        if (!UrlSecurityValidator.isSafeNetworkTarget(url)) return null
        return runCatching {
            val req = buildRequest(url, headers)
            okHttpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.bytes() else null
            }
        }.getOrNull()
    }

    private suspend fun fetchBytesWithRetry(url: String, headers: Map<String, String>): ByteArray {
        if (!UrlSecurityValidator.isSafeNetworkTarget(url)) {
            throw IOException("Blocked restricted HLS segment URL")
        }
        var lastErr: Exception? = null
        repeat(3) { attempt ->
            if (!currentCoroutineContext().isActive) throw CancellationException()
            try {
                val req = buildRequest(url, headers)
                okHttpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw IOException("HTTP ${resp.code} on segment")
                    return resp.body?.bytes() ?: throw IOException("Empty segment body")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                lastErr = e
                kotlinx.coroutines.delay(400L * (attempt + 1))
            }
        }
        throw lastErr ?: IOException("Failed to fetch HLS segment")
    }

    private suspend fun downloadBinaryWithResumeAndRetry(
        url: String,
        dest: File,
        headers: Map<String, String>,
        onChunkBytes: suspend (Long) -> Unit
    ) {
        if (!UrlSecurityValidator.isSafeNetworkTarget(url)) {
            throw IOException("Blocked restricted media track URL")
        }
        var lastError: Exception? = null
        repeat(3) { attempt ->
            if (!currentCoroutineContext().isActive) throw CancellationException()
            try {
                val existingBytes = if (dest.exists()) dest.length() else 0L
                val rb = Request.Builder()
                    .url(url)
                    .header("User-Agent", headers["User-Agent"] ?: DownloadProber.DESKTOP_UA)
                    .header("Accept", "*/*")
                headers.forEach { (k, v) ->
                    if (k.isNotBlank() && v.isNotBlank() && !k.equals("User-Agent", true)) {
                        rb.header(k, v)
                    }
                }
                if (existingBytes > 0L) {
                    rb.header("Range", "bytes=$existingBytes-")
                }

                okHttpClient.newCall(rb.build()).execute().use { resp ->
                    if (resp.code == 416 && existingBytes > 0L) {
                        // Already completely downloaded
                        return
                    }
                    if (!resp.isSuccessful && resp.code != 206) {
                        throw IOException("HTTP ${resp.code} downloading track")
                    }
                    val body = resp.body ?: throw IOException("Empty track body")
                    val appendMode = resp.code == 206 && existingBytes > 0L
                    FileOutputStream(dest, appendMode).use { out ->
                        body.byteStream().use { input ->
                            val buf = ByteArray(32 * 1024)
                            var read: Int
                            while (currentCoroutineContext().isActive) {
                                read = input.read(buf)
                                if (read == -1) break
                                out.write(buf, 0, read)
                                onChunkBytes(read.toLong())
                            }
                            if (!currentCoroutineContext().isActive) throw CancellationException()
                        }
                    }
                }
                return
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                lastError = e
                kotlinx.coroutines.delay(650L * (attempt + 1))
            }
        }
        throw lastError ?: IOException("Failed to download media track")
    }

    private fun buildRequest(url: String, headers: Map<String, String>): Request {
        val rb = Request.Builder()
            .url(url)
            .header("User-Agent", headers["User-Agent"] ?: DownloadProber.DESKTOP_UA)
            .header("Accept", "*/*")
        headers.forEach { (k, v) ->
            if (k.isNotBlank() && v.isNotBlank() && !k.equals("User-Agent", true)) {
                rb.header(k, v)
            }
        }
        return rb.build()
    }

    private fun ensureExtension(name: String, ext: String): String {
        val base = name.substringBeforeLast('.').ifBlank { "gn_media_${System.currentTimeMillis()}" }
        return "$base.$ext"
    }
}

