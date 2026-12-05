package com.example.media

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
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
        customHeaders: Map<String, String> = emptyMap()
    ): DefaultDataSource.Factory {
        val mergedHeaders = buildMap {
            put("Accept", "*/*")
            put("Accept-Language", "en-US,en;q=0.9")
            customHeaders.forEach { (k, v) ->
                if (k.isNotBlank() && v.isNotBlank() && !k.equals("User-Agent", ignoreCase = true)) {
                    put(k, v)
                }
            }
        }
        val userAgent = customHeaders.entries
            .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
            ?.value
            ?.takeIf { it.isNotBlank() }
            ?: DownloadProber.DESKTOP_UA

        val httpDataSourceFactory = OkHttpDataSource.Factory(DownloadProber.defaultOkHttpClient())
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
        customHeaders: Map<String, String> = emptyMap()
    ): MediaSource {
        val mediaSourceFactory = DefaultMediaSourceFactory(createDataSourceFactory(context, customHeaders))
        val videoSource = mediaSourceFactory.createMediaSource(MediaItem.fromUri(Uri.parse(videoUrl)))
        if (audioUrl.isNullOrBlank()) return videoSource
        val audioSource = mediaSourceFactory.createMediaSource(MediaItem.fromUri(Uri.parse(audioUrl)))
        return MergingMediaSource(true, videoSource, audioSource)
    }
}
