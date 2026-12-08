package com.example.ui.components

import android.annotation.SuppressLint
import android.net.Uri
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Hd
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.SubcomposeAsyncImage
import com.example.browser.DetectorAssetLoader
import com.example.browser.GnMediaJsBridge
import com.example.browser.SnifferUrlMatcher
import com.example.data.feed.MediaDownloadOption
import com.example.data.feed.ResolvedPlaybackMedia
import com.example.media.GnPlayerFactory
import com.example.media.PlaybackProgressStore
import com.example.security.UrlSecurityValidator
import com.example.ui.theme.gnColors
import com.example.util.FormatUtils
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.sin

private val SPEED_STEPS = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

private enum class AspectResizeMode(val label: String, val resizeMode: Int) {
    FIT("Fit", AspectRatioFrameLayout.RESIZE_MODE_FIT),
    CROP("Crop", AspectRatioFrameLayout.RESIZE_MODE_ZOOM),
    STRETCH("Fill", AspectRatioFrameLayout.RESIZE_MODE_FILL)
}

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@OptIn(UnstableApi::class)
@Composable
fun MediaPlayerSheet(
    media: ResolvedPlaybackMedia,
    defaultPlaybackSpeed: Float = 1.0f,
    playlist: List<ResolvedPlaybackMedia> = emptyList(),
    onSelectPlaylistItem: ((ResolvedPlaybackMedia) -> Unit)? = null,
    onDismiss: () -> Unit,
    onDownloadOption: ((MediaDownloadOption?) -> Unit)? = null,
    onOpenInBrowser: ((String) -> Unit)? = null
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var activeUrl by remember(media.url) { mutableStateOf(media.url) }
    var selectedOption by remember(media.url) {
        mutableStateOf(media.qualityOptions.firstOrNull { it.url == media.url } ?: media.qualityOptions.firstOrNull())
    }
    var activeAudioUrl by remember(media.url) {
        mutableStateOf((media.qualityOptions.firstOrNull { it.url == media.url } ?: media.qualityOptions.firstOrNull())?.audioUrl)
    }
    var activeHeaders by remember(media.url) {
        mutableStateOf(
            (media.qualityOptions.firstOrNull { it.url == media.url }?.headers?.ifEmpty { media.headers })
                ?: media.headers
        )
    }
    var activeIsAudio by remember(media.url) { mutableStateOf(media.isAudioOnly) }
    var activeMimeType by remember(media.url) {
        mutableStateOf(
            (media.qualityOptions.firstOrNull { it.url == media.url } ?: media.qualityOptions.firstOrNull())?.mimeType
                ?: media.mimeType
        )
    }
    var activeLabel by remember(media.url) { mutableStateOf(media.subtitle) }

    val failedUrls = remember(media.url) { mutableStateListOf<String>() }

    val exoPlayer = remember(context, media.url, media.headers) {
        GnPlayerFactory.createExoPlayer(context, media.headers).apply {
            val audioAttrs = AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(if (media.isAudioOnly) C.AUDIO_CONTENT_TYPE_MUSIC else C.AUDIO_CONTENT_TYPE_MOVIE)
                .build()
            setAudioAttributes(audioAttrs, true)
            playWhenReady = true
        }
    }

    var isPlaying by remember { mutableStateOf(false) }
    var isBuffering by remember { mutableStateOf(true) }
    var currentPosMs by remember { mutableLongStateOf(0L) }
    var bufferedPosMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var isSeeking by remember { mutableStateOf(false) }
    var seekSliderPos by remember { mutableFloatStateOf(0f) }
    var speedIndex by remember(defaultPlaybackSpeed) {
        val idx = SPEED_STEPS.indexOfFirst { abs(it - defaultPlaybackSpeed) < 0.05f }
        mutableIntStateOf(if (idx >= 0) idx else 2)
    }
    var isMuted by remember { mutableStateOf(false) }
    var isLooping by remember { mutableStateOf(false) }
    var isFullscreen by remember { mutableStateOf(false) }
    var isLocked by remember { mutableStateOf(false) }
    var showUnlockHint by remember { mutableStateOf(false) }
    var aspectMode by remember { mutableStateOf(AspectResizeMode.FIT) }
    var seekFeedbackLabel by remember { mutableStateOf<String?>(null) }
    var showAspectBadge by remember { mutableStateOf(false) }
    var showQualityMenu by remember { mutableStateOf(false) }
    var videoWidth by remember { mutableIntStateOf(0) }
    var videoHeight by remember { mutableIntStateOf(0) }
    var hasRenderedFirstFrame by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var useWebFallback by remember(media.url, media.preferWebFallback) {
        mutableStateOf(media.preferWebFallback)
    }
    var fallbackWebView by remember(media.url) { mutableStateOf<WebView?>(null) }
    var webIsPlaying by remember(media.url) { mutableStateOf(true) }
    var capturedFallbackOption by remember(media.url) { mutableStateOf<MediaDownloadOption?>(null) }
    var resumePositionOnSwitch by remember { mutableLongStateOf(0L) }
    val effectiveIsPlaying = if (useWebFallback) webIsPlaying else isPlaying

    val currentIndex = remember(playlist, media.url) {
        playlist.indexOfFirst { it.url == media.url }
    }
    val previousItem = if (currentIndex > 0) playlist[currentIndex - 1] else null
    val nextItem = if (currentIndex in 0 until playlist.lastIndex) playlist[currentIndex + 1] else null

    LaunchedEffect(seekFeedbackLabel) {
        if (seekFeedbackLabel != null) {
            delay(750L)
            seekFeedbackLabel = null
        }
    }
    LaunchedEffect(showAspectBadge) {
        if (showAspectBadge) {
            delay(1000L)
            showAspectBadge = false
        }
    }
    LaunchedEffect(showUnlockHint) {
        if (showUnlockHint) {
            delay(1800L)
            showUnlockHint = false
        }
    }

    fun persistProgress() {
        val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
        val dur = exoPlayer.duration.coerceAtLeast(0L)
        if (dur > 0L || pos > 0L) {
            PlaybackProgressStore.savePosition(context, media.url, pos, dur)
        }
    }

    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                if (!playing) persistProgress()
            }

            override fun onRenderedFirstFrame() {
                hasRenderedFirstFrame = true
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_READY) {
                    durationMs = exoPlayer.duration.coerceAtLeast(0L)
                } else if (playbackState == Player.STATE_ENDED) {
                    PlaybackProgressStore.savePosition(context, media.url, durationMs, durationMs)
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                videoWidth = videoSize.width
                videoHeight = videoSize.height
            }

            override fun onPlayerError(error: PlaybackException) {
                if (activeUrl !in failedUrls) {
                    failedUrls += activeUrl
                }
                val fallback = media.qualityOptions.firstOrNull { opt ->
                    opt.url != activeUrl && opt.url !in failedUrls
                }
                if (fallback != null) {
                    selectedOption = fallback
                    activeIsAudio = fallback.isAudioOnly
                    activeMimeType = fallback.mimeType
                    activeLabel = fallback.label
                    activeHeaders = fallback.headers.ifEmpty { media.headers }
                    activeAudioUrl = fallback.audioUrl
                    activeUrl = fallback.url
                    return
                }
                val classified = com.example.util.AppErrorHandler.record("Media Player", error)
                val webTarget = (media.sourcePageUrl ?: activeUrl).trim()
                if (webTarget.startsWith("http://") || webTarget.startsWith("https://")) {
                    isBuffering = false
                    errorMessage = null
                    useWebFallback = true
                    exoPlayer.pause()
                    return
                }
                isBuffering = false
                errorMessage = classified.toCompactMessage()
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            persistProgress()
            exoPlayer.removeListener(listener)
            exoPlayer.release()
        }
    }

    LaunchedEffect(activeUrl, activeAudioUrl, useWebFallback) {
        if (useWebFallback) {
            exoPlayer.pause()
            isBuffering = false
            return@LaunchedEffect
        }
        errorMessage = null
        isBuffering = true
        hasRenderedFirstFrame = false
        videoWidth = 0
        videoHeight = 0
        val savedResume = PlaybackProgressStore.getResumePosition(context, activeUrl)
        val initialSeek = if (resumePositionOnSwitch > 0L) resumePositionOnSwitch else savedResume
        resumePositionOnSwitch = 0L

        val source = GnPlayerFactory.buildMediaSource(
            context = context,
            videoUrl = activeUrl,
            audioUrl = activeAudioUrl,
            customHeaders = activeHeaders,
            mimeType = activeMimeType
        )
        exoPlayer.setMediaSource(source)
        exoPlayer.setPlaybackSpeed(SPEED_STEPS[speedIndex])
        exoPlayer.prepare()
        if (initialSeek > 0L) {
            exoPlayer.seekTo(initialSeek)
        }
        exoPlayer.playWhenReady = true
    }

    LaunchedEffect(exoPlayer, isPlaying, useWebFallback, fallbackWebView) {
        var tick = 0
        while (true) {
            if (useWebFallback) {
                val wv = fallbackWebView
                if (wv != null && !isSeeking) {
                    wv.evaluateJavascript(
                        "(function(){var m=document.querySelector('video,audio');if(!m)return '';return Math.round((m.currentTime||0)*1000)+'|'+Math.round((m.duration||0)*1000)+'|'+(m.paused?'0':'1');})();"
                    ) { raw ->
                        val cleaned = raw?.trim()?.removeSurrounding("\"") ?: return@evaluateJavascript
                        val parts = cleaned.split('|')
                        if (parts.size == 3) {
                            val pMs = parts[0].toLongOrNull()
                            val dMs = parts[1].toLongOrNull()
                            if (pMs != null && pMs >= 0L) currentPosMs = pMs
                            if (dMs != null && dMs > 0L) durationMs = dMs
                            webIsPlaying = parts[2] == "1"
                        }
                    }
                }
                delay(500L)
            } else {
                if (!isSeeking) {
                    currentPosMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                    bufferedPosMs = exoPlayer.bufferedPosition.coerceAtLeast(0L)
                    val dur = exoPlayer.duration
                    if (dur > 0L) durationMs = dur
                    if (isPlaying && tick % 8 == 0 && (currentPosMs > 0L || durationMs > 0L)) {
                        PlaybackProgressStore.savePosition(context, media.url, currentPosMs, durationMs)
                    }
                    tick++
                }
                delay(250L)
            }
        }
    }

    fun seekBy(deltaMs: Long, label: String) {
        if (useWebFallback) {
            val deltaSec = deltaMs / 1000.0
            fallbackWebView?.evaluateJavascript(
                "document.querySelectorAll('video,audio').forEach(function(v){v.currentTime=Math.max(0,(v.currentTime||0)+($deltaSec));});",
                null
            )
            seekFeedbackLabel = label
            return
        }
        val maxPos = if (durationMs > 0L) durationMs else Long.MAX_VALUE
        val target = (exoPlayer.currentPosition + deltaMs).coerceIn(0L, maxPos)
        exoPlayer.seekTo(target)
        currentPosMs = target
        seekFeedbackLabel = label
    }

    fun toggleMute() {
        isMuted = !isMuted
        exoPlayer.volume = if (isMuted) 0f else 1f
        if (useWebFallback) {
            fallbackWebView?.evaluateJavascript(
                "document.querySelectorAll('video,audio').forEach(function(v){v.muted=${isMuted};});",
                null
            )
        }
    }

    fun togglePlayPause() {
        if (useWebFallback) {
            val next = !webIsPlaying
            webIsPlaying = next
            val js = if (next) {
                "document.querySelectorAll('video,audio').forEach(function(v){v.muted=${isMuted};var p=v.play();if(p&&p.catch)p.catch(function(){});});"
            } else {
                "document.querySelectorAll('video,audio').forEach(function(v){v.pause();});"
            }
            fallbackWebView?.evaluateJavascript(js, null)
            return
        }
        if (exoPlayer.playbackState == Player.STATE_ENDED) {
            exoPlayer.seekTo(0L)
            exoPlayer.play()
        } else if (isPlaying) {
            exoPlayer.pause()
        } else {
            exoPlayer.play()
        }
    }

    val gn = MaterialTheme.gnColors
    if (isFullscreen && !activeIsAudio && !useWebFallback) {
        Dialog(
            onDismissRequest = { if (!isLocked) isFullscreen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .pointerInput(isLocked, durationMs) {
                        detectTapGestures(
                            onTap = {
                                if (isLocked) {
                                    showUnlockHint = true
                                }
                            },
                            onDoubleTap = { offset ->
                                if (isLocked) {
                                    showUnlockHint = true
                                } else {
                                    if (offset.x < size.width / 2f) {
                                        seekBy(-10_000L, "-10s")
                                    } else {
                                        seekBy(10_000L, "+10s")
                                    }
                                }
                            }
                        )
                    }
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            useController = !isLocked
                            resizeMode = aspectMode.resizeMode
                            player = exoPlayer
                        }
                    },
                    update = { view ->
                        view.useController = !isLocked
                        view.resizeMode = aspectMode.resizeMode
                        if (view.player !== exoPlayer) view.player = exoPlayer
                    }
                )

                AnimatedVisibility(
                    visible = seekFeedbackLabel != null,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.align(Alignment.Center)
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = gn.glassPlayerHud,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f))
                    ) {
                        Text(
                            text = seekFeedbackLabel.orEmpty(),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp)
                        )
                    }
                }

                if (isLocked) {
                    if (showUnlockHint) {
                        Surface(
                            onClick = { isLocked = false },
                            shape = CircleShape,
                            color = gn.glassPlayerHud,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(18.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    Icons.Default.LockOpen,
                                    contentDescription = "Unlock screen",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text("Tap to Unlock", color = Color.White, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(
                            onClick = { isLocked = true; showUnlockHint = true },
                            shape = CircleShape,
                            color = gn.glassPlayerHud,
                            border = BorderStroke(1.dp, gn.glassBorderTop),
                            modifier = Modifier.size(48.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.Lock, contentDescription = "Lock controls", tint = Color.White)
                            }
                        }
                        Surface(
                            onClick = {
                                val nextOrd = (aspectMode.ordinal + 1) % AspectResizeMode.entries.size
                                aspectMode = AspectResizeMode.entries[nextOrd]
                                showAspectBadge = true
                            },
                            shape = CircleShape,
                            color = gn.glassPlayerHud,
                            border = BorderStroke(1.dp, gn.glassBorderTop),
                            modifier = Modifier.size(48.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.AspectRatio, contentDescription = "Cycle aspect ratio", tint = Color.White)
                            }
                        }
                        Surface(
                            onClick = { isFullscreen = false },
                            shape = CircleShape,
                            color = gn.glassPlayerHud,
                            border = BorderStroke(1.dp, gn.glassBorderTop),
                            modifier = Modifier.size(48.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.FullscreenExit, contentDescription = "Exit fullscreen", tint = Color.White)
                            }
                        }
                    }
                }
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = {
            if (!isLocked) {
                persistProgress()
                onDismiss()
            } else {
                showUnlockHint = true
            }
        },
        sheetState = sheetState,
        containerColor = gn.glassSheetSurface
    ) {
        FrostedSheetBackdrop {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .padding(bottom = 26.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = media.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val resLabel = if (videoWidth > 0 && videoHeight > 0) {
                        " • ${videoWidth}x${videoHeight}"
                    } else ""
                    Text(
                        text = "$activeLabel • ${selectedOption?.mimeType ?: media.mimeType}$resLabel",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = {
                        persistProgress()
                        onDismiss()
                    },
                    enabled = !isLocked,
                    modifier = Modifier.testTag("player_close_button")
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Close player")
                }
            }

            // Video Stage or Audio Deck with MX Double-Tap Seek & Lock
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(MaterialTheme.shapes.medium)
                    .background(Color.Black)
                    .pointerInput(isLocked, durationMs, activeIsAudio) {
                        if (!activeIsAudio) {
                            detectTapGestures(
                                onTap = {
                                    if (isLocked) {
                                        showUnlockHint = true
                                    }
                                },
                                onDoubleTap = { offset ->
                                    if (isLocked) {
                                        showUnlockHint = true
                                    } else {
                                        if (offset.x < size.width / 2f) {
                                            seekBy(-10_000L, "-10s")
                                        } else {
                                            seekBy(10_000L, "+10s")
                                        }
                                    }
                                }
                            )
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                if (useWebFallback) {
                    val webTarget = remember(media.sourcePageUrl, activeUrl) {
                        media.sourcePageUrl?.takeIf {
                            it.startsWith("http://") || it.startsWith("https://")
                        } ?: activeUrl
                    }
                    WebViewFallbackStage(
                        targetUrl = webTarget,
                        title = media.title,
                        canRetryNative = media.qualityOptions.any {
                            it.url.startsWith("http://") || it.url.startsWith("https://")
                        },
                        onWebViewReady = { fallbackWebView = it },
                        onStreamCaptured = { opt ->
                            if (capturedFallbackOption == null || opt.qualityRank > (capturedFallbackOption?.qualityRank ?: 0)) {
                                capturedFallbackOption = opt
                            }
                        },
                        onRetryNative = {
                            failedUrls.clear()
                            useWebFallback = false
                            val firstDirect = media.qualityOptions.firstOrNull()
                            if (firstDirect != null) {
                                selectedOption = firstDirect
                                activeIsAudio = firstDirect.isAudioOnly
                                activeMimeType = firstDirect.mimeType
                                activeLabel = firstDirect.label
                                activeHeaders = firstDirect.headers.ifEmpty { media.headers }
                                activeAudioUrl = firstDirect.audioUrl
                                activeUrl = firstDirect.url
                            }
                        },
                        onOpenInBrowser = onOpenInBrowser
                    )
                } else if (!activeIsAudio) {
                    if (!isFullscreen) {
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { ctx ->
                                PlayerView(ctx).apply {
                                    layoutParams = ViewGroup.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT
                                    )
                                    useController = false
                                    resizeMode = aspectMode.resizeMode
                                    player = exoPlayer
                                }
                            },
                            update = { view ->
                                view.resizeMode = aspectMode.resizeMode
                                if (view.player !== exoPlayer) {
                                    view.player = exoPlayer
                                }
                            }
                        )
                    } else {
                        Text(
                            text = "Fullscreen Active",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White.copy(alpha = 0.7f)
                        )
                    }

                    if (!hasRenderedFirstFrame && !media.thumbnailUrl.isNullOrBlank()) {
                        SubcomposeAsyncImage(
                            model = media.thumbnailUrl,
                            contentDescription = media.title,
                            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    androidx.compose.animation.AnimatedVisibility(
                        visible = seekFeedbackLabel != null,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier.align(Alignment.Center)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = gn.glassPlayerHud,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f))
                        ) {
                            Text(
                                text = seekFeedbackLabel.orEmpty(),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                            )
                        }
                    }

                    androidx.compose.animation.AnimatedVisibility(
                        visible = showAspectBadge,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(10.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = gn.glassPlayerHud,
                            border = BorderStroke(1.dp, gn.glassBorderTop)
                        ) {
                            Text(
                                text = "Aspect: ${aspectMode.label}",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Surface(
                            onClick = {
                                isLocked = !isLocked
                                if (isLocked) showUnlockHint = true
                            },
                            shape = CircleShape,
                            color = if (isLocked) MaterialTheme.colorScheme.primary.copy(alpha = 0.90f) else gn.glassPlayerHud,
                            border = BorderStroke(1.dp, if (isLocked) Color.White.copy(alpha = 0.45f) else gn.glassBorderTop),
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("player_lock_button")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = if (isLocked) Icons.Default.LockOpen else Icons.Default.Lock,
                                    contentDescription = if (isLocked) "Unlock controls" else "Lock controls",
                                    tint = if (isLocked) MaterialTheme.colorScheme.onPrimary else Color.White,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        if (!isLocked) {
                            Surface(
                                onClick = {
                                    val nextOrd = (aspectMode.ordinal + 1) % AspectResizeMode.entries.size
                                    aspectMode = AspectResizeMode.entries[nextOrd]
                                    showAspectBadge = true
                                },
                                shape = CircleShape,
                                color = gn.glassPlayerHud,
                                border = BorderStroke(1.dp, gn.glassBorderTop),
                                modifier = Modifier.size(48.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        Icons.Default.AspectRatio,
                                        contentDescription = "Cycle aspect ratio",
                                        tint = Color.White,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            Surface(
                                onClick = { isFullscreen = true },
                                shape = CircleShape,
                                color = gn.glassPlayerHud,
                                border = BorderStroke(1.dp, gn.glassBorderTop),
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("player_fullscreen_button")
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        Icons.Default.Fullscreen,
                                        contentDescription = "Fullscreen player",
                                        tint = Color.White,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                } else {
                    AudioVisualizerStage(isPlaying = effectiveIsPlaying)
                }

                if (!useWebFallback && isBuffering && errorMessage == null) {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(36.dp)
                    )
                }

                errorMessage?.let { err ->
                    Surface(
                        color = Color.Black.copy(alpha = 0.88f),
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.padding(16.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.gnColors.danger
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(
                                    onClick = {
                                        failedUrls.clear()
                                        errorMessage = null
                                        isBuffering = true
                                        val source = GnPlayerFactory.buildMediaSource(
                                            context = context,
                                            videoUrl = activeUrl,
                                            audioUrl = activeAudioUrl,
                                            customHeaders = activeHeaders,
                                            mimeType = activeMimeType
                                        )
                                        exoPlayer.setMediaSource(source)
                                        exoPlayer.prepare()
                                        exoPlayer.playWhenReady = true
                                    },
                                    modifier = Modifier.testTag("player_retry_button")
                                ) {
                                    Text("Retry Stream")
                                }
                                val pageUrl = media.sourcePageUrl
                                if (!pageUrl.isNullOrBlank() && onOpenInBrowser != null) {
                                    TextButton(
                                        onClick = { onOpenInBrowser(pageUrl) },
                                        modifier = Modifier.testTag("player_open_browser_button")
                                    ) {
                                        Text("Open Browser", color = MaterialTheme.colorScheme.primary)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Frosted Glass Transport Control Deck
            TechnicalSurfaceCard(
                modifier = Modifier.fillMaxWidth(),
                highlighted = effectiveIsPlaying
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
            // Buffered Track + Scrub Slider + Time Readout
            Column {
                val displayPos = if (isSeeking && durationMs > 0L) {
                    (seekSliderPos * durationMs).toLong()
                } else {
                    currentPosMs
                }
                val sliderValue = if (isSeeking) {
                    seekSliderPos
                } else if (durationMs > 0L) {
                    (currentPosMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                } else 0f
                val bufferFraction = if (durationMs > 0L) {
                    (bufferedPosMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                } else 0f

                LinearProgressIndicator(
                    progress = { bufferFraction },
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f),
                    trackColor = MaterialTheme.gnColors.elevatedSurface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                )

                Slider(
                    value = sliderValue,
                    onValueChange = { frac ->
                        if (!isLocked) {
                            isSeeking = true
                            seekSliderPos = frac
                        }
                    },
                    onValueChangeFinished = {
                        if (!isLocked && durationMs > 0L) {
                            val targetMs = (seekSliderPos * durationMs).toLong()
                            if (useWebFallback) {
                                val targetSec = targetMs / 1000.0
                                fallbackWebView?.evaluateJavascript(
                                    "document.querySelectorAll('video,audio').forEach(function(v){v.currentTime=${targetSec};});",
                                    null
                                )
                                currentPosMs = targetMs
                            } else {
                                exoPlayer.seekTo(targetMs)
                            }
                        }
                        isSeeking = false
                    },
                    enabled = !isLocked && durationMs > 0L,
                    modifier = Modifier.testTag("player_seek_slider")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = FormatUtils.formatDurationMs(displayPos),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = FormatUtils.formatDurationMs(durationMs),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Main Transport Controls (with MX Prev / Next + Seek 10s)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (playlist.size > 1 && onSelectPlaylistItem != null) {
                    IconButton(
                        onClick = {
                            previousItem?.let { prev ->
                                persistProgress()
                                onSelectPlaylistItem(prev)
                            }
                        },
                        enabled = !isLocked && previousItem != null,
                        modifier = Modifier.testTag("player_previous_button")
                    ) {
                        Icon(Icons.Default.SkipPrevious, contentDescription = "Previous media")
                    }
                } else {
                    IconButton(
                        onClick = { toggleMute() },
                        enabled = !isLocked,
                        modifier = Modifier.testTag("player_mute_button")
                    ) {
                        Icon(
                            imageVector = if (isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = if (isMuted) "Unmute" else "Mute",
                            tint = if (isMuted) MaterialTheme.gnColors.warning else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }

                IconButton(
                    onClick = { seekBy(-10_000L, "-10s") },
                    enabled = !isLocked,
                    modifier = Modifier.testTag("player_rewind_button")
                ) {
                    Icon(Icons.Default.Replay10, contentDescription = "Rewind 10 seconds")
                }

                FilledIconButton(
                    onClick = { togglePlayPause() },
                    enabled = !isLocked,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    modifier = Modifier
                        .size(56.dp)
                        .testTag("player_play_pause_button")
                ) {
                    Icon(
                        imageVector = if (effectiveIsPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (effectiveIsPlaying) "Pause" else "Play",
                        modifier = Modifier.size(30.dp)
                    )
                }

                IconButton(
                    onClick = { seekBy(10_000L, "+10s") },
                    enabled = !isLocked,
                    modifier = Modifier.testTag("player_forward_button")
                ) {
                    Icon(Icons.Default.Forward10, contentDescription = "Forward 10 seconds")
                }

                if (playlist.size > 1 && onSelectPlaylistItem != null) {
                    IconButton(
                        onClick = {
                            nextItem?.let { nxt ->
                                persistProgress()
                                onSelectPlaylistItem(nxt)
                            }
                        },
                        enabled = !isLocked && nextItem != null,
                        modifier = Modifier.testTag("player_next_button")
                    ) {
                        Icon(Icons.Default.SkipNext, contentDescription = "Next media")
                    }
                } else {
                    IconButton(
                        onClick = {
                            isLooping = !isLooping
                            exoPlayer.repeatMode = if (isLooping) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                            if (useWebFallback) {
                                fallbackWebView?.evaluateJavascript(
                                    "document.querySelectorAll('video,audio').forEach(function(v){v.loop=${isLooping};});",
                                    null
                                )
                            }
                        },
                        enabled = !isLocked,
                        modifier = Modifier.testTag("player_loop_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Repeat,
                            contentDescription = "Toggle loop",
                            tint = if (isLooping) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Speed + Loop/Mute + Quality Switcher + Download
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilterChip(
                        selected = speedIndex != 2,
                        enabled = !isLocked,
                        onClick = {
                            speedIndex = (speedIndex + 1) % SPEED_STEPS.size
                            val spd = SPEED_STEPS[speedIndex]
                            exoPlayer.setPlaybackSpeed(spd)
                            if (useWebFallback) {
                                fallbackWebView?.evaluateJavascript(
                                    "document.querySelectorAll('video,audio').forEach(function(v){v.playbackRate=${spd};});",
                                    null
                                )
                            }
                        },
                        label = {
                            Text(
                                text = "${SPEED_STEPS[speedIndex]}x",
                                style = MaterialTheme.typography.labelMedium
                            )
                        },
                        modifier = Modifier.testTag("player_speed_chip")
                    )

                    if (playlist.size > 1 && onSelectPlaylistItem != null) {
                        IconButton(
                            onClick = { toggleMute() },
                            enabled = !isLocked,
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = if (isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                                contentDescription = if (isMuted) "Unmute" else "Mute",
                                tint = if (isMuted) MaterialTheme.gnColors.warning else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    if (media.qualityOptions.size > 1) {
                        Box {
                            FilterChip(
                                selected = true,
                                enabled = !isLocked,
                                onClick = { showQualityMenu = true },
                                leadingIcon = {
                                    Icon(Icons.Default.Hd, contentDescription = null, modifier = Modifier.size(16.dp))
                                },
                                label = {
                                    Text(
                                        text = selectedOption?.label?.substringBefore(" (") ?: "Quality",
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1
                                    )
                                },
                                modifier = Modifier.testTag("player_quality_chip")
                            )
                            DropdownMenu(
                                expanded = showQualityMenu,
                                onDismissRequest = { showQualityMenu = false }
                            ) {
                                media.qualityOptions.forEach { opt ->
                                    val sizeLabel = if (opt.sizeBytes > 0L) " • ${FormatUtils.formatBytes(opt.sizeBytes)}" else ""
                                    DropdownMenuItem(
                                        text = { Text("${opt.label}$sizeLabel") },
                                        onClick = {
                                            showQualityMenu = false
                                            resumePositionOnSwitch = exoPlayer.currentPosition
                                            selectedOption = opt
                                            activeIsAudio = opt.isAudioOnly
                                            activeMimeType = opt.mimeType
                                            activeLabel = opt.label
                                            activeHeaders = opt.headers.ifEmpty { media.headers }
                                            activeAudioUrl = opt.audioUrl
                                            activeUrl = opt.url
                                        }
                                    )
                                }
                            }
                        }
                    }
                }

                if (onDownloadOption != null) {
                    GradientActionButton(
                        onClick = { if (!isLocked) onDownloadOption(capturedFallbackOption ?: selectedOption) },
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("player_download_button")
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Download")
                    }
                }
            }
                }
            }
        }
        }
    }
}

@Composable
private fun AudioVisualizerStage(isPlaying: Boolean) {
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    val gn = MaterialTheme.gnColors
    val transition = rememberInfiniteTransition(label = "audio_eq")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2 * Math.PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(1400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "eq_phase"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    colors = listOf(
                        primary.copy(alpha = 0.22f),
                        gn.glassElevated,
                        gn.elevatedSurface
                    )
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(110.dp)
                .padding(horizontal = 24.dp)
        ) {
            val barCount = 24
            val gap = 6.dp.toPx()
            val barWidth = ((size.width - gap * (barCount - 1)) / barCount).coerceAtLeast(3f)
            for (i in 0 until barCount) {
                val amp = if (isPlaying) {
                    0.22f + 0.72f * abs(sin(phase + i * 0.45f))
                } else {
                    0.18f + 0.12f * abs(sin(i * 0.6f))
                }
                val barHeight = size.height * amp
                val top = (size.height - barHeight) / 2f
                val left = i * (barWidth + gap)
                drawRoundRect(
                    color = if (i % 2 == 0) primary else secondary,
                    topLeft = Offset(left, top),
                    size = Size(barWidth, barHeight),
                    cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                )
            }
        }

        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
            border = BorderStroke(1.dp, primary.copy(alpha = 0.6f)),
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(12.dp)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.GraphicEq,
                    contentDescription = null,
                    tint = primary,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "AUDIO DECK",
                    style = MaterialTheme.typography.labelSmall,
                    color = primary
                )
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun WebViewFallbackStage(
    targetUrl: String,
    title: String,
    canRetryNative: Boolean,
    onWebViewReady: (WebView?) -> Unit = {},
    onStreamCaptured: (MediaDownloadOption) -> Unit,
    onRetryNative: () -> Unit,
    onOpenInBrowser: ((String) -> Unit)?
) {
    val context = LocalContext.current
    val gn = MaterialTheme.gnColors
    val detectorScript = remember(context) {
        DetectorAssetLoader.buildDetectorInjectionScript(context, showOverlay = false)
    }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var isLoadingPage by remember(targetUrl) { mutableStateOf(true) }

    DisposableEffect(targetUrl) {
        onDispose {
            onWebViewReady(null)
            runCatching {
                (webViewRef?.parent as? ViewGroup)?.removeView(webViewRef)
                webViewRef?.removeJavascriptInterface("GnMediaBridge")
                webViewRef?.stopLoading()
                webViewRef?.destroy()
            }
            webViewRef = null
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                WebView(ctx).apply {
                    webViewRef = this
                    onWebViewReady(this)
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    @Suppress("DEPRECATION")
                    settings.allowFileAccessFromFileURLs = false
                    @Suppress("DEPRECATION")
                    settings.allowUniversalAccessFromFileURLs = false
                    settings.setGeolocationEnabled(false)
                    settings.mediaPlaybackRequiresUserGesture = false
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true
                    settings.userAgentString = WebSettings.getDefaultUserAgent(ctx)
                    runCatching {
                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    }
                    addJavascriptInterface(
                        GnMediaJsBridge(
                            currentPageUrlProvider = { targetUrl },
                            currentPageTitleProvider = { title },
                            onMediaDetected = { detected ->
                                val rank = SnifferUrlMatcher.inferHeight(detected.mediaUrl).takeIf { it > 0 } ?: 720
                                onStreamCaptured(
                                    MediaDownloadOption(
                                        id = "web_${detected.mediaUrl.hashCode()}",
                                        label = detected.qualityLabel,
                                        formatTag = detected.mimeType,
                                        url = detected.mediaUrl,
                                        mimeType = detected.mimeType,
                                        sizeBytes = -1L,
                                        isAudioOnly = detected.mimeType.startsWith("audio/"),
                                        qualityRank = rank,
                                        headers = detected.requestHeaders,
                                        sourcePageUrl = targetUrl
                                    )
                                )
                            },
                            onBlobPlayerDetected = {},
                            defaultHeadersProvider = {
                                mapOf("Referer" to targetUrl)
                            }
                        ),
                        "GnMediaBridge"
                    )
                    webChromeClient = WebChromeClient()
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): Boolean {
                            val reqTarget = request?.url?.toString().orEmpty()
                            if (!UrlSecurityValidator.isSafeExternalHttpUrlSyntaxOnly(reqTarget)) return true
                            if (reqTarget.lowercase().contains("accounts.google.com")) return true
                            return false
                        }

                        override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                            isLoadingPage = true
                            view?.evaluateJavascript(detectorScript, null)
                        }

                        override fun shouldInterceptRequest(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): WebResourceResponse? {
                            val reqUrl = request?.url?.toString().orEmpty()
                            if (!SnifferUrlMatcher.shouldIgnoreInterceptedRequest(request?.method, reqUrl) &&
                                UrlSecurityValidator.isSafeExternalHttpUrlSyntaxOnly(reqUrl) &&
                                SnifferUrlMatcher.isMediaCandidate(reqUrl)
                            ) {
                                val guessed = SnifferUrlMatcher.guessMime(reqUrl)
                                val rank = SnifferUrlMatcher.inferHeight(reqUrl).takeIf { it > 0 } ?: 720
                                val headers = request?.requestHeaders.orEmpty()
                                onStreamCaptured(
                                    MediaDownloadOption(
                                        id = "net_${reqUrl.hashCode()}",
                                        label = SnifferUrlMatcher.inferQualityLabel(reqUrl, guessed),
                                        formatTag = guessed,
                                        url = reqUrl,
                                        mimeType = guessed,
                                        sizeBytes = -1L,
                                        isAudioOnly = guessed.startsWith("audio/"),
                                        qualityRank = rank,
                                        headers = headers,
                                        sourcePageUrl = targetUrl
                                    )
                                )
                            }
                            return null
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            isLoadingPage = false
                            view?.evaluateJavascript(detectorScript, null)
                            view?.evaluateJavascript(SnifferUrlMatcher.PLAY_TO_CAPTURE_SCRIPT, null)
                        }

                        override fun onRenderProcessGone(
                            view: WebView?,
                            detail: RenderProcessGoneDetail?
                        ): Boolean {
                            webViewRef = null
                            return true
                        }
                    }
                    loadUrl(targetUrl)
                }
            }
        )

        if (isLoadingPage) {
            CircularProgressIndicator(
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(32.dp)
            )
        }

        Surface(
            shape = RoundedCornerShape(8.dp),
            color = gn.glassPlayerHud,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)),
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(8.dp)
        ) {
            Text(
                text = "BROWSER STREAM ENGINE",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }

        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (canRetryNative) {
                Surface(
                    onClick = onRetryNative,
                    shape = RoundedCornerShape(8.dp),
                    color = gn.glassPlayerHud,
                    border = BorderStroke(1.dp, gn.glassBorderTop),
                    modifier = Modifier.testTag("player_retry_native_button")
                ) {
                    Text(
                        text = "Native",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
            if (onOpenInBrowser != null) {
                Surface(
                    onClick = { onOpenInBrowser(targetUrl) },
                    shape = RoundedCornerShape(8.dp),
                    color = gn.glassPlayerHud,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)),
                    modifier = Modifier.testTag("player_open_browser_fallback_button")
                ) {
                    Text(
                        text = "Browser",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
        }
    }
}
