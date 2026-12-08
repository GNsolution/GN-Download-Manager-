package com.example.media

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import com.example.download.DownloadProber

object GnPlayerFactory {

    @OptIn(UnstableApi::class)
    private fun createDataSourceFactory(
        context: Context,
        customHeaders: Map<String, String> = emptyMap(),
        targetUrl: String? = null
    ): DefaultDataSource.Factory {
        val cleanedHeaders = if (!targetUrl.isNullOrBlank() && DownloadProber.isSignedCdnUrl(targetUrl)) {
            DownloadProber.sanitizeCdnHeaders(
                url = targetUrl,
                headers = customHeaders,
                stripCookies = targetUrl.contains("googlevideo.com", ignoreCase = true)
            )
        } else {
            customHeaders
        }

        val mergedHeaders = buildMap {
            put("Accept", "*/*")
            put("Accept-Language", "en-US,en;q=0.9")
            cleanedHeaders.forEach { (k, v) ->
                if (k.isNotBlank() && v.isNotBlank() && !k.equals("User-Agent", ignoreCase = true)) {
                    put(k, v)
                }
            }
        }
        val userAgent = cleanedHeaders.entries
            .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
            ?.value
            ?.takeIf { it.isNotBlank() }
            ?: DownloadProber.DESKTOP_UA

        val httpDataSourceFactory = OkHttpDataSource.Factory(DownloadProber.playbackOkHttpClient())
            .setUserAgent(userAgent)
            .setDefaultRequestProperties(mergedHeaders)

        return DefaultDataSource.Factory(context, httpDataSourceFactory)
    }

    @OptIn(UnstableApi::class)
    fun createExoPlayer(
        context: Context,
        customHeaders: Map<String, String> = emptyMap()
    ): ExoPlayer {
        val mediaSourceFactory = DefaultMediaSourceFactory(createDataSourceFactory(context, customHeaders))
        return ExoPlayer.Builder(context)
            .setMediaSourceFactory(mediaSourceFactory)
            .build()
    }

    @OptIn(UnstableApi::class)
    fun buildMediaSource(
        context: Context,
        videoUrl: String,
        audioUrl: String? = null,
        customHeaders: Map<String, String> = emptyMap(),
        mimeType: String? = null
    ): MediaSource {
        val mediaSourceFactory = DefaultMediaSourceFactory(
            createDataSourceFactory(context, customHeaders, targetUrl = videoUrl)
        )
        val videoItem = buildMediaItem(videoUrl, mimeType)
        val videoSource = mediaSourceFactory.createMediaSource(videoItem)
        if (audioUrl.isNullOrBlank()) return videoSource
        val audioSource = mediaSourceFactory.createMediaSource(buildMediaItem(audioUrl, null))
        return MergingMediaSource(true, videoSource, audioSource)
    }

    private fun buildMediaItem(url: String, explicitMime: String?): MediaItem {
        val lowerUrl = url.lowercase()
        val lowerMime = explicitMime?.lowercase().orEmpty()
        val resolvedMime = when {
            lowerUrl.contains(".m3u8") || lowerUrl.contains("mpegurl") ||
                lowerUrl.contains("/hls_variant/") || lowerMime.contains("mpegurl") ->
                MimeTypes.APPLICATION_M3U8
            lowerUrl.contains(".mpd") || lowerUrl.contains("dash+xml") || lowerMime.contains("dash+xml") ->
                MimeTypes.APPLICATION_MPD
            else -> null
        }
        return MediaItem.Builder()
            .setUri(Uri.parse(url))
            .apply {
                if (resolvedMime != null) setMimeType(resolvedMime)
            }
            .build()
    }
}
