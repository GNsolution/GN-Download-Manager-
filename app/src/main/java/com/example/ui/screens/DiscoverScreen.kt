package com.example.ui.screens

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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Hd
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.SubcomposeAsyncImage
import com.example.data.db.DownloadStatus
import com.example.data.db.DownloadTaskEntity
import com.example.data.feed.DiscoverCategory
import com.example.data.feed.DiscoverMediaItem
import com.example.data.feed.MediaDownloadOption
import com.example.data.feed.ResolvedPlaybackMedia
import com.example.browser.DetectedStream
import com.example.browser.DetectorAssetLoader
import com.example.browser.GnMediaJsBridge
import com.example.browser.SnifferUrlMatcher
import com.example.download.DownloadProber
import com.example.media.GnPlayerFactory
import com.example.media.VideoFrameThumbCache
import com.example.ui.components.FrostedSheetBackdrop
import com.example.ui.components.GradientActionButton
import com.example.ui.components.TechnicalSurfaceCard
import com.example.ui.components.UnifiedQualityPickerSheet
import com.example.ui.theme.gnColors
import com.example.ui.viewmodel.DiscoverViewModel
import com.example.ui.viewmodel.QualityPickerState
import com.example.util.FormatUtils
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private data class PortalShortcut(
    val label: String,
    val url: String,
    val icon: ImageVector
)

private val OPEN_PORTALS = listOf(
    PortalShortcut("YouTube", "https://m.youtube.com", Icons.Default.PlayCircle),
    PortalShortcut("Open Movies", "https://archive.org/details/movies", Icons.Default.Movie),
    PortalShortcut("Open Music", "https://archive.org/details/audio", Icons.Default.MusicNote),
    PortalShortcut("Wikimedia", "https://commons.wikimedia.org/wiki/Category:Videos", Icons.Default.Public),
    PortalShortcut("Live Audio", "https://archive.org/details/etree", Icons.Default.VideoLibrary),
    PortalShortcut("Web Sniffer", "https://duckduckgo.com", Icons.Default.Language)
)

@Composable
fun DiscoverScreen(
    viewModel: DiscoverViewModel,
    onPlayMedia: (ResolvedPlaybackMedia) -> Unit,
    onOpenPortalInBrowser: (String) -> Unit,
    onOpenQueueTab: () -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val pickerState by viewModel.qualityPickerState.collectAsStateWithLifecycle()
    val keyboard = LocalSoftwareKeyboardController.current
    var blockedItemPrompt by remember { mutableStateOf<Pair<DiscoverMediaItem, String>?>(null) }
    var activeYouTubeItem by remember { mutableStateOf<DiscoverMediaItem?>(null) }
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshOnAppOpen()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val gn = MaterialTheme.gnColors

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 840.dp)
        ) {
            // Top Frosted Glass Search + Queue Badge Bar
            Surface(
                color = Color.Transparent,
                border = BorderStroke(1.dp, gn.glassBorderTop)
            ) {
                Box(
                    modifier = Modifier.background(
                        Brush.verticalGradient(listOf(gn.glassElevated, gn.glassSurface))
                    )
                ) {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = state.searchQuery,
                            onValueChange = { viewModel.updateSearchQuery(it) },
                            placeholder = { Text("Search songs, videos, movies (no sign-in)") },
                            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                            trailingIcon = {
                                if (state.searchQuery.isNotBlank()) {
                                    IconButton(onClick = {
                                        viewModel.updateSearchQuery("")
                                        viewModel.submitSearch()
                                    }) {
                                        Icon(Icons.Default.Close, contentDescription = "Clear search")
                                    }
                                }
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            textStyle = MaterialTheme.typography.bodyMedium,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(
                                onSearch = {
                                    keyboard?.hide()
                                    viewModel.submitSearch()
                                }
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("discover_search_input")
                        )

                        IconButton(
                            onClick = { viewModel.refreshFeed() },
                            modifier = Modifier.testTag("discover_refresh_button")
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = "Refresh feed")
                        }

                        IconButton(
                            onClick = onOpenQueueTab,
                            modifier = Modifier.testTag("discover_queue_shortcut")
                        ) {
                            BadgedBox(
                                badge = {
                                    if (state.activeQueueCount > 0) {
                                        Badge(containerColor = MaterialTheme.colorScheme.primary) {
                                            Text(
                                                text = state.activeQueueCount.toString(),
                                                color = MaterialTheme.colorScheme.onPrimary
                                            )
                                        }
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Download,
                                    contentDescription = "Open download queue",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }

                    // Category Tabs
                    ScrollableTabRow(
                        selectedTabIndex = DiscoverCategory.entries.indexOf(state.selectedCategory),
                        containerColor = Color.Transparent,
                        contentColor = MaterialTheme.colorScheme.primary,
                        edgePadding = 12.dp,
                        divider = {}
                    ) {
                        DiscoverCategory.entries.forEach { cat ->
                            val selected = cat == state.selectedCategory
                            Tab(
                                selected = selected,
                                onClick = { viewModel.selectCategory(cat) },
                                text = {
                                    Text(
                                        text = cat.label,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                    )
                                },
                                modifier = Modifier.testTag("discover_tab_${cat.name.lowercase()}")
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(
                                Brush.horizontalGradient(
                                    listOf(
                                        Color.Transparent,
                                        gn.accentGradientStart.copy(alpha = 0.45f),
                                        gn.accentGradientEnd.copy(alpha = 0.45f),
                                        Color.Transparent
                                    )
                                )
                            )
                    )
                }
                }
            }

            // Main Vertical Feed
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Quick Open-Access Portals Row
                item {
                    LazyRow(
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        items(OPEN_PORTALS) { portal ->
                            PortalShortcutItem(
                                shortcut = portal,
                                onClick = { onOpenPortalInBrowser(portal.url) }
                            )
                        }
                    }
                }

                // Interest Profile Banner & Tappable Interest Chips
                item {
                    InterestBannerCard(
                        summaryLabel = state.interestProfile.summaryLabel,
                        keywords = state.interestProfile.topKeywords,
                        onKeywordClick = { kw -> viewModel.searchByKeyword(kw) },
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                }

                // Live YouTube Recommendations Shelf (Guest Mode / No Sign-In)
                if (state.youtubeRecommendations.isNotEmpty() && state.selectedCategory != DiscoverCategory.YOUTUBE) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.PlayCircle,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = "YouTube Picks (No Sign-In)",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onBackground
                                    )
                                }
                                TextButton(
                                    onClick = { viewModel.selectCategory(DiscoverCategory.YOUTUBE) },
                                    modifier = Modifier.testTag("discover_youtube_see_all")
                                ) {
                                    Text("See All")
                                }
                            }
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                items(state.youtubeRecommendations, key = { it.id }) { ytItem ->
                                    YouTubeRecommendationPillCard(
                                        item = ytItem,
                                        onWatch = {
                                            viewModel.resolveAndPlay(
                                                item = ytItem,
                                                onReadyToPlay = onPlayMedia,
                                                onError = { activeYouTubeItem = ytItem }
                                            )
                                        },
                                        onFindDownload = { viewModel.openQualityPicker(ytItem) }
                                    )
                                }
                            }
                        }
                    }
                }

                // Recent Downloads Live Updates Carousel
                if (state.recentDownloads.isNotEmpty()) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Recent Downloads",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onBackground
                                )
                                TextButton(onClick = onOpenQueueTab) {
                                    Text("View All")
                                }
                            }
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                items(state.recentDownloads, key = { it.id }) { task ->
                                    RecentDownloadPillCard(
                                        task = task,
                                        onClick = {
                                            if (task.status == DownloadStatus.COMPLETED && !task.outputUri.isNullOrBlank()) {
                                                val isAudio = task.mimeType.startsWith("audio/") ||
                                                    task.fileName.endsWith(".mp3", true) ||
                                                    task.fileName.endsWith(".m4a", true)
                                                onPlayMedia(
                                                    ResolvedPlaybackMedia(
                                                        title = task.fileName,
                                                        subtitle = "Recent Download",
                                                        url = task.outputUri,
                                                        mimeType = task.mimeType,
                                                        isAudioOnly = isAudio
                                                    )
                                                )
                                            } else {
                                                onOpenQueueTab()
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                }

                state.errorMessage?.let { errMsg ->
                    item {
                        TechnicalSurfaceCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = errMsg,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.gnColors.warning,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(
                                    onClick = { viewModel.refreshFeed() },
                                    modifier = Modifier.testTag("discover_error_retry_button")
                                ) {
                                    Text("Retry")
                                }
                            }
                        }
                    }
                }

                if (state.isLoading && state.items.isEmpty()) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(220.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator()
                        }
                    }
                } else if (state.items.isEmpty()) {
                    item {
                        TechnicalSurfaceCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                        ) {
                            Column(
                                modifier = Modifier.padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "No matching media items found",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                OutlinedButton(onClick = {
                                    viewModel.updateSearchQuery("")
                                    viewModel.refreshFeed()
                                }) {
                                    Text("Reset Filters")
                                }
                            }
                        }
                    }
                } else {
                    items(state.items, key = { it.id }) { item ->
                        val activePreview = state.activeInlinePreview
                            ?.takeIf { it.first == item.id }
                            ?.second
                        DiscoverMediaCard(
                            item = item,
                            isResolvingPlay = state.resolvingPlayId == item.id,
                            isResolvingPreview = state.resolvingPreviewId == item.id,
                            inlinePreviewEnabled = state.inlinePreviewEnabled,
                            activePreviewMedia = activePreview,
                            onTogglePreview = {
                                viewModel.toggleInlinePreview(item) { errMsg ->
                                    if (item.youtubeVideoId != null) {
                                        activeYouTubeItem = item
                                    } else if (!item.sourcePageUrl.isNullOrBlank()) {
                                        blockedItemPrompt = item to errMsg
                                    } else {
                                        onShowMessage(errMsg)
                                    }
                                }
                            },
                            onExpandPreview = { previewMedia ->
                                viewModel.stopInlinePreview()
                                onPlayMedia(previewMedia)
                            },
                            onStopPreview = {
                                viewModel.stopInlinePreview()
                            },
                            onPlayClick = {
                                viewModel.resolveAndPlay(
                                    item = item,
                                    onReadyToPlay = onPlayMedia,
                                    onError = { errMsg ->
                                        if (item.youtubeVideoId != null) {
                                            activeYouTubeItem = item
                                        } else if (!item.sourcePageUrl.isNullOrBlank()) {
                                            blockedItemPrompt = item to errMsg
                                        } else {
                                            onShowMessage(errMsg)
                                        }
                                    }
                                )
                            },
                            onDownloadClick = {
                                viewModel.openQualityPicker(item)
                            },
                            onOpenInBrowser = onOpenPortalInBrowser,
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )
                    }

                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            if (state.selectedCategory == DiscoverCategory.YOUTUBE) {
                                OutlinedButton(
                                    onClick = { onOpenPortalInBrowser("https://m.youtube.com") },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("discover_open_youtube_browser_button")
                                ) {
                                    Icon(Icons.Default.Language, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("Open YouTube in Guest Browser (No Sign-In)")
                                }
                            } else {
                                OutlinedButton(
                                    onClick = { viewModel.loadMore() },
                                    enabled = !state.isLoadingMore,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("discover_load_more_button")
                                ) {
                                    if (state.isLoadingMore) {
                                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                        Spacer(Modifier.width(8.dp))
                                    }
                                    Text(if (state.isLoadingMore) "Loading more..." else "Load More Videos & Audio")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    when (val pState = pickerState) {
        QualityPickerState.Hidden -> Unit
        else -> {
            val currentItem = when (pState) {
                is QualityPickerState.Loading -> pState.item
                is QualityPickerState.Ready -> pState.item
                is QualityPickerState.Error -> pState.item
                QualityPickerState.Hidden -> null
            }
            if (currentItem != null) {
                val resolvedData = (pState as? QualityPickerState.Ready)?.resolved
                val isResolving = pState is QualityPickerState.Loading
                val errorNotice = (pState as? QualityPickerState.Error)?.message
                val variants = resolvedData?.variants.orEmpty()
                val stageText = (pState as? QualityPickerState.Loading)?.stageText
                    ?: "Parsing video resolutions (1080p, 720p, 360p) and audio tracks..."

                UnifiedQualityPickerSheet(
                    title = resolvedData?.title?.ifBlank { currentItem.title } ?: currentItem.title,
                    sourceDomain = resolvedData?.sourceDomain?.ifBlank { currentItem.creator } ?: currentItem.creator,
                    thumbnailUrl = resolvedData?.thumbnailUrl ?: currentItem.thumbnailUrl,
                    isResolving = isResolving,
                    variants = variants,
                    isProtectedBlobSite = resolvedData?.isProtectedBlobSite ?: (pState is QualityPickerState.Error && currentItem.youtubeVideoId != null),
                    noticeMessage = errorNotice ?: resolvedData?.noticeMessage,
                    defaultSegments = (pState as? QualityPickerState.Ready)?.defaultSegments ?: 4,
                    resolvingStageText = stageText,
                    onRescan = { viewModel.openQualityPicker(currentItem, forceRefresh = true) },
                    onWatchFree = if (currentItem.youtubeVideoId != null) {
                        {
                            viewModel.dismissQualityPicker()
                            activeYouTubeItem = currentItem
                        }
                    } else null,
                    onOpenInBrowser = {
                        val targetUrl = currentItem.sourcePageUrl
                            ?: currentItem.youtubeVideoId?.let { "https://m.youtube.com/watch?v=$it" }
                            ?: currentItem.directMediaUrl.orEmpty()
                        viewModel.dismissQualityPicker()
                        if (targetUrl.isNotBlank()) {
                            onOpenPortalInBrowser(targetUrl)
                        }
                    },
                    onPreviewVariant = { variant ->
                        viewModel.dismissQualityPicker()
                        val mappedOpts = variants.map { v ->
                            MediaDownloadOption(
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
                                sourcePageUrl = v.sourcePageUrl ?: currentItem.sourcePageUrl
                            )
                        }
                        onPlayMedia(
                            ResolvedPlaybackMedia(
                                title = currentItem.title,
                                subtitle = "${currentItem.creator} • ${variant.label}",
                                url = variant.videoUrl,
                                mimeType = variant.mimeType,
                                isAudioOnly = variant.isAudioOnly,
                                qualityOptions = mappedOpts,
                                headers = variant.headers,
                                thumbnailUrl = resolvedData?.thumbnailUrl ?: currentItem.thumbnailUrl,
                                sourcePageUrl = variant.sourcePageUrl ?: currentItem.sourcePageUrl
                            )
                        )
                    },
                    onDownloadVariant = { variant, segments, extractAudioAfter ->
                        viewModel.enqueueResolvedVariant(
                            item = currentItem,
                            variant = variant,
                            segments = segments,
                            extractAudioAfter = extractAudioAfter,
                            onQueued = onShowMessage
                        )
                    },
                    onDismiss = { viewModel.dismissQualityPicker() }
                )
            }
        }
    }

    activeYouTubeItem?.let { ytItem ->
        YouTubeNoSignInPlayerSheet(
            item = ytItem,
            onOpenInBrowser = {
                val url = ytItem.sourcePageUrl ?: "https://m.youtube.com/watch?v=${ytItem.youtubeVideoId}"
                activeYouTubeItem = null
                onOpenPortalInBrowser(url)
            },
            onFindDownloadable = { captured, headers ->
                activeYouTubeItem = null
                viewModel.openQualityPickerWithCapturedStreams(ytItem, captured, headers)
            },
            onDismiss = { activeYouTubeItem = null }
        )
    }

    blockedItemPrompt?.let { (blockedItem, reason) ->
        AlertDialog(
            onDismissRequest = { blockedItemPrompt = null },
            title = { Text("Open Stream in Web Player?") },
            text = {
                Text(
                    "${blockedItem.title}\n\n$reason",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val url = blockedItem.sourcePageUrl
                        blockedItemPrompt = null
                        if (!url.isNullOrBlank()) {
                            onOpenPortalInBrowser(url)
                        }
                    },
                    modifier = Modifier.testTag("blocked_stream_open_browser_button")
                ) {
                    Text("Open in Browser")
                }
            },
            dismissButton = {
                TextButton(onClick = { blockedItemPrompt = null }) {
                    Text("Close")
                }
            }
        )
    }
}

@Composable
private fun InterestBannerCard(
    summaryLabel: String,
    keywords: List<String>,
    onKeywordClick: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    TechnicalSurfaceCard(
        modifier = modifier.fillMaxWidth(),
        highlighted = keywords.isNotEmpty()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = summaryLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (keywords.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(keywords) { kw ->
                        AssistChip(
                            onClick = { onKeywordClick(kw) },
                            label = { Text("Related: $kw", style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.testTag("interest_chip_$kw")
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RecentDownloadPillCard(
    task: DownloadTaskEntity,
    onClick: () -> Unit
) {
    val isDone = task.status == DownloadStatus.COMPLETED
    val progress = if (task.totalBytes > 0L) {
        (task.downloadedBytes.toFloat() / task.totalBytes.toFloat()).coerceIn(0f, 1f)
    } else 0f

    val gn = MaterialTheme.gnColors
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = gn.glassSurface,
        border = BorderStroke(
            1.dp,
            if (isDone) gn.success.copy(alpha = 0.55f) else gn.accentGradientStart.copy(alpha = 0.55f)
        ),
        modifier = Modifier
            .width(210.dp)
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onClick)
            .testTag("recent_download_pill_${task.id}")
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = if (isDone) Icons.Default.PlayCircle else Icons.Default.Download,
                    contentDescription = null,
                    tint = if (isDone) MaterialTheme.gnColors.success else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = task.fileName,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (!isDone && task.status == DownloadStatus.ACTIVE) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Text(
                text = if (isDone) "Tap to test in player • ${FormatUtils.formatBytes(task.totalBytes)}"
                else "${task.status.name} • ${(progress * 100).toInt()}%",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun PortalShortcutItem(
    shortcut: PortalShortcut,
    onClick: () -> Unit
) {
    val gn = MaterialTheme.gnColors
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .clip(MaterialTheme.shapes.small)
            .clickable(onClick = onClick)
            .padding(4.dp)
            .testTag("portal_${shortcut.label.lowercase().replace(' ', '_')}")
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(52.dp)
                .clip(CircleShape)
                .background(
                    Brush.linearGradient(
                        listOf(
                            gn.glassElevated,
                            gn.accentGradientStart.copy(alpha = 0.14f)
                        )
                    )
                )
                .border(
                    width = 1.25.dp,
                    brush = Brush.linearGradient(
                        listOf(
                            gn.accentGradientStart.copy(alpha = 0.65f),
                            gn.accentGradientEnd.copy(alpha = 0.45f)
                        )
                    ),
                    shape = CircleShape
                )
        ) {
            Icon(
                imageVector = shortcut.icon,
                contentDescription = shortcut.label,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp)
            )
        }
        Text(
            text = shortcut.label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1
        )
    }
}

@Composable
private fun DiscoverMediaCard(
    item: DiscoverMediaItem,
    isResolvingPlay: Boolean,
    isResolvingPreview: Boolean,
    inlinePreviewEnabled: Boolean,
    activePreviewMedia: ResolvedPlaybackMedia?,
    onTogglePreview: () -> Unit,
    onExpandPreview: (ResolvedPlaybackMedia) -> Unit,
    onStopPreview: () -> Unit,
    onPlayClick: () -> Unit,
    onDownloadClick: () -> Unit,
    onOpenInBrowser: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    TechnicalSurfaceCard(
        modifier = modifier
            .fillMaxWidth()
            .testTag("discover_card_${item.id}"),
        highlighted = activePreviewMedia != null
    ) {
        Column {
            // 16:9 Media Thumbnail OR Active Inline Live Preview
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(MaterialTheme.gnColors.elevatedSurface)
                    .clickable(
                        enabled = !isResolvingPlay && activePreviewMedia == null,
                        onClick = onPlayClick
                    )
            ) {
                if (activePreviewMedia != null) {
                    InlineLivePreviewPlayer(
                        media = activePreviewMedia,
                        onExpandFullPlayer = { onExpandPreview(activePreviewMedia) },
                        onStop = onStopPreview,
                        onOpenSourcePage = activePreviewMedia.sourcePageUrl?.let { pageUrl ->
                            {
                                onStopPreview()
                                onOpenInBrowser(pageUrl)
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    SubcomposeAsyncImage(
                        model = item.thumbnailUrl,
                        contentDescription = item.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                        loading = {
                            PosterFallbackStage(item = item, isLoading = true)
                        },
                        error = {
                            var extractedFrame by remember(item.id) {
                                mutableStateOf<ImageBitmap?>(
                                    item.directMediaUrl?.let { VideoFrameThumbCache.getCached(it) }
                                )
                            }
                            LaunchedEffect(item.id, item.directMediaUrl, item.isAudioOnly) {
                                val directUrl = item.directMediaUrl
                                if (extractedFrame == null && !item.isAudioOnly && !directUrl.isNullOrBlank()) {
                                    val thumbHeaders = when {
                                        item.sourcePageUrl?.contains("wikimedia.org") == true ->
                                            mapOf("User-Agent" to com.example.data.feed.OpenMediaFeedRepository.WIKIMEDIA_UA)
                                        item.archiveIdentifier != null ->
                                            mapOf("Referer" to "https://archive.org/")
                                        else -> emptyMap()
                                    }
                                    extractedFrame = VideoFrameThumbCache.loadFrame(directUrl, thumbHeaders)
                                }
                            }
                            val frameBmp = extractedFrame
                            if (frameBmp != null) {
                                Image(
                                    bitmap = frameBmp,
                                    contentDescription = item.title,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else if (item.youtubeVideoId != null && !item.thumbnailUrl.endsWith("/hqdefault.jpg")) {
                                SubcomposeAsyncImage(
                                    model = "https://i.ytimg.com/vi/${item.youtubeVideoId}/hqdefault.jpg",
                                    contentDescription = item.title,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                    error = { PosterFallbackStage(item = item, isLoading = false) }
                                )
                            } else {
                                PosterFallbackStage(item = item, isLoading = false)
                            }
                        }
                    )

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        Color.Transparent,
                                        Color.Black.copy(alpha = 0.72f)
                                    )
                                )
                            )
                    )

                    // Top-left Interest match badge
                    item.interestTag?.let { tag ->
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.92f),
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(10.dp)
                        ) {
                            Text(
                                text = "For You • $tag",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }

                    // Top-right quick Live Preview badge for all playable cards
                    if (inlinePreviewEnabled) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = Color.Black.copy(alpha = 0.74f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)),
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(10.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(enabled = !isResolvingPreview, onClick = onTogglePreview)
                                .testTag("discover_thumb_preview_${item.id}")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                if (isResolvingPreview) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(12.dp),
                                        strokeWidth = 1.8.dp,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.Visibility,
                                        contentDescription = "Start live preview",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                                Text(
                                    text = if (isResolvingPreview) "Loading..." else "Live Preview",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White
                                )
                            }
                        }
                    }

                    // Centered Play Button
                    Surface(
                        shape = CircleShape,
                        color = Color.Black.copy(alpha = 0.72f),
                        border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary),
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(58.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            if (isResolvingPlay) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(24.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            } else {
                                Icon(
                                    imageVector = if (item.isAudioOnly) Icons.Default.MusicNote else Icons.Default.PlayArrow,
                                    contentDescription = "Play ${item.title}",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(30.dp)
                                )
                            }
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = Color.Black.copy(alpha = 0.74f),
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(10.dp)
                    ) {
                        Text(
                            text = item.viewsLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }

                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = Color.Black.copy(alpha = 0.74f),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(10.dp)
                    ) {
                        Text(
                            text = "${item.mediaTypeLabel} • ${item.durationLabel}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            // Title + Creator + Live Preview / Play / Quality Controls
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.size(28.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (item.isAudioOnly) Icons.Default.AudioFile else Icons.Default.Movie,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                    Text(
                        text = item.creator,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (item.youtubeVideoId != null) {
                        if (inlinePreviewEnabled) {
                            OutlinedButton(
                                onClick = onTogglePreview,
                                enabled = !isResolvingPreview,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("discover_preview_${item.id}")
                            ) {
                                Icon(
                                    imageVector = if (activePreviewMedia != null) Icons.Default.Stop else Icons.Default.Visibility,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = when {
                                        activePreviewMedia != null -> "Stop"
                                        isResolvingPreview -> "..."
                                        else -> "Preview"
                                    },
                                    maxLines = 1
                                )
                            }
                        } else if (!item.sourcePageUrl.isNullOrBlank()) {
                            OutlinedButton(
                                onClick = { onOpenInBrowser(item.sourcePageUrl) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("discover_browser_${item.id}")
                            ) {
                                Icon(Icons.Default.Language, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Browser", maxLines = 1)
                            }
                        }

                        OutlinedButton(
                            onClick = onPlayClick,
                            enabled = !isResolvingPlay,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("discover_play_${item.id}")
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Watch", maxLines = 1)
                        }

                        GradientActionButton(
                            onClick = onDownloadClick,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("discover_download_${item.id}")
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("MP4/MP3", maxLines = 1)
                        }
                    } else {
                        if (inlinePreviewEnabled) {
                            OutlinedButton(
                                onClick = onTogglePreview,
                                enabled = !isResolvingPreview,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("discover_preview_${item.id}")
                            ) {
                                Icon(
                                    imageVector = if (activePreviewMedia != null) Icons.Default.Stop else Icons.Default.Visibility,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = when {
                                        activePreviewMedia != null -> "Stop"
                                        isResolvingPreview -> "..."
                                        else -> "Preview"
                                    },
                                    maxLines = 1
                                )
                            }
                        }

                        OutlinedButton(
                            onClick = onPlayClick,
                            enabled = !isResolvingPlay,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("discover_play_${item.id}")
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Play", maxLines = 1)
                        }

                        GradientActionButton(
                            onClick = onDownloadClick,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("discover_download_${item.id}")
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Quality", maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PosterFallbackStage(
    item: DiscoverMediaItem,
    isLoading: Boolean
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.linearGradient(
                    listOf(
                        MaterialTheme.gnColors.elevatedSurface,
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f),
                        MaterialTheme.colorScheme.surface
                    )
                )
            )
            .padding(horizontal = 16.dp, vertical = 22.dp)
    ) {
        Icon(
            imageVector = if (item.isAudioOnly) Icons.Default.MusicNote else Icons.Default.Movie,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
            modifier = Modifier
                .size(88.dp)
                .align(Alignment.CenterEnd)
        )
        Column(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .fillMaxWidth(0.78f),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = item.mediaTypeLabel.uppercase(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = item.creator,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (isLoading) {
            CircularProgressIndicator(
                modifier = Modifier
                    .size(18.dp)
                    .align(Alignment.BottomEnd),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
            )
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun InlineLivePreviewPlayer(
    media: ResolvedPlaybackMedia,
    onExpandFullPlayer: () -> Unit,
    onStop: () -> Unit,
    onOpenSourcePage: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var activeUrl by remember(media.url) { mutableStateOf(media.url) }
    val initialOption = remember(media.url) {
        media.qualityOptions.firstOrNull { it.url == media.url } ?: media.qualityOptions.firstOrNull()
    }
    var activeAudioUrl by remember(media.url) { mutableStateOf(initialOption?.audioUrl) }
    var activeHeaders by remember(media.url) {
        mutableStateOf(initialOption?.headers?.ifEmpty { media.headers } ?: media.headers)
    }
    var activeIsAudio by remember(media.url) { mutableStateOf(media.isAudioOnly) }
    var activeMimeType by remember(media.url) { mutableStateOf(initialOption?.mimeType ?: media.mimeType) }
    val failedUrls = remember(media.url) { mutableStateListOf<String>() }

    val exoPlayer = remember(context, media.url, media.headers) {
        GnPlayerFactory.createExoPlayer(context, media.headers).apply {
            val audioAttrs = AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(if (media.isAudioOnly) C.AUDIO_CONTENT_TYPE_MUSIC else C.AUDIO_CONTENT_TYPE_MOVIE)
                .build()
            setAudioAttributes(audioAttrs, false)
            repeatMode = Player.REPEAT_MODE_ONE
            volume = 0f
            playWhenReady = true
        }
    }

    var isMuted by remember(media.url) { mutableStateOf(true) }
    var isPlaying by remember(media.url) { mutableStateOf(true) }
    var webIsPlaying by remember(media.url) { mutableStateOf(true) }
    var isBuffering by remember(media.url) { mutableStateOf(true) }
    var hasRenderedFirstFrame by remember(media.url) { mutableStateOf(false) }
    var previewError by remember(media.url) { mutableStateOf<String?>(null) }
    var useWebFallback by remember(media.url, media.preferWebFallback) {
        mutableStateOf(media.preferWebFallback)
    }
    var webPreviewView by remember(media.url) { mutableStateOf<WebView?>(null) }
    var elapsedMs by remember(media.url) { mutableLongStateOf(0L) }
    var durationMs by remember(media.url) { mutableLongStateOf(0L) }
    val effectiveIsPlaying = if (useWebFallback) webIsPlaying else isPlaying

    fun togglePreviewPlayback() {
        if (useWebFallback) {
            val nextPlay = !webIsPlaying
            webIsPlaying = nextPlay
            val js = if (nextPlay) {
                "document.querySelectorAll('video,audio').forEach(function(v){v.muted=${isMuted};var p=v.play();if(p&&p.catch)p.catch(function(){});});"
            } else {
                "document.querySelectorAll('video,audio').forEach(function(v){v.pause();});"
            }
            webPreviewView?.evaluateJavascript(js, null)
        } else {
            if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play()
        }
    }

    fun togglePreviewMute() {
        isMuted = !isMuted
        exoPlayer.volume = if (isMuted) 0f else 1f
        if (useWebFallback) {
            webPreviewView?.evaluateJavascript(
                "document.querySelectorAll('video,audio').forEach(function(v){v.muted=${isMuted};});",
                null
            )
        }
    }

    DisposableEffect(media.url) {
        onDispose {
            runCatching {
                (webPreviewView?.parent as? ViewGroup)?.removeView(webPreviewView)
                webPreviewView?.stopLoading()
                webPreviewView?.destroy()
            }
            webPreviewView = null
        }
    }

    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onRenderedFirstFrame() {
                hasRenderedFirstFrame = true
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_READY) {
                    durationMs = exoPlayer.duration.coerceAtLeast(0L)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (activeUrl !in failedUrls) {
                    failedUrls += activeUrl
                }
                val fallback = media.qualityOptions.firstOrNull { opt ->
                    opt.url != activeUrl && opt.url !in failedUrls
                }
                if (fallback != null) {
                    activeIsAudio = fallback.isAudioOnly
                    activeMimeType = fallback.mimeType
                    activeHeaders = fallback.headers.ifEmpty { media.headers }
                    activeAudioUrl = fallback.audioUrl
                    activeUrl = fallback.url
                    return
                }
                val classified = com.example.util.AppErrorHandler.record("Inline Preview", error)
                val webTarget = (media.sourcePageUrl ?: activeUrl).trim()
                if (webTarget.startsWith("http://") || webTarget.startsWith("https://")) {
                    isBuffering = false
                    previewError = null
                    useWebFallback = true
                    exoPlayer.pause()
                    return
                }
                isBuffering = false
                previewError = classified.title
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
            exoPlayer.release()
        }
    }

    LaunchedEffect(exoPlayer, activeUrl, activeAudioUrl, useWebFallback) {
        if (useWebFallback) {
            exoPlayer.pause()
            isBuffering = false
            return@LaunchedEffect
        }
        previewError = null
        isBuffering = true
        hasRenderedFirstFrame = false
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
    }

    LaunchedEffect(exoPlayer, useWebFallback, webPreviewView) {
        while (true) {
            if (useWebFallback) {
                webPreviewView?.evaluateJavascript(
                    "(function(){var m=document.querySelector('video,audio');if(!m)return '';return Math.round((m.currentTime||0)*1000)+'|'+Math.round((m.duration||0)*1000)+'|'+(m.paused?'0':'1');})();"
                ) { raw ->
                    val cleaned = raw?.trim()?.removeSurrounding("\"") ?: return@evaluateJavascript
                    val parts = cleaned.split('|')
                    if (parts.size == 3) {
                        val pMs = parts[0].toLongOrNull()
                        val dMs = parts[1].toLongOrNull()
                        if (pMs != null && pMs >= 0L) elapsedMs = pMs
                        if (dMs != null && dMs > 0L) durationMs = dMs
                        webIsPlaying = parts[2] == "1"
                    }
                }
                delay(500L)
            } else {
                elapsedMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                val dur = exoPlayer.duration
                if (dur > 0L) durationMs = dur
                delay(350L)
            }
        }
    }

    Box(
        modifier = modifier
            .background(Color.Black)
            .clickable(enabled = !useWebFallback && previewError == null) {
                if (exoPlayer.isPlaying) {
                    exoPlayer.pause()
                } else {
                    exoPlayer.play()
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
            val detectorScript = remember(context) {
                DetectorAssetLoader.buildDetectorInjectionScript(context, showOverlay = false)
            }
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        webPreviewView = this
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.mediaPlaybackRequiresUserGesture = false
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        settings.userAgentString = WebSettings.getDefaultUserAgent(ctx)
                        webChromeClient = WebChromeClient()
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): Boolean {
                                val target = request?.url?.toString().orEmpty()
                                if (!com.example.security.UrlSecurityValidator.isSafeExternalHttpUrlSyntaxOnly(target)) return true
                                if (target.lowercase().contains("accounts.google.com")) return true
                                return false
                            }

                            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                                view?.evaluateJavascript(detectorScript, null)
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                view?.evaluateJavascript(detectorScript, null)
                                view?.evaluateJavascript(SnifferUrlMatcher.BACKGROUND_AUTOPLAY_NUDGE_SCRIPT, null)
                                view?.evaluateJavascript(
                                    """
                                    (function(){
                                      try {
                                        var vids=document.querySelectorAll('video,audio');
                                        for(var i=0;i<vids.length;i++){ vids[i].muted=${isMuted}; }
                                        var s=document.createElement('style');
                                        s.textContent='ytm-mobile-topbar-renderer,ytm-engagement-panel-section-list-renderer,ytm-comment-section-renderer,.related-chips-slot-wrapper{display:none!important;}';
                                        (document.head||document.documentElement).appendChild(s);
                                      } catch(e){}
                                    })();
                                    """.trimIndent(),
                                    null
                                )
                            }
                        }
                        loadUrl(webTarget)
                    }
                }
            )
        } else if (!activeIsAudio) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        useController = false
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                        player = exoPlayer
                    }
                },
                update = { view ->
                    if (view.player !== exoPlayer) {
                        view.player = exoPlayer
                    }
                }
            )
            if (!hasRenderedFirstFrame && !media.thumbnailUrl.isNullOrBlank()) {
                SubcomposeAsyncImage(
                    model = media.thumbnailUrl,
                    contentDescription = media.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.gnColors.elevatedSurface),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Default.GraphicEq,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(44.dp)
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "LIVE AUDIO PREVIEW",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }

        if (!useWebFallback && isBuffering && previewError == null) {
            CircularProgressIndicator(
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(30.dp),
                strokeWidth = 2.5.dp
            )
        } else if (!useWebFallback && !isPlaying && previewError == null) {
            Surface(
                shape = CircleShape,
                color = Color.Black.copy(alpha = 0.72f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                modifier = Modifier.size(48.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = "Resume preview",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(26.dp)
                    )
                }
            }
        }

        previewError?.let { errText ->
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = Color.Black.copy(alpha = 0.88f),
                border = BorderStroke(1.dp, MaterialTheme.gnColors.warning.copy(alpha = 0.6f)),
                modifier = Modifier.padding(12.dp)
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = errText,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.gnColors.warning
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(
                            onClick = {
                                failedUrls.clear()
                                previewError = null
                                isBuffering = true
                                activeUrl = media.url
                                activeIsAudio = media.isAudioOnly
                                activeMimeType = initialOption?.mimeType ?: media.mimeType
                                activeAudioUrl = initialOption?.audioUrl
                                activeHeaders = initialOption?.headers?.ifEmpty { media.headers } ?: media.headers
                                val retrySource = GnPlayerFactory.buildMediaSource(
                                    context = context,
                                    videoUrl = activeUrl,
                                    audioUrl = activeAudioUrl,
                                    customHeaders = activeHeaders,
                                    mimeType = activeMimeType
                                )
                                exoPlayer.setMediaSource(retrySource)
                                exoPlayer.prepare()
                                exoPlayer.playWhenReady = true
                            },
                            modifier = Modifier.testTag("inline_preview_retry")
                        ) {
                            Text("Retry", color = MaterialTheme.colorScheme.primary)
                        }
                        TextButton(
                            onClick = onExpandFullPlayer,
                            modifier = Modifier.testTag("inline_preview_open_player")
                        ) {
                            Text("Player", color = Color.White)
                        }
                        if (onOpenSourcePage != null) {
                            TextButton(
                                onClick = onOpenSourcePage,
                                modifier = Modifier.testTag("inline_preview_open_browser")
                            ) {
                                Text("Browser", color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
        }

        // Top-left LIVE PREVIEW + elapsed timer badge
        Surface(
            shape = RoundedCornerShape(6.dp),
            color = Color.Black.copy(alpha = 0.72f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)),
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(10.dp)
        ) {
            val timer = if (durationMs > 0L) {
                "${FormatUtils.formatDurationMs(elapsedMs)} / ${FormatUtils.formatDurationMs(durationMs)}"
            } else {
                FormatUtils.formatDurationMs(elapsedMs)
            }
            Text(
                text = if (useWebFallback) {
                    if (durationMs > 0L || elapsedMs > 0L) "BROWSER • $timer" else "BROWSER PREVIEW"
                } else {
                    "PREVIEW • $timer"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }

        // Top-right Play/Pause, Mute, Expand to Cinema Player, Stop Preview controls
        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            IconButton(
                onClick = { togglePreviewPlayback() },
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.65f))
                    .testTag("inline_preview_play_pause")
            ) {
                Icon(
                    imageVector = if (effectiveIsPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = if (effectiveIsPlaying) "Pause preview" else "Play preview",
                    tint = Color.White,
                    modifier = Modifier.size(20.dp)
                )
            }
            IconButton(
                onClick = { togglePreviewMute() },
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.65f))
                    .testTag("inline_preview_mute")
            ) {
                Icon(
                    imageVector = if (isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                    contentDescription = if (isMuted) "Unmute preview" else "Mute preview",
                    tint = Color.White,
                    modifier = Modifier.size(20.dp)
                )
            }
            IconButton(
                onClick = onExpandFullPlayer,
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.65f))
                    .testTag("inline_preview_expand")
            ) {
                Icon(
                    imageVector = Icons.Default.Fullscreen,
                    contentDescription = "Open full player",
                    tint = Color.White,
                    modifier = Modifier.size(20.dp)
                )
            }
            IconButton(
                onClick = onStop,
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.65f))
                    .testTag("inline_preview_stop")
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Close inline preview",
                    tint = Color.White,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        val progress = if (durationMs > 0L) {
            (elapsedMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        } else 0f
        LinearProgressIndicator(
            progress = { progress },
            color = MaterialTheme.colorScheme.primary,
            trackColor = Color.White.copy(alpha = 0.2f),
            modifier = Modifier
                .fillMaxWidth()
                .height(3.dp)
                .align(Alignment.BottomCenter)
        )
    }
}


@Composable
private fun YouTubeRecommendationPillCard(
    item: DiscoverMediaItem,
    onWatch: () -> Unit,
    onFindDownload: () -> Unit
) {
    val gn = MaterialTheme.gnColors
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = gn.glassSurface,
        border = BorderStroke(
            1.dp,
            Brush.linearGradient(listOf(gn.glassBorderTop, gn.accentGradientStart.copy(alpha = 0.45f)))
        ),
        modifier = Modifier
            .width(204.dp)
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onWatch)
            .testTag("youtube_rec_${item.id}")
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(gn.elevatedSurface)
            ) {
                SubcomposeAsyncImage(
                    model = item.thumbnailUrl,
                    contentDescription = item.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                    loading = { PosterFallbackStage(item = item, isLoading = true) },
                    error = { PosterFallbackStage(item = item, isLoading = false) }
                )
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = Color.Black.copy(alpha = 0.72f),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                ) {
                    Text(
                        text = "NO SIGN-IN",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                Surface(
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.72f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(36.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = "Watch ${item.title}",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
            Column(
                modifier = Modifier.padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = item.title,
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
                        text = "${item.creator} • ${item.viewsLabel}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = onFindDownload,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Download,
                            contentDescription = "Find downloadable MP4/MP3",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun YouTubeNoSignInPlayerSheet(
    item: DiscoverMediaItem,
    onOpenInBrowser: () -> Unit,
    onFindDownloadable: (List<DetectedStream>, Map<String, String>) -> Unit,
    onDismiss: () -> Unit
) {
    val videoId = item.youtubeVideoId.orEmpty()
    val safeVideoId = remember(videoId) {
        videoId.replace(Regex("[^A-Za-z0-9_-]"), "")
    }
    val watchUrl = remember(safeVideoId) {
        "https://m.youtube.com/watch?v=$safeVideoId&app=m&has_verified=1"
    }
    val gn = MaterialTheme.gnColors
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var webViewGeneration by remember { mutableIntStateOf(0) }
    var embedFailed by remember { mutableStateOf(false) }
    var activeUserAgent by remember { mutableStateOf("") }
    val capturedStreams = remember(safeVideoId) { mutableStateListOf<DetectedStream>() }

    fun currentSessionHeaders(): Map<String, String> {
        val cookie = runCatching { CookieManager.getInstance().getCookie(watchUrl).orEmpty() }.getOrDefault("")
        return buildMap {
            if (activeUserAgent.isNotBlank()) put("User-Agent", activeUserAgent)
            if (cookie.isNotBlank()) put("Cookie", cookie)
            put("Referer", "https://m.youtube.com/")
        }
    }

    fun recordStream(stream: DetectedStream) {
        val newKey = SnifferUrlMatcher.canonicalMediaKey(stream.mediaUrl)
        if (capturedStreams.none { SnifferUrlMatcher.canonicalMediaKey(it.mediaUrl) == newKey }) {
            capturedStreams.add(stream)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { webViewRef?.removeJavascriptInterface("GnMediaBridge") }
            webViewRef?.stopLoading()
            webViewRef?.destroy()
            webViewRef = null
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
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleMedium,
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
                        text = "${item.creator} • Guest Mode Player (No Sign-In)",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (capturedStreams.isNotEmpty()) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                        } else {
                            gn.glassElevated
                        },
                        border = BorderStroke(1.dp, gn.glassBorderBottom)
                    ) {
                        Text(
                            text = if (capturedStreams.isNotEmpty()) {
                                "${capturedStreams.size} streams ready"
                            } else {
                                "Sniffing live..."
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (capturedStreams.isNotEmpty()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.Black),
                    contentAlignment = Alignment.Center
                ) {
                    if (embedFailed || safeVideoId.isBlank()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Guest player interrupted",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.gnColors.warning
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = {
                                    embedFailed = false
                                    webViewGeneration += 1
                                }) {
                                    Text("Retry", color = MaterialTheme.colorScheme.primary)
                                }
                                TextButton(onClick = onOpenInBrowser) {
                                    Text("Open Browser", color = Color.White)
                                }
                            }
                        }
                    } else {
                        key(webViewGeneration) {
                            AndroidView(
                                modifier = Modifier.fillMaxSize(),
                                factory = { ctx ->
                                    WebView(ctx).apply {
                                        webViewRef = this
                                        runCatching {
                                            setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
                                        }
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
                                        activeUserAgent = settings.userAgentString.orEmpty()
                                        runCatching {
                                            CookieManager.getInstance().setAcceptCookie(true)
                                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                                        }
                                        addJavascriptInterface(
                                            GnMediaJsBridge(
                                                currentPageUrlProvider = { watchUrl },
                                                currentPageTitleProvider = { item.title },
                                                onMediaDetected = { detected ->
                                                    post { recordStream(detected) }
                                                },
                                                onBlobPlayerDetected = { /* guest MSE active */ },
                                                defaultHeadersProvider = { currentSessionHeaders() }
                                            ),
                                            "GnMediaBridge"
                                        )
                                        webChromeClient = WebChromeClient()
                                        webViewClient = object : WebViewClient() {
                                            override fun shouldOverrideUrlLoading(
                                                view: WebView?,
                                                request: WebResourceRequest?
                                            ): Boolean {
                                                val target = request?.url?.toString().orEmpty()
                                                val lower = target.lowercase()
                                                if (!com.example.security.UrlSecurityValidator.isSafeExternalHttpUrlSyntaxOnly(target)) {
                                                    return true
                                                }
                                                if (lower.contains("accounts.google.com")) return true
                                                return false
                                            }

                                            override fun onPageStarted(
                                                view: WebView?,
                                                url: String?,
                                                favicon: android.graphics.Bitmap?
                                            ) {
                                                view?.let {
                                                    it.evaluateJavascript(
                                                        DetectorAssetLoader.buildDetectorInjectionScript(it.context, showOverlay = false),
                                                        null
                                                    )
                                                }
                                            }

                                            override fun shouldInterceptRequest(
                                                view: WebView?,
                                                request: WebResourceRequest?
                                            ): WebResourceResponse? {
                                                val reqUrl = request?.url?.toString().orEmpty()
                                                if (SnifferUrlMatcher.shouldIgnoreInterceptedRequest(request?.method, reqUrl)) {
                                                    return null
                                                }
                                                val reqHeaders = request?.requestHeaders.orEmpty()
                                                if (com.example.security.UrlSecurityValidator.isSafeExternalHttpUrlSyntaxOnly(reqUrl) &&
                                                    (SnifferUrlMatcher.isMediaCandidate(reqUrl) ||
                                                        SnifferUrlMatcher.isOpaqueRangeMediaProbeCandidate(reqUrl, reqHeaders))
                                                ) {
                                                    val cleanHeaders = buildMap {
                                                        reqHeaders["User-Agent"]?.takeIf { it.isNotBlank() }?.let { put("User-Agent", it) }
                                                            ?: activeUserAgent.takeIf { it.isNotBlank() }?.let { put("User-Agent", it) }
                                                        reqHeaders["Referer"]?.takeIf { it.isNotBlank() }?.let { put("Referer", it) }
                                                        reqHeaders["Origin"]?.takeIf { it.isNotBlank() }?.let { put("Origin", it) }
                                                        val ck = reqHeaders["Cookie"]?.takeIf { it.isNotBlank() }
                                                            ?: runCatching { CookieManager.getInstance().getCookie(reqUrl) }.getOrNull()
                                                        if (!ck.isNullOrBlank()) put("Cookie", ck)
                                                    }
                                                    val guessedMime = SnifferUrlMatcher.guessMime(reqUrl)
                                                    val detected = DetectedStream(
                                                        mediaUrl = reqUrl,
                                                        pageUrl = watchUrl,
                                                        pageTitle = item.title,
                                                        mimeType = guessedMime,
                                                        qualityLabel = SnifferUrlMatcher.inferQualityLabel(reqUrl, guessedMime),
                                                        requestHeaders = cleanHeaders
                                                    )
                                                    view?.post { recordStream(detected) }
                                                }
                                                return null
                                            }

                                            override fun onPageFinished(view: WebView?, url: String?) {
                                                view?.let {
                                                    it.evaluateJavascript(
                                                        DetectorAssetLoader.buildDetectorInjectionScript(it.context, showOverlay = false),
                                                        null
                                                    )
                                                    it.evaluateJavascript(SnifferUrlMatcher.BACKGROUND_AUTOPLAY_NUDGE_SCRIPT, null)
                                                }
                                            }

                                            override fun onRenderProcessGone(
                                                view: WebView?,
                                                detail: RenderProcessGoneDetail?
                                            ): Boolean {
                                                runCatching {
                                                    (view?.parent as? ViewGroup)?.removeView(view)
                                                    view?.removeJavascriptInterface("GnMediaBridge")
                                                    view?.stopLoading()
                                                    view?.destroy()
                                                }
                                                webViewRef = null
                                                if (webViewGeneration < 1) {
                                                    webViewGeneration += 1
                                                } else {
                                                    embedFailed = true
                                                }
                                                return true
                                            }
                                        }
                                        loadUrl(watchUrl)
                                    }
                                }
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onOpenInBrowser,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("youtube_sheet_open_browser")
                    ) {
                        Icon(Icons.Default.Language, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("IDM Browser", maxLines = 1)
                    }

                    GradientActionButton(
                        onClick = {
                            onFindDownloadable(capturedStreams.toList(), currentSessionHeaders())
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("youtube_sheet_find_mp4")
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (capturedStreams.isNotEmpty()) {
                                "Download (${capturedStreams.size})"
                            } else {
                                "Open MP4/MP3"
                            },
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}
