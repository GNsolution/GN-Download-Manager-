package com.example.ui.screens

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.db.DownloadStatus
import com.example.data.db.DownloadTaskEntity
import com.example.data.db.DownloadTaskMode
import com.example.data.db.DownloadTaskWithSegments
import com.example.data.feed.ResolvedPlaybackMedia
import com.example.media.LocalMediaMetadata
import com.example.media.PlaybackProgressStore
import com.example.media.PlaybackResumeInfo
import com.example.media.VideoFrameThumbCache
import com.example.ui.components.DownloadStatusBadge
import com.example.ui.components.FrostedSheetBackdrop
import com.example.ui.components.GradientActionButton
import com.example.ui.components.SegmentedProgressStrip
import com.example.ui.components.TechnicalSurfaceCard
import com.example.ui.components.TelemetryHeaderBanner
import com.example.ui.components.UnifiedQualityPickerSheet
import com.example.ui.theme.gnColors
import com.example.ui.viewmodel.QueueFilter
import com.example.ui.viewmodel.QueueViewModel
import com.example.ui.viewmodel.UrlProbeUiState
import com.example.util.AppErrorHandler
import com.example.util.FileIntentHelper
import com.example.util.FormatUtils
import kotlin.math.roundToInt

@Composable
fun QueueScreen(
    viewModel: QueueViewModel,
    onPlayMedia: (ResolvedPlaybackMedia, List<ResolvedPlaybackMedia>) -> Unit,
    onOpenInBrowser: (String) -> Unit = {},
    onSearchDiscover: (String) -> Unit = {},
    onShowMessage: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val probeState by viewModel.probeState.collectAsStateWithLifecycle()
    val pendingSharedUrl by viewModel.pendingSharedUrl.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LaunchedEffect(Unit) {
        PlaybackProgressStore.initIfNeeded(context)
    }
    val resumeMap by PlaybackProgressStore.progressMap.collectAsStateWithLifecycle()

    var showAddSheet by rememberSaveable { mutableStateOf(false) }
    var sheetUrl by rememberSaveable { mutableStateOf("") }
    var isGridLibrary by rememberSaveable { mutableStateOf(false) }

    val notifLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ -> }

    LaunchedEffect(pendingSharedUrl) {
        val shared = pendingSharedUrl
        if (!shared.isNullOrBlank()) {
            sheetUrl = shared
            showAddSheet = true
            viewModel.probeUrl(shared)
            viewModel.clearSharedUrl()
        }
    }

    fun requestNotificationsIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    val activeOrPendingTasks = remember(state.tasks) {
        state.tasks.filter { it.task.status != DownloadStatus.COMPLETED }
    }
    val completedTasks = remember(state.tasks) {
        state.tasks.filter { it.task.status == DownloadStatus.COMPLETED }
    }
    val completedPlayablePlaylist = remember(completedTasks) {
        completedTasks.mapNotNull { it.task.toResolvedPlaybackMediaOrNull() }
    }

    val gn = MaterialTheme.gnColors
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        floatingActionButton = {
            Surface(
                onClick = {
                    viewModel.resetProbe()
                    showAddSheet = true
                },
                shape = RoundedCornerShape(16.dp),
                color = Color.Transparent,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.35f)),
                shadowElevation = 8.dp,
                modifier = Modifier.testTag("add_download_fab")
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .background(
                            Brush.linearGradient(
                                listOf(gn.accentGradientStart, gn.accentGradientEnd)
                            )
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Add, contentDescription = stringResource(R.string.add_download))
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 840.dp),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.app_header_title),
                                style = MaterialTheme.typography.headlineSmall,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            Text(
                                text = "Multi-Segment Engine & MX Media Library",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (completedTasks.isNotEmpty()) {
                            IconButton(
                                onClick = { isGridLibrary = !isGridLibrary },
                                modifier = Modifier.testTag("toggle_library_layout_button")
                            ) {
                                Icon(
                                    imageVector = if (isGridLibrary) {
                                        Icons.AutoMirrored.Filled.ViewList
                                    } else {
                                        Icons.Default.GridView
                                    },
                                    contentDescription = if (isGridLibrary) "Switch to list view" else "Switch to grid view",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }

                item {
                    TelemetryHeaderBanner(
                        summary = state.summary,
                        availableStorageBytes = state.availableStorageBytes,
                        recoverableCount = state.recoverableCount,
                        onPauseAll = { viewModel.pauseAll() },
                        onResumeAllRecoverable = {
                            requestNotificationsIfNeeded()
                            viewModel.resumeAllRecoverable()
                        }
                    )
                }

                item {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(QueueFilter.entries) { filter ->
                            FilterChip(
                                selected = state.selectedFilter == filter,
                                onClick = { viewModel.setFilter(filter) },
                                label = {
                                    Text(
                                        when (filter) {
                                            QueueFilter.ALL -> stringResource(R.string.filter_all)
                                            QueueFilter.ACTIVE -> stringResource(R.string.filter_active)
                                            QueueFilter.PAUSED -> stringResource(R.string.filter_paused)
                                            QueueFilter.COMPLETED -> stringResource(R.string.filter_completed)
                                            QueueFilter.FAILED -> stringResource(R.string.filter_failed)
                                        }
                                    )
                                },
                                modifier = Modifier.testTag("filter_chip_${filter.name.lowercase()}")
                            )
                        }
                    }
                }

                if (state.failedCount > 0) {
                    item {
                        TechnicalSurfaceCard(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.WarningAmber,
                                        contentDescription = null,
                                        tint = MaterialTheme.gnColors.warning,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = "${state.failedCount} failed transfer${if (state.failedCount > 1) "s" else ""} ready to retry",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                                TextButton(
                                    onClick = {
                                        requestNotificationsIfNeeded()
                                        viewModel.retryAllFailed()
                                    },
                                    modifier = Modifier.testTag("retry_all_failed_button")
                                ) {
                                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Retry All")
                                }
                            }
                        }
                    }
                }

                if (state.tasks.isEmpty()) {
                    item {
                        EmptyQueueCard(
                            onAddClick = {
                                viewModel.resetProbe()
                                showAddSheet = true
                            }
                        )
                    }
                } else {
                    if (activeOrPendingTasks.isNotEmpty()) {
                        items(activeOrPendingTasks, key = { "active_${it.task.id}" }) { item ->
                            val sourcePage = item.task.sourcePageUrl?.takeIf {
                                it.startsWith("http://") || it.startsWith("https://")
                            }
                            DownloadTaskCard(
                                item = item,
                                engineModeLabel = state.engineModes[item.task.id],
                                onPause = { viewModel.pauseTask(item.task.id) },
                                onResume = {
                                    requestNotificationsIfNeeded()
                                    viewModel.resumeOrRetryTask(item.task.id)
                                },
                                onOpenInBrowser = sourcePage?.let { page -> { onOpenInBrowser(page) } },
                                onDelete = { viewModel.deleteTask(item.task.id) }
                            )
                        }
                    }

                    if (completedTasks.isNotEmpty()) {
                        item {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = if (activeOrPendingTasks.isNotEmpty()) 6.dp else 0.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Downloaded Videos & Media (${completedTasks.size})",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onBackground
                                )
                                Text(
                                    text = if (isGridLibrary) "Grid" else "List",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }

                        if (isGridLibrary) {
                            val pairs = completedTasks.chunked(2)
                            items(pairs, key = { chunk -> "grid_${chunk.joinToString("_") { it.task.id.toString() }}" }) { pair ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    pair.forEach { item ->
                                        val task = item.task
                                        val playable = task.toResolvedPlaybackMediaOrNull()
                                        Box(modifier = Modifier.weight(1f)) {
                                            CompletedMediaMxGridCard(
                                                task = task,
                                                resumeInfo = task.outputUri?.let { resumeMap[it] },
                                                onPlayOrOpen = {
                                                    if (playable != null) {
                                                        onPlayMedia(playable, completedPlayablePlaylist)
                                                    } else {
                                                        FileIntentHelper.openUri(context, task.outputUri, task.mimeType)
                                                    }
                                                },
                                                onShare = {
                                                    FileIntentHelper.shareUri(context, task.outputUri, task.mimeType)
                                                },
                                                onDelete = {
                                                    task.outputUri?.let { PlaybackProgressStore.clearEntry(context, it) }
                                                    viewModel.deleteTask(task.id)
                                                }
                                            )
                                        }
                                    }
                                    if (pair.size == 1) {
                                        Spacer(modifier = Modifier.weight(1f))
                                    }
                                }
                            }
                        } else {
                            items(completedTasks, key = { "done_${it.task.id}" }) { item ->
                                val task = item.task
                                val playable = task.toResolvedPlaybackMediaOrNull()
                                CompletedMediaMxListCard(
                                    task = task,
                                    resumeInfo = task.outputUri?.let { resumeMap[it] },
                                    onPlayOrOpen = {
                                        if (playable != null) {
                                            onPlayMedia(playable, completedPlayablePlaylist)
                                        } else {
                                            FileIntentHelper.openUri(context, task.outputUri, task.mimeType)
                                        }
                                    },
                                    onExtractAudio = if (task.isVideoFile()) {
                                        {
                                            onShowMessage("Extracting audio (.m4a)...")
                                            viewModel.extractAudioFromTask(
                                                taskId = task.id,
                                                onComplete = { msg -> onShowMessage(msg) },
                                                onError = { err -> onShowMessage(err) }
                                            )
                                        }
                                    } else null,
                                    onOpenExternal = {
                                        FileIntentHelper.openUri(context, task.outputUri, task.mimeType)
                                    },
                                    onShare = {
                                        FileIntentHelper.shareUri(context, task.outputUri, task.mimeType)
                                    },
                                    onDelete = {
                                        task.outputUri?.let { PlaybackProgressStore.clearEntry(context, it) }
                                        viewModel.deleteTask(task.id)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAddSheet) {
        val resolvedQuality = (probeState as? UrlProbeUiState.QualityPickerReady)?.resolved
        if (resolvedQuality != null) {
            UnifiedQualityPickerSheet(
                title = resolvedQuality.title,
                sourceDomain = resolvedQuality.sourceDomain,
                thumbnailUrl = resolvedQuality.thumbnailUrl,
                isResolving = false,
                variants = resolvedQuality.variants,
                isProtectedBlobSite = resolvedQuality.isProtectedBlobSite,
                noticeMessage = resolvedQuality.noticeMessage,
                defaultSegments = state.defaultSegments,
                onSearchOpenMedia = { queryTitle ->
                    showAddSheet = false
                    sheetUrl = ""
                    viewModel.resetProbe()
                    val cleaned = queryTitle
                        .replace(" - YouTube", "", ignoreCase = true)
                        .replace("YouTube", "", ignoreCase = true)
                        .trim()
                    onSearchDiscover(cleaned)
                },
                onOpenInBrowser = {
                    val target = resolvedQuality.pageUrl
                    showAddSheet = false
                    sheetUrl = ""
                    viewModel.resetProbe()
                    onOpenInBrowser(target)
                },
                onPreviewVariant = { variant ->
                    showAddSheet = false
                    val mappedOpts = resolvedQuality.variants.map { v ->
                        com.example.data.feed.MediaDownloadOption(
                            id = v.id,
                            label = v.label,
                            formatTag = v.formatTag,
                            url = v.videoUrl,
                            mimeType = v.mimeType,
                            sizeBytes = v.sizeBytes,
                            isAudioOnly = v.isAudioOnly,
                            qualityRank = if (v.isAudioOnly) 20 else v.height.coerceAtLeast(360),
                            audioUrl = v.audioUrl,
                            streamKind = v.streamKind,
                            headers = v.headers,
                            sourcePageUrl = v.sourcePageUrl ?: resolvedQuality.pageUrl
                        )
                    }
                    val single = ResolvedPlaybackMedia(
                        title = resolvedQuality.title,
                        subtitle = variant.label,
                        url = variant.videoUrl,
                        mimeType = variant.mimeType,
                        isAudioOnly = variant.isAudioOnly,
                        qualityOptions = mappedOpts,
                        headers = variant.headers,
                        thumbnailUrl = resolvedQuality.thumbnailUrl,
                        sourcePageUrl = resolvedQuality.pageUrl
                    )
                    onPlayMedia(single, emptyList())
                },
                onDownloadVariant = { variant, segments, extractAudioAfter ->
                    requestNotificationsIfNeeded()
                    viewModel.enqueueResolvedVariant(
                        variant = variant,
                        title = resolvedQuality.title,
                        segmentCount = segments,
                        extractAudioAfter = extractAudioAfter
                    )
                    showAddSheet = false
                    sheetUrl = ""
                },
                onDismiss = {
                    showAddSheet = false
                    sheetUrl = ""
                    viewModel.resetProbe()
                }
            )
        } else {
            AddDownloadSheet(
                initialUrl = sheetUrl,
                defaultSegments = state.defaultSegments,
                probeState = probeState,
                onDismiss = {
                    showAddSheet = false
                    sheetUrl = ""
                    viewModel.resetProbe()
                },
                onProbe = { url -> viewModel.probeUrl(url) },
                onOpenInBrowser = { targetUrl ->
                    showAddSheet = false
                    sheetUrl = ""
                    viewModel.resetProbe()
                    onOpenInBrowser(targetUrl)
                },
                onSearchDiscover = { query ->
                    showAddSheet = false
                    sheetUrl = ""
                    viewModel.resetProbe()
                    onSearchDiscover(query)
                },
                onStart = { url, customName, segCount, probe ->
                    requestNotificationsIfNeeded()
                    viewModel.enqueueDownload(url, customName, segCount, probe)
                    showAddSheet = false
                    sheetUrl = ""
                }
            )
        }
    }
}

private fun DownloadTaskEntity.isVideoFile(): Boolean {
    val name = fileName.lowercase()
    return mimeType.startsWith("video/") ||
        name.endsWith(".mp4") ||
        name.endsWith(".mkv") ||
        name.endsWith(".webm") ||
        name.endsWith(".mov") ||
        name.endsWith(".m4v")
}

private fun DownloadTaskEntity.isAudioFile(): Boolean {
    val name = fileName.lowercase()
    return mimeType.startsWith("audio/") ||
        name.endsWith(".mp3") ||
        name.endsWith(".m4a") ||
        name.endsWith(".ogg") ||
        name.endsWith(".aac") ||
        name.endsWith(".flac") ||
        name.endsWith(".wav")
}

private fun DownloadTaskEntity.toResolvedPlaybackMediaOrNull(): ResolvedPlaybackMedia? {
    val uriStr = outputUri ?: return null
    val video = isVideoFile()
    val audio = isAudioFile()
    if (!video && !audio) return null
    return ResolvedPlaybackMedia(
        title = fileName,
        subtitle = if (audio) "Downloaded Audio" else "Local MX Video",
        url = uriStr,
        mimeType = mimeType.ifBlank { if (audio) "audio/mp4" else "video/mp4" },
        isAudioOnly = audio && !video
    )
}

@Composable
private fun rememberLocalMediaMetadata(task: DownloadTaskEntity): LocalMediaMetadata? {
    val context = LocalContext.current
    val uriStr = task.outputUri.orEmpty()
    val isVideo = task.isVideoFile()
    val isPlayable = isVideo || task.isAudioFile()

    var meta by remember(uriStr) {
        mutableStateOf(VideoFrameThumbCache.getLocalCached(uriStr))
    }

    LaunchedEffect(uriStr, isPlayable) {
        if (uriStr.isNotBlank() && isPlayable && meta == null) {
            meta = VideoFrameThumbCache.loadLocalMediaInfo(
                context = context,
                uriString = uriStr,
                isVideo = isVideo
            )
        }
    }
    return meta
}

@Composable
private fun MxMediaThumbnailStage(
    task: DownloadTaskEntity,
    meta: LocalMediaMetadata?,
    resumeInfo: PlaybackResumeInfo?,
    modifier: Modifier = Modifier
) {
    val gn = MaterialTheme.gnColors
    val isVideo = task.isVideoFile()
    val isAudio = task.isAudioFile()
    val ext = task.fileName.substringAfterLast('.', "").uppercase().take(4).ifBlank { "FILE" }
    val resOrExt = meta?.resolutionLabel?.let { "$it • $ext" } ?: ext
    val isUnwatched = resumeInfo == null || !resumeInfo.isStarted

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(
                Brush.linearGradient(
                    listOf(
                        gn.elevatedSurface,
                        if (isAudio) gn.accentGradientStart.copy(alpha = 0.25f) else Color.Black
                    )
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        val thumbBitmap = meta?.thumbnail
        if (thumbBitmap != null) {
            Image(
                bitmap = thumbBitmap,
                contentDescription = task.fileName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color.Black.copy(alpha = 0.25f),
                                Color.Transparent,
                                Color.Black.copy(alpha = 0.65f)
                            )
                        )
                    )
            )
        } else {
            Icon(
                imageVector = if (isAudio) Icons.Default.MusicNote else Icons.Default.VideoFile,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.8f),
                modifier = Modifier.size(32.dp)
            )
        }

        if (isVideo || isAudio) {
            Surface(
                shape = CircleShape,
                color = Color.Black.copy(alpha = 0.68f),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.45f)),
                modifier = Modifier.size(32.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = "Play ${task.fileName}",
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        // Top-left format / resolution badge
        Surface(
            shape = RoundedCornerShape(5.dp),
            color = Color.Black.copy(alpha = 0.72f),
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(5.dp)
        ) {
            Text(
                text = resOrExt,
                style = MaterialTheme.typography.labelSmall,
                color = Color.White,
                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
            )
        }

        // Top-right NEW badge
        if (isUnwatched && (isVideo || isAudio)) {
            Surface(
                shape = RoundedCornerShape(5.dp),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(5.dp)
            ) {
                Text(
                    text = "NEW",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                )
            }
        }

        // Bottom-right Duration chip
        val durationMs = meta?.durationMs ?: 0L
        if (durationMs > 0L) {
            Surface(
                shape = RoundedCornerShape(5.dp),
                color = Color.Black.copy(alpha = 0.78f),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(5.dp)
            ) {
                Text(
                    text = FormatUtils.formatDurationMs(durationMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                )
            }
        }

        // MX-style watched progress bar along bottom edge
        if (resumeInfo != null && resumeInfo.isStarted) {
            LinearProgressIndicator(
                progress = { resumeInfo.progressFraction },
                color = MaterialTheme.colorScheme.primary,
                trackColor = Color.White.copy(alpha = 0.25f),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .align(Alignment.BottomCenter)
            )
        }
    }
}

@Composable
private fun CompletedMediaMxListCard(
    task: DownloadTaskEntity,
    resumeInfo: PlaybackResumeInfo?,
    onPlayOrOpen: () -> Unit,
    onExtractAudio: (() -> Unit)? = null,
    onOpenExternal: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit
) {
    val meta = rememberLocalMediaMetadata(task)
    val sizeBytes = task.totalBytes.takeIf { it > 0L } ?: task.downloadedBytes

    TechnicalSurfaceCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onPlayOrOpen)
            .testTag("download_card_${task.id}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MxMediaThumbnailStage(
                task = task,
                meta = meta,
                resumeInfo = resumeInfo,
                modifier = Modifier
                    .width(136.dp)
                    .aspectRatio(16f / 9f)
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = task.fileName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                val watchedSuffix = when {
                    resumeInfo?.isFinished == true -> " • Watched"
                    resumeInfo?.isStarted == true -> " • ${(resumeInfo.progressFraction * 100).roundToInt()}% played"
                    else -> " • Saved"
                }
                Text(
                    text = "${FormatUtils.formatBytes(sizeBytes)}$watchedSuffix",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Row(
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (onExtractAudio != null) {
                        IconButton(
                            onClick = onExtractAudio,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("extract_audio_${task.id}")
                        ) {
                            Icon(
                                Icons.Default.AudioFile,
                                contentDescription = "Extract audio track",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    IconButton(
                        onClick = onOpenExternal,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("open_task_${task.id}")
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = "Open externally",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(
                        onClick = onShare,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("share_task_${task.id}")
                    ) {
                        Icon(
                            Icons.Default.Share,
                            contentDescription = "Share file",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("delete_task_${task.id}")
                    ) {
                        Icon(
                            Icons.Default.DeleteOutline,
                            contentDescription = "Delete download",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CompletedMediaMxGridCard(
    task: DownloadTaskEntity,
    resumeInfo: PlaybackResumeInfo?,
    onPlayOrOpen: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit
) {
    val meta = rememberLocalMediaMetadata(task)
    val sizeBytes = task.totalBytes.takeIf { it > 0L } ?: task.downloadedBytes

    TechnicalSurfaceCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onPlayOrOpen)
            .testTag("download_card_${task.id}")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            MxMediaThumbnailStage(
                task = task,
                meta = meta,
                resumeInfo = resumeInfo,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
            )
            Column(
                modifier = Modifier.padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = task.fileName,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = FormatUtils.formatBytes(sizeBytes),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row {
                        IconButton(
                            onClick = onShare,
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                Icons.Default.Share,
                                contentDescription = "Share file",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        IconButton(
                            onClick = onDelete,
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                Icons.Default.DeleteOutline,
                                contentDescription = "Delete download",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyQueueCard(onAddClick: () -> Unit) {
    TechnicalSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Image(
                painter = painterResource(id = R.drawable.empty_queue_art_1796393541130),
                contentDescription = "Empty download queue illustration",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(160.dp)
                    .clip(MaterialTheme.shapes.medium)
            )
            Text(
                text = stringResource(R.string.queue_empty_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.queue_empty_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(
                onClick = onAddClick,
                modifier = Modifier.testTag("empty_add_download_button")
            ) {
                Icon(Icons.Default.Link, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.add_download))
            }
        }
    }
}

@Composable
private fun DownloadTaskCard(
    item: DownloadTaskWithSegments,
    engineModeLabel: String? = null,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onOpenInBrowser: (() -> Unit)? = null,
    onDelete: () -> Unit
) {
    val task = item.task
    var expanded by rememberSaveable(task.id) { mutableStateOf(false) }

    val progressFraction = when {
        task.status == DownloadStatus.COMPLETED -> 1f
        task.totalBytes > 0L -> (task.downloadedBytes.toFloat() / task.totalBytes.toFloat()).coerceIn(0f, 1f)
        else -> 0f
    }
    val percent = (progressFraction * 100).roundToInt()

    TechnicalSurfaceCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("download_card_${task.id}"),
        highlighted = task.status == DownloadStatus.ACTIVE
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = task.fileName,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = task.url,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(8.dp))
                DownloadStatusBadge(status = task.status)
            }

            SegmentedProgressStrip(
                segments = item.segments,
                overallStatus = task.status
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val downloadedStr = FormatUtils.formatBytes(task.downloadedBytes)
                val totalStr = if (task.totalBytes > 0L) FormatUtils.formatBytes(task.totalBytes) else "Stream"
                val leftStatusText = if (task.totalBytes <= 0L && task.taskMode != DownloadTaskMode.DIRECT) {
                    if (task.status == DownloadStatus.ACTIVE) "$downloadedStr • Merging to MP4..." else "$downloadedStr • ${task.taskMode.name.replace('_', ' ')}"
                } else {
                    "$downloadedStr / $totalStr ($percent%)"
                }
                Text(
                    text = leftStatusText,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                val telemetryRight = when (task.status) {
                    DownloadStatus.ACTIVE -> {
                        val rem = (task.totalBytes - task.downloadedBytes).coerceAtLeast(0L)
                        if (task.totalBytes > 0L) {
                            "${FormatUtils.formatSpeed(task.speedBytesPerSec)} • ETA ${FormatUtils.formatEta(rem, task.speedBytesPerSec)}"
                        } else {
                            FormatUtils.formatSpeed(task.speedBytesPerSec)
                        }
                    }
                    else -> when (task.taskMode) {
                        DownloadTaskMode.HLS_MERGE -> "HLS -> MP4"
                        DownloadTaskMode.SPLIT_MUX -> "DASH MUX"
                        DownloadTaskMode.DIRECT -> "${task.segmentCount} SEG${if (task.segmentCount > 1) "S" else ""} • ${if (task.supportsRange) "RANGE" else "SINGLE"}"
                    }
                }
                val displayEngineLabel = engineModeLabel?.takeIf { it.isNotBlank() }
                    ?: if (task.status == DownloadStatus.ACTIVE) stringResource(R.string.engine_native_badge) else null
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (displayEngineLabel != null) {
                        val isBridge = displayEngineLabel.contains("CHROMIUM", ignoreCase = true) ||
                            displayEngineLabel.contains("BRIDGE", ignoreCase = true)
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = if (isBridge) {
                                MaterialTheme.colorScheme.secondary.copy(alpha = 0.16f)
                            } else {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                            },
                            border = BorderStroke(
                                1.dp,
                                if (isBridge) {
                                    MaterialTheme.colorScheme.secondary.copy(alpha = 0.55f)
                                } else {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                                }
                            ),
                            modifier = Modifier.testTag("engine_mode_badge_${task.id}")
                        ) {
                            Text(
                                text = displayEngineLabel,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isBridge) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Text(
                        text = telemetryRight,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (task.status == DownloadStatus.ACTIVE) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
            }

            if (!task.errorMessage.isNullOrBlank()) {
                val classified = remember(task.errorMessage) {
                    AppErrorHandler.classify(rawMessage = task.errorMessage)
                }
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.gnColors.danger.copy(alpha = 0.08f),
                    border = BorderStroke(1.dp, MaterialTheme.gnColors.danger.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.WarningAmber,
                                contentDescription = null,
                                tint = MaterialTheme.gnColors.danger,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = classified.title,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.gnColors.danger
                            )
                        }
                        Text(
                            text = classified.suggestion,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (task.status == DownloadStatus.FAILED) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                TextButton(
                                    onClick = onResume,
                                    modifier = Modifier.testTag("retry_error_task_${task.id}")
                                ) {
                                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Retry")
                                }
                                if (onOpenInBrowser != null) {
                                    TextButton(
                                        onClick = onOpenInBrowser,
                                        modifier = Modifier.testTag("recapture_task_${task.id}")
                                    ) {
                                        Icon(Icons.Default.Language, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Re-capture")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    when (task.status) {
                        DownloadStatus.ACTIVE, DownloadStatus.QUEUED, DownloadStatus.PROBING -> {
                            IconButton(
                                onClick = onPause,
                                modifier = Modifier.testTag("pause_task_${task.id}")
                            ) {
                                Icon(Icons.Default.Pause, contentDescription = "Pause download")
                            }
                        }
                        DownloadStatus.PAUSED, DownloadStatus.RECOVERABLE -> {
                            IconButton(
                                onClick = onResume,
                                modifier = Modifier.testTag("resume_task_${task.id}")
                            ) {
                                Icon(
                                    Icons.Default.PlayArrow,
                                    contentDescription = "Resume download",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        DownloadStatus.FAILED -> {
                            IconButton(
                                onClick = onResume,
                                modifier = Modifier.testTag("retry_task_${task.id}")
                            ) {
                                Icon(
                                    Icons.Default.Refresh,
                                    contentDescription = "Retry download",
                                    tint = MaterialTheme.gnColors.warning
                                )
                            }
                        }
                        DownloadStatus.COMPLETED -> Unit
                    }

                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier.testTag("delete_task_${task.id}")
                    ) {
                        Icon(
                            Icons.Default.DeleteOutline,
                            contentDescription = "Delete download",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (item.segments.isNotEmpty()) {
                    TextButton(
                        onClick = { expanded = !expanded },
                        modifier = Modifier.testTag("expand_segments_${task.id}")
                    ) {
                        Text(if (expanded) "Hide Segments" else "Segments (${item.segments.size})")
                        Icon(
                            imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    HorizontalDivider(color = MaterialTheme.gnColors.borderSubtle)
                    item.segments.sortedBy { it.segmentIndex }.forEach { seg ->
                        val segTotal = if (seg.endByte >= seg.startByte) seg.endByte - seg.startByte + 1L else -1L
                        val segPct = if (segTotal > 0L) ((seg.downloadedBytes * 100L) / segTotal).toInt().coerceIn(0, 100) else 0
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "T${seg.segmentIndex + 1} [${seg.startByte}..${if (seg.endByte >= 0) seg.endByte else "*"}]",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "${FormatUtils.formatBytes(seg.downloadedBytes)} ($segPct%) • ${seg.status.name}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddDownloadSheet(
    initialUrl: String,
    defaultSegments: Int,
    probeState: UrlProbeUiState,
    onDismiss: () -> Unit,
    onProbe: (String) -> Unit,
    onOpenInBrowser: (String) -> Unit,
    onSearchDiscover: (String) -> Unit,
    onStart: (String, String?, Int, com.example.download.UrlProbeResult?) -> Unit
) {
    val context = LocalContext.current
    var urlInput by rememberSaveable(initialUrl) { mutableStateOf(initialUrl) }
    var customName by rememberSaveable { mutableStateOf("") }
    var segmentSlider by rememberSaveable { mutableFloatStateOf(defaultSegments.toFloat()) }
    val gn = MaterialTheme.gnColors

    val probedResult = (probeState as? UrlProbeUiState.Ready)?.result
    LaunchedEffect(probedResult) {
        if (probedResult != null && customName.isBlank()) {
            customName = probedResult.fileName
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = gn.glassSheetSurface
    ) {
        FrostedSheetBackdrop {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
            Text(
                text = stringResource(R.string.add_download),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface
            )

            OutlinedTextField(
                value = urlInput,
                onValueChange = { urlInput = it },
                label = { Text("Video Page, HLS (.m3u8) or Direct File URL") },
                placeholder = { Text(stringResource(R.string.url_hint)) },
                singleLine = true,
                trailingIcon = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (urlInput.isNotBlank()) {
                            IconButton(
                                onClick = { urlInput = "" },
                                modifier = Modifier.testTag("clear_url_button")
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "Clear URL")
                            }
                        }
                        IconButton(
                            onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                val clip = cm?.primaryClip?.getItemAt(0)?.text?.toString()
                                if (!clip.isNullOrBlank()) {
                                    urlInput = clip.trim()
                                }
                            },
                            modifier = Modifier.testTag("paste_url_button")
                        ) {
                            Icon(Icons.Default.ContentPaste, contentDescription = "Paste URL from clipboard")
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("url_input_field")
            )

            OutlinedTextField(
                value = customName,
                onValueChange = { customName = it },
                label = { Text("Filename (optional)") },
                placeholder = { Text(stringResource(R.string.filename_hint)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("filename_input_field")
            )

            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Parallel Segments",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "${segmentSlider.roundToInt()} connections",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Slider(
                    value = segmentSlider,
                    onValueChange = { segmentSlider = it },
                    valueRange = 1f..8f,
                    steps = 6,
                    modifier = Modifier.testTag("segments_slider")
                )
            }

            when (probeState) {
                is UrlProbeUiState.Probing -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(
                            text = "Resolving video qualities, playlists, and byte-range support...",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                is UrlProbeUiState.Ready -> {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = gn.glassElevated,
                        border = BorderStroke(1.dp, gn.glassBorderBottom)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "Size: ${FormatUtils.formatBytes(probeState.result.totalBytes)} • ${probeState.result.mimeType}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = if (probeState.result.supportsRange) {
                                    "Multi-segment Range supported (HTTP ${probeState.result.statusCode})"
                                } else {
                                    "Single-stream transfer (server does not advertise Accept-Ranges)"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (probeState.result.supportsRange) {
                                    MaterialTheme.gnColors.success
                                } else {
                                    MaterialTheme.gnColors.warning
                                }
                            )
                        }
                    }
                }
                is UrlProbeUiState.QualityPickerReady -> Unit
                is UrlProbeUiState.Error -> {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = Color.Transparent,
                        border = BorderStroke(
                            1.dp,
                            Brush.linearGradient(
                                listOf(
                                    MaterialTheme.gnColors.warning.copy(alpha = 0.55f),
                                    gn.glassBorderBottom
                                )
                            )
                        )
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    Brush.linearGradient(
                                        listOf(
                                            MaterialTheme.gnColors.warning.copy(alpha = 0.12f),
                                            gn.glassElevated
                                        )
                                    )
                                )
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.WarningAmber,
                                    contentDescription = null,
                                    tint = MaterialTheme.gnColors.warning,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = probeState.message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            val targetUrl = probeState.failedUrl.ifBlank { urlInput.trim() }
                            if (targetUrl.isNotBlank()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    GradientActionButton(
                                        onClick = { onOpenInBrowser(targetUrl) },
                                        modifier = Modifier
                                            .weight(1.2f)
                                            .height(48.dp)
                                            .testTag("add_sheet_open_browser_button")
                                    ) {
                                        Icon(Icons.Default.Language, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("IDM Browser", maxLines = 1)
                                    }
                                    OutlinedButton(
                                        onClick = { onSearchDiscover("") },
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(48.dp)
                                            .testTag("add_sheet_search_discover_button")
                                    ) {
                                        Icon(Icons.Default.Explore, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Discover", maxLines = 1)
                                    }
                                }
                            }
                        }
                    }
                }
                UrlProbeUiState.Idle -> Unit
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = { onProbe(urlInput.trim()) },
                    enabled = urlInput.isNotBlank() && probeState !is UrlProbeUiState.Probing,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("probe_url_button")
                ) {
                    Text(stringResource(R.string.probe_url))
                }
                GradientActionButton(
                    onClick = {
                        val cleanedUrl = urlInput.trim()
                        val looksDirectBinary = Regex(
                            "\\.(mp4|m4v|mp3|m4a|webm|mkv|ogg|flac|wav|zip|rar|7z|pdf|apk|bin|tar|gz)(\\?|$)",
                            RegexOption.IGNORE_CASE
                        ).containsMatchIn(cleanedUrl)
                        if (probedResult == null && !looksDirectBinary) {
                            onProbe(cleanedUrl)
                        } else {
                            onStart(
                                cleanedUrl,
                                customName.trim().takeIf { it.isNotBlank() },
                                segmentSlider.roundToInt(),
                                probedResult
                            )
                        }
                    },
                    enabled = urlInput.isNotBlank() && probeState !is UrlProbeUiState.Probing,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("start_download_button")
                ) {
                    Text(stringResource(R.string.start_download))
                }
            }
        }
        }
    }
}
