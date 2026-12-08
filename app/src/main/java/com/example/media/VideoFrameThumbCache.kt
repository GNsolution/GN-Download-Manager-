package com.example.media

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.example.download.DownloadProber
import com.example.security.UrlSecurityValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class LocalMediaMetadata(
    val thumbnail: ImageBitmap?,
    val durationMs: Long,
    val width: Int,
    val height: Int
) {
    val resolutionLabel: String?
        get() = when {
            height >= 2160 -> "4K"
            height >= 1440 -> "1440p"
            height >= 1080 -> "1080p"
            height >= 720 -> "720p"
            height >= 480 -> "480p"
            height >= 360 -> "360p"
            height > 0 -> "${height}p"
            else -> null
        }
}

/**
 * Extracts and caches video keyframes + duration/resolution metadata for both remote Discover
 * previews and local MX-style downloaded media library cards.
 */
object VideoFrameThumbCache {
    private val cache = LruCache<String, ImageBitmap>(32)
    private val localCache = LruCache<String, LocalMediaMetadata>(64)

    fun getCached(videoUrl: String): ImageBitmap? = cache.get(videoUrl)

    fun getLocalCached(uriString: String): LocalMediaMetadata? = localCache.get(uriString)

    suspend fun loadFrame(
        videoUrl: String,
        headers: Map<String, String> = emptyMap()
    ): ImageBitmap? {
        cache.get(videoUrl)?.let { return it }
        if (!UrlSecurityValidator.isSafeNetworkTarget(videoUrl)) return null

        return withContext(Dispatchers.IO) {
            kotlinx.coroutines.withTimeoutOrNull(4_500L) {
                runCatching {
                    val retriever = MediaMetadataRetriever()
                    try {
                        val lowerUrl = videoUrl.lowercase()
                        val mergedHeaders = buildMap {
                            put(
                                "User-Agent",
                                if (lowerUrl.contains("wikimedia.org")) {
                                    "GNDownloadManager/1.0 (https://commons.wikimedia.org; Android Media3)"
                                } else {
                                    DownloadProber.CHROME_DESKTOP_UA
                                }
                            )
                            if (lowerUrl.contains("archive.org")) {
                                put("Referer", "https://archive.org/")
                            }
                            headers.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) put(k, v) }
                        }
                        retriever.setDataSource(videoUrl, mergedHeaders)
                        val frame: Bitmap? = retriever.getFrameAtTime(
                            2_000_000L,
                            MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                        ) ?: retriever.frameAtTime
                        frame?.let { bmp ->
                            scaleBitmap(bmp, 640).asImageBitmap().also { img ->
                                cache.put(videoUrl, img)
                            }
                        }
                    } finally {
                        runCatching { retriever.release() }
                    }
                }.getOrNull()
            }
        }
    }

    suspend fun loadLocalMediaInfo(
        context: Context,
        uriString: String,
        isVideo: Boolean
    ): LocalMediaMetadata? {
        if (uriString.isBlank()) return null
        localCache.get(uriString)?.let { return it }
        val parsedUri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return null
        val scheme = parsedUri.scheme?.lowercase().orEmpty()
        if (scheme != "content" && scheme != "file") return null

        val appContext = context.applicationContext
        return withContext(Dispatchers.IO) {
            runCatching {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(appContext, parsedUri)
                    val dur = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                        ?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                    val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                        ?.toIntOrNull()?.coerceAtLeast(0) ?: 0
                    val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                        ?.toIntOrNull()?.coerceAtLeast(0) ?: 0

                    val thumbImg = if (isVideo) {
                        val targetUs = if (dur > 4_000L) (dur * 250L).coerceAtMost(3_000_000L) else 1_000_000L
                        val bmp: Bitmap? = retriever.getFrameAtTime(
                            targetUs,
                            MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                        ) ?: retriever.frameAtTime
                        bmp?.let { scaleBitmap(it, 480).asImageBitmap() }
                    } else null

                    LocalMediaMetadata(
                        thumbnail = thumbImg,
                        durationMs = dur,
                        width = w,
                        height = h
                    ).also { meta ->
                        localCache.put(uriString, meta)
                    }
                } finally {
                    runCatching { retriever.release() }
                }
            }.getOrNull()
        }
    }

    private fun scaleBitmap(bmp: Bitmap, maxWidth: Int): Bitmap {
        if (bmp.width <= maxWidth || bmp.width <= 0) return bmp
        val h = ((bmp.height.toFloat() / bmp.width.toFloat()) * maxWidth).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bmp, maxWidth, h, true).also {
            if (it !== bmp) bmp.recycle()
        }
    }
}
