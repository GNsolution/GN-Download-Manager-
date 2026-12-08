package com.example.ui

import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.R
import com.example.data.feed.MediaDownloadOption
import com.example.data.feed.ResolvedPlaybackMedia
import com.example.data.prefs.EnginePreferences
import com.example.ui.components.AmbientGradientBackdrop
import com.example.ui.components.MediaPlayerSheet
import com.example.ui.screens.BrowserScreen
import com.example.ui.screens.DiscoverScreen
import com.example.ui.screens.QueueScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.gnColors
import com.example.ui.viewmodel.BrowserViewModel
import com.example.ui.viewmodel.DiscoverViewModel
import com.example.ui.viewmodel.QueueViewModel
import com.example.ui.viewmodel.SettingsViewModel
import com.example.util.FormatUtils
import com.example.util.ProvideAppLocale
import kotlinx.coroutines.launch

const val ROUTE_DISCOVER = "discover"
const val ROUTE_QUEUE = "queue"
const val ROUTE_BROWSER = "browser"
const val ROUTE_SETTINGS = "settings"

private data class NavDestination(
    val route: String,
    @StringRes val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
)

private val DESTINATIONS = listOf(
    NavDestination(ROUTE_DISCOVER, R.string.nav_discover, Icons.Filled.Explore, Icons.Outlined.Explore),
    NavDestination(ROUTE_QUEUE, R.string.nav_queue, Icons.Filled.Download, Icons.Outlined.Download),
    NavDestination(ROUTE_BROWSER, R.string.nav_browser, Icons.Filled.Language, Icons.Outlined.Language),
    NavDestination(ROUTE_SETTINGS, R.string.nav_settings, Icons.Filled.Settings, Icons.Outlined.Settings)
)

@Composable
fun GnDownloaderRoot(
    sharedUrl: String?,
    preferences: EnginePreferences
) {
    ProvideAppLocale(preferences.appLanguage) {
        val navController = rememberNavController()
        val snackbarHostState = remember { SnackbarHostState() }
        val scope = rememberCoroutineScope()

        val discoverVm: DiscoverViewModel = viewModel()
        val queueVm: QueueViewModel = viewModel()
        val browserVm: BrowserViewModel = viewModel()
        val settingsVm: SettingsViewModel = viewModel()

        var activePlayerMedia by remember { mutableStateOf<ResolvedPlaybackMedia?>(null) }
        var activePlayerPlaylist by remember { mutableStateOf<List<ResolvedPlaybackMedia>>(emptyList()) }
        var activePlayerDownload by remember { mutableStateOf<((MediaDownloadOption?) -> Unit)?>(null) }

        LaunchedEffect(sharedUrl) {
            if (!sharedUrl.isNullOrBlank()) {
                discoverVm.stopInlinePreview()
                queueVm.consumeSharedUrl(sharedUrl)
                navController.navigate(ROUTE_QUEUE) {
                    launchSingleTop = true
                }
            }
        }

        val navBackStackEntry by navController.currentBackStackEntryAsState()
        val currentRoute = navBackStackEntry?.destination?.route ?: ROUTE_DISCOVER

        LaunchedEffect(currentRoute) {
            if (currentRoute != ROUTE_DISCOVER) {
                discoverVm.stopInlinePreview()
            }
        }

        fun navigateTo(route: String) {
            if (route != ROUTE_DISCOVER) {
                discoverVm.stopInlinePreview()
            }
            navController.navigate(route) {
                popUpTo(navController.graph.findStartDestination().id) {
                    saveState = true
                }
                launchSingleTop = true
                restoreState = true
            }
        }

        fun showMessage(msg: String) {
            scope.launch {
                snackbarHostState.showSnackbar(msg)
            }
        }

        fun openInPlayer(
            media: ResolvedPlaybackMedia,
            playlist: List<ResolvedPlaybackMedia> = emptyList(),
            onDownload: ((MediaDownloadOption?) -> Unit)? = null
        ) {
            discoverVm.stopInlinePreview()
            activePlayerMedia = media
            activePlayerPlaylist = playlist
            activePlayerDownload = onDownload
        }

        AmbientGradientBackdrop(modifier = Modifier.fillMaxSize()) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val useRail = maxWidth >= 600.dp
                val gn = MaterialTheme.gnColors

                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    containerColor = Color.Transparent,
                    contentWindowInsets = WindowInsets.safeDrawing,
                    snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
                    bottomBar = {
                        if (!useRail) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(
                                                gn.glassSurface,
                                                gn.glassElevated
                                            )
                                        )
                                    )
                            ) {
                                Column {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(1.dp)
                                            .background(
                                                Brush.horizontalGradient(
                                                    listOf(
                                                        Color.Transparent,
                                                        gn.accentGradientStart.copy(alpha = 0.72f),
                                                        gn.glassBorderTop,
                                                        gn.accentGradientEnd.copy(alpha = 0.65f),
                                                        Color.Transparent
                                                    )
                                                )
                                            )
                                    )
                                    NavigationBar(
                                        containerColor = Color.Transparent,
                                        contentColor = MaterialTheme.colorScheme.onSurface
                                    ) {
                                        DESTINATIONS.forEach { dest ->
                                            val selected = currentRoute == dest.route
                                            val label = stringResource(dest.labelRes)
                                            NavigationBarItem(
                                                selected = selected,
                                                onClick = { navigateTo(dest.route) },
                                                colors = NavigationBarItemDefaults.colors(
                                                    selectedIconColor = MaterialTheme.colorScheme.primary,
                                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                                    indicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.22f),
                                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                                ),
                                                icon = {
                                                    Icon(
                                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                                        contentDescription = label
                                                    )
                                                },
                                                label = {
                                                    Text(
                                                        text = label,
                                                        maxLines = 1,
                                                        softWrap = false
                                                    )
                                                },
                                                modifier = Modifier.testTag("nav_${dest.route}")
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                ) { innerPadding ->
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        if (useRail) {
                            Box(
                                modifier = Modifier.background(
                                    Brush.horizontalGradient(
                                        listOf(gn.glassElevated, gn.glassSurface)
                                    )
                                )
                            ) {
                                NavigationRail(
                                    containerColor = Color.Transparent,
                                    contentColor = MaterialTheme.colorScheme.onSurface
                                ) {
                                    DESTINATIONS.forEach { dest ->
                                        val selected = currentRoute == dest.route
                                        val label = stringResource(dest.labelRes)
                                        NavigationRailItem(
                                            selected = selected,
                                            onClick = { navigateTo(dest.route) },
                                            colors = NavigationRailItemDefaults.colors(
                                                selectedIconColor = MaterialTheme.colorScheme.primary,
                                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                                indicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.22f),
                                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                            ),
                                            icon = {
                                                Icon(
                                                    imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                                    contentDescription = label
                                                )
                                            },
                                            label = {
                                                Text(
                                                    text = label,
                                                    maxLines = 1,
                                                    softWrap = false
                                                )
                                            },
                                            modifier = Modifier.testTag("rail_${dest.route}")
                                        )
                                    }
                                }
                            }
                        }

                    NavHost(
                        navController = navController,
                        startDestination = ROUTE_DISCOVER,
                        modifier = Modifier.weight(1f).fillMaxSize()
                    ) {
                        composable(ROUTE_DISCOVER) {
                            DiscoverScreen(
                                viewModel = discoverVm,
                                onPlayMedia = { resolved ->
                                    openInPlayer(resolved) { selectedOption ->
                                        val targetUrl = selectedOption?.url ?: resolved.url
                                        val mime = selectedOption?.mimeType ?: resolved.mimeType
                                        val effectiveHeaders = selectedOption?.headers?.ifEmpty { resolved.headers }
                                            ?: resolved.headers
                                        val ext = when {
                                            mime.contains("mpeg") -> "mp3"
                                            mime.contains("audio/mp4") -> "m4a"
                                            mime.contains("ogg") -> "ogg"
                                            mime.contains("flac") -> "flac"
                                            mime.contains("webm") -> "webm"
                                            mime.contains("matroska") -> "mkv"
                                            else -> "mp4"
                                        }
                                        val cleanBase = resolved.title.take(44).trim().ifBlank { "media_download" }
                                        val customName = FormatUtils.sanitizeFileName("$cleanBase.$ext")
                                        val qLabel = selectedOption?.label ?: resolved.subtitle
                                        val pageOrigin = selectedOption?.sourcePageUrl ?: resolved.sourcePageUrl
                                        if (selectedOption != null && (selectedOption.audioUrl != null || selectedOption.streamKind != com.example.media.StreamKind.PROGRESSIVE)) {
                                            queueVm.enqueueResolvedVariant(
                                                variant = com.example.media.ResolvedMediaVariant(
                                                    id = selectedOption.id,
                                                    label = selectedOption.label,
                                                    formatTag = selectedOption.formatTag,
                                                    videoUrl = targetUrl,
                                                    audioUrl = selectedOption.audioUrl,
                                                    mimeType = mime,
                                                    streamKind = selectedOption.streamKind,
                                                    height = selectedOption.qualityRank,
                                                    sizeBytes = selectedOption.sizeBytes,
                                                    isAudioOnly = selectedOption.isAudioOnly,
                                                    headers = effectiveHeaders,
                                                    sourcePageUrl = pageOrigin
                                                ),
                                                title = cleanBase,
                                                segmentCount = preferences.defaultSegmentCount,
                                                extractAudioAfter = false
                                            )
                                            showMessage("Queued $cleanBase ($qLabel)")
                                        } else {
                                            queueVm.enqueueDownload(
                                                url = targetUrl,
                                                customFileName = customName,
                                                segmentCount = preferences.defaultSegmentCount,
                                                preProbed = null,
                                                requestHeaders = effectiveHeaders,
                                                sourcePageUrl = pageOrigin
                                            )
                                            showMessage("Queued $customName ($qLabel)")
                                        }
                                    }
                                },
                                onOpenPortalInBrowser = { portalUrl ->
                                    browserVm.resolveAndLoad(portalUrl)
                                    navigateTo(ROUTE_BROWSER)
                                },
                                onOpenQueueTab = { navigateTo(ROUTE_QUEUE) },
                                onShowMessage = ::showMessage
                            )
                        }
                        composable(ROUTE_QUEUE) {
                            QueueScreen(
                                viewModel = queueVm,
                                onPlayMedia = { media, playlist ->
                                    openInPlayer(media, playlist)
                                },
                                onOpenInBrowser = { webUrl ->
                                    browserVm.resolveAndLoad(webUrl)
                                    navigateTo(ROUTE_BROWSER)
                                },
                                onSearchDiscover = { query ->
                                    if (query.isNotBlank()) {
                                        discoverVm.searchByKeyword(query)
                                    }
                                    navigateTo(ROUTE_DISCOVER)
                                },
                                onShowMessage = ::showMessage
                            )
                        }
                        composable(ROUTE_BROWSER) {
                            BrowserScreen(
                                viewModel = browserVm,
                                onPlayMedia = { media ->
                                    openInPlayer(media) { selectedOption ->
                                        val targetUrl = selectedOption?.url ?: media.url
                                        val mime = selectedOption?.mimeType ?: media.mimeType
                                        val effectiveHeaders = selectedOption?.headers?.ifEmpty { media.headers }
                                            ?: media.headers
                                        val cleanBase = media.title.take(44).trim().ifBlank { "browser_media" }
                                        val pageOrigin = selectedOption?.sourcePageUrl ?: media.sourcePageUrl
                                        if (selectedOption != null && (selectedOption.audioUrl != null || selectedOption.streamKind != com.example.media.StreamKind.PROGRESSIVE)) {
                                            browserVm.enqueueResolvedVariant(
                                                variant = com.example.media.ResolvedMediaVariant(
                                                    id = selectedOption.id,
                                                    label = selectedOption.label,
                                                    formatTag = selectedOption.formatTag,
                                                    videoUrl = targetUrl,
                                                    audioUrl = selectedOption.audioUrl,
                                                    mimeType = mime,
                                                    streamKind = selectedOption.streamKind,
                                                    height = selectedOption.qualityRank,
                                                    sizeBytes = selectedOption.sizeBytes,
                                                    isAudioOnly = selectedOption.isAudioOnly,
                                                    headers = effectiveHeaders,
                                                    sourcePageUrl = pageOrigin
                                                ),
                                                title = cleanBase,
                                                segments = preferences.defaultSegmentCount,
                                                extractAudioAfter = false
                                            )
                                        } else {
                                            val ext = when {
                                                mime.contains("mpeg") -> "mp3"
                                                mime.contains("audio/mp4") -> "m4a"
                                                mime.contains("webm") -> "webm"
                                                else -> "mp4"
                                            }
                                            browserVm.enqueueStreamDownload(
                                                url = targetUrl,
                                                suggestedName = FormatUtils.sanitizeFileName("$cleanBase.$ext"),
                                                segments = preferences.defaultSegmentCount,
                                                headers = effectiveHeaders,
                                                sourcePageUrl = pageOrigin
                                            )
                                        }
                                        showMessage("Queued $cleanBase for download")
                                    }
                                },
                                onSearchOpenMedia = { query ->
                                    if (query.isNotBlank()) {
                                        discoverVm.searchByKeyword(query)
                                    }
                                    navigateTo(ROUTE_DISCOVER)
                                },
                                onShowMessage = ::showMessage
                            )
                        }
                        composable(ROUTE_SETTINGS) {
                            SettingsScreen(
                                viewModel = settingsVm,
                                onShowMessage = ::showMessage
                            )
                        }
                    }
                }
            }
        }

        activePlayerMedia?.let { media ->
            MediaPlayerSheet(
                media = media,
                defaultPlaybackSpeed = preferences.defaultPlaybackSpeed,
                playlist = activePlayerPlaylist,
                onSelectPlaylistItem = { nextItem ->
                    activePlayerMedia = nextItem
                },
                onDismiss = {
                    activePlayerMedia = null
                    activePlayerPlaylist = emptyList()
                    activePlayerDownload = null
                },
                onDownloadOption = activePlayerDownload,
                onOpenInBrowser = { webUrl ->
                    activePlayerMedia = null
                    activePlayerPlaylist = emptyList()
                    activePlayerDownload = null
                    browserVm.resolveAndLoad(webUrl)
                    navigateTo(ROUTE_BROWSER)
                }
            )
        }
        }
    }
}
