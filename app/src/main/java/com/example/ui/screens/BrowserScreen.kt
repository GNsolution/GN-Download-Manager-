package com.example.ui.screens

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MovieFilter
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.browser.DetectedStream
import com.example.browser.DetectorAssetLoader
import com.example.browser.GnMediaJsBridge
import com.example.browser.SnifferUrlMatcher
import com.example.data.feed.MediaDownloadOption
import com.example.data.feed.ResolvedPlaybackMedia
import com.example.ui.components.TechnicalSurfaceCard
import com.example.ui.components.UnifiedQualityPickerSheet
import com.example.ui.theme.gnColors
import com.example.ui.viewmodel.BrowserViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val QUICK_BOOKMARKS = listOf(
    "YouTube" to "https://m.youtube.com",
    "Dailymotion" to "https://www.dailymotion.com",
    "TikTok" to "https://www.tiktok.com",
    "Facebook" to "https://m.facebook.com",
    "Archive Movies" to "https://archive.org/details/movies",
    "Archive Audio" to "https://archive.org/details/audio",
    "Wikimedia Video" to "https://commons.wikimedia.org/wiki/Category:Videos",
    "DuckDuckGo" to "https://duckduckgo.com"
)

private fun buildWebStreamHeaders(
    mediaUrl: String,
    pageUrl: String,
    desktopUa: Boolean,
    capturedHeaders: Map<String, String> = emptyMap(),
    webViewUserAgent: String? = null
): Map<String, String> {
    val isSignedCdn = com.example.download.DownloadProber.isSignedCdnUrl(mediaUrl)
    val cookie = if (isSignedCdn) {
        null
    } else {
        runCatching {
            CookieManager.getInstance().getCookie(mediaUrl)
                ?: CookieManager.getInstance().getCookie(pageUrl)
        }.getOrNull()
    }
    return buildMap {
        capturedHeaders.forEach { (k, v) ->
            if (k.isNotBlank() && v.isNotBlank()) put(k, v)
        }
        if (!isSignedCdn && !containsKey("Referer") && (pageUrl.startsWith("http://") || pageUrl.startsWith("https://"))) {
            put("Referer", pageUrl)
        }
        if (!cookie.isNullOrBlank()) {
            put("Cookie", cookie)
        }
        val effectiveUa = when {
            desktopUa -> com.example.download.DownloadProber.CHROME_DESKTOP_UA
            !containsKey("User-Agent") && !webViewUserAgent.isNullOrBlank() -> webViewUserAgent
            else -> null
        }
        if (!effectiveUa.isNullOrBlank()) {
            put("User-Agent", effectiveUa)
        }
    }.let { rawMap ->
        if (isSignedCdn) {
            com.example.download.DownloadProber.sanitizeCdnHeaders(mediaUrl, rawMap, stripCookies = true)
        } else {
            rawMap
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BrowserScreen(
    viewModel: BrowserViewModel,
    onPlayMedia: (ResolvedPlaybackMedia) -> Unit,
    onSearchOpenMedia: (String) -> Unit = {},
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val isResolvingQuality by viewModel.isResolvingQuality.collectAsStateWithLifecycle()
    val resolvedQualityResult by viewModel.resolvedQualityResult.collectAsStateWithLifecycle()
    val navTrigger by viewModel.navigationTrigger.collectAsStateWithLifecycle()
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val context = LocalContext.current
    val defaultMobileUa = remember(context) { WebSettings.getDefaultUserAgent(context) }
    val detectorScript = remember(context) {
        DetectorAssetLoader.buildDetectorInjectionScript(context, showOverlay = true)
    }
    val smartInjectScript = remember(detectorScript) {
        "if (window.__gnSnifferInstalled) { if (window.__gnScanDom) window.__gnScanDom(); } else {\n$detectorScript\n}"
    }

    var urlBarText by rememberSaveable { mutableStateOf(state.currentUrl) }
    var isUrlFocused by remember { mutableStateOf(false) }
    var showMediaSheet by rememberSaveable { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var webViewGeneration by remember { mutableIntStateOf(0) }
    var rendererCrashedCount by remember { mutableIntStateOf(0) }
    var lastInjectedHistoryUrl by remember { mutableStateOf("") }
    var lastConsumedNavId by rememberSaveable { mutableLongStateOf(0L) }
    var pageErrorMessage by remember { mutableStateOf<String?>(null) }
    val coroutineScope = rememberCoroutineScope()

    fun effectiveUserAgent(desktop: Boolean, cleanSafari: Boolean): String = when {
        cleanSafari -> SnifferUrlMatcher.SAFARI_IOS_UA
        desktop -> com.example.download.DownloadProber.CHROME_DESKTOP_UA
        else -> defaultMobileUa
    }

    var lastAutoResolvedStreamCount by remember { mutableIntStateOf(0) }

    fun triggerQualitySheetOpen() {
        lastAutoResolvedStreamCount = state.pageStreams.size
        val wv = webViewRef
        showMediaSheet = true
        if (wv == null) {
            val headers = buildWebStreamHeaders(
                mediaUrl = state.currentUrl,
                pageUrl = state.currentUrl,
                desktopUa = state.desktopUserAgent,
                webViewUserAgent = null
            )
            viewModel.openQualityPickerForPage(headers)
            return
        }
        wv.evaluateJavascript(smartInjectScript, null)
        val probeScript = """
            (function(){
                try {
                    var can = document.querySelector('link[rel="canonical"]');
                    var ogU = document.querySelector('meta[property="og:url"]');
                    var h = document.querySelector('ytm-slim-video-information-renderer h2, ytd-watch-metadata h1 yt-formatted-string, meta[property="og:title"]');
                    var t = h ? (h.content || h.textContent || '') : '';
                    return JSON.stringify({
                        href: window.location.href || '',
                        canonical: (can && can.href) || (ogU && ogU.content) || '',
                        title: t || document.title || ''
                    });
                } catch (e) {
                    return '{}';
                }
            })();
        """.trimIndent()
        wv.evaluateJavascript(probeScript) { rawJson ->
            var liveUrl: String? = wv.url
            var liveTitle: String? = wv.title
            runCatching {
                val unquoted = org.json.JSONObject("{\"v\":$rawJson}").optString("v")
                if (unquoted.startsWith("{")) {
                    val obj = org.json.JSONObject(unquoted)
                    val canonical = obj.optString("canonical").trim()
                    val href = obj.optString("href").trim()
                    val title = obj.optString("title").trim()
                    if (canonical.startsWith("http")) liveUrl = canonical
                    else if (href.startsWith("http")) liveUrl = href
                    if (title.isNotBlank()) liveTitle = title
                }
            }
            val effectivePageUrl = liveUrl?.takeIf { it.startsWith("http") } ?: state.currentUrl
            val headers = buildWebStreamHeaders(
                mediaUrl = effectivePageUrl,
                pageUrl = effectivePageUrl,
                desktopUa = state.desktopUserAgent,
                webViewUserAgent = wv.settings.userAgentString
            )
            viewModel.openQualityPickerForPage(
                baseHeaders = headers,
                urlOverride = effectivePageUrl,
                titleOverride = liveTitle
            )
        }
    }

    LaunchedEffect(showMediaSheet, state.currentUrl) {
        if (!showMediaSheet) {
            lastAutoResolvedStreamCount = 0
        }
    }

    LaunchedEffect(state.pageStreams.size, showMediaSheet, isResolvingQuality) {
        if (showMediaSheet &&
            !isResolvingQuality &&
            state.pageStreams.size > lastAutoResolvedStreamCount &&
            resolvedQualityResult?.variants.isNullOrEmpty()
        ) {
            lastAutoResolvedStreamCount = state.pageStreams.size
            triggerQualitySheetOpen()
        }
    }

    LaunchedEffect(state.currentUrl, isUrlFocused) {
        if (!isUrlFocused) {
            urlBarText = state.currentUrl
        }
        viewModel.chromiumStreamBridge.updateLivePageUrl(state.currentUrl)
    }

    LaunchedEffect(navTrigger, webViewRef) {
        val wv = webViewRef ?: return@LaunchedEffect
        val (navId, targetUrl) = navTrigger ?: return@LaunchedEffect
        if (navId != lastConsumedNavId) {
            lastConsumedNavId = navId
            rendererCrashedCount = 0
            pageErrorMessage = null
            wv.loadUrl(targetUrl)
        }
    }

    LaunchedEffect(state.desktopUserAgent, state.cleanSafariMode) {
        webViewRef?.let { wv ->
            val targetUa = effectiveUserAgent(state.desktopUserAgent, state.cleanSafariMode)
            if (wv.settings.userAgentString != targetUa) {
                wv.settings.userAgentString = targetUa
                pageErrorMessage = null
                wv.reload()
            }
        }
    }

    // Periodic lightweight DOM/resource rescan while browsing dynamic video pages
    LaunchedEffect(state.currentUrl, state.isLoading, webViewGeneration) {
        if (!state.isLoading && rendererCrashedCount <= 2) {
            while (true) {
                delay(4500L)
                webViewRef?.evaluateJavascript(
                    "if (window.__gnScanDom) window.__gnScanDom();",
                    null
                )
            }
        }
    }

    BackHandler(enabled = state.canGoBack) {
        webViewRef?.goBack()
    }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.let { wv ->
                viewModel.chromiumStreamBridge.detachLiveWebView(wv)
                wv.stopLoading()
                wv.destroy()
            }
            webViewRef = null
        }
    }

    val pulseTransition = rememberInfiniteTransition(label = "sniffer_pulse")
    val pulseScale by pulseTransition.animateFloat(
        initialValue = 1f,
        targetValue = if (state.pageStreams.isNotEmpty()) 1.08f else 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(750),
            repeatMode = RepeatMode.Reverse
        ),
        label = "sniffer_scale"
    )
    val gn = MaterialTheme.gnColors

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // Frosted Glass Browser Navigation + IDM Sniffer Toolbar
            Surface(
                color = gn.glassSurface,
                contentColor = MaterialTheme.colorScheme.onSurface,
                border = BorderStroke(
                    1.dp,
                    Brush.horizontalGradient(listOf(gn.glassBorderTop, gn.glassBorderBottom))
                )
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        IconButton(
                            onClick = { webViewRef?.goBack() },
                            enabled = state.canGoBack,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("browser_back_button")
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back",
                                tint = if (state.canGoBack) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                                }
                            )
                        }

                        OutlinedTextField(
                            value = urlBarText,
                            onValueChange = { urlBarText = it },
                            placeholder = {
                                Text(
                                    stringResource(R.string.browser_url_hint),
                                    maxLines = 1,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            },
                            leadingIcon = {
                                val isHttps = state.currentUrl.startsWith("https://", ignoreCase = true)
                                Icon(
                                    imageVector = if (isHttps) Icons.Default.Lock else Icons.Default.Public,
                                    contentDescription = if (isHttps) "HTTPS secure connection" else "Web address",
                                    tint = if (isHttps) gn.success else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            trailingIcon = {
                                if (isUrlFocused && urlBarText.isNotEmpty()) {
                                    IconButton(onClick = { urlBarText = "" }) {
                                        Icon(
                                            Icons.Default.Close,
                                            contentDescription = "Clear URL",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = MaterialTheme.colorScheme.onSurface,
                                unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
                                focusedContainerColor = gn.glassElevated,
                                unfocusedContainerColor = gn.glassElevated.copy(alpha = 0.80f),
                                focusedBorderColor = MaterialTheme.colorScheme.primary,
                                unfocusedBorderColor = gn.borderSubtle
                            ),
                            textStyle = MaterialTheme.typography.bodySmall,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                            keyboardActions = KeyboardActions(
                                onGo = {
                                    keyboard?.hide()
                                    focusManager.clearFocus()
                                    pageErrorMessage = null
                                    viewModel.resolveAndLoad(urlBarText)
                                }
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .onFocusChanged { isUrlFocused = it.isFocused }
                                .testTag("browser_url_input")
                        )

                        IconButton(
                            onClick = {
                                pageErrorMessage = null
                                if (state.isLoading) webViewRef?.stopLoading() else webViewRef?.reload()
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("browser_reload_button")
                        ) {
                            Icon(
                                imageVector = if (state.isLoading) Icons.Default.Close else Icons.Default.Refresh,
                                contentDescription = if (state.isLoading) "Stop loading" else "Reload page",
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                        }

                        IconButton(
                            onClick = { triggerQualitySheetOpen() },
                            modifier = Modifier
                                .size(48.dp)
                                .scale(pulseScale)
                                .testTag("browser_detected_media_button")
                        ) {
                            BadgedBox(
                                badge = {
                                    if (state.pageStreams.isNotEmpty()) {
                                        Badge(containerColor = MaterialTheme.colorScheme.primary) {
                                            Text(
                                                text = state.pageStreams.size.toString(),
                                                color = MaterialTheme.colorScheme.onPrimary
                                            )
                                        }
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Default.MovieFilter,
                                    contentDescription = "View detected video streams",
                                    tint = if (state.pageStreams.isNotEmpty()) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    }
                                )
                            }
                        }
                    }

                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (state.canGoForward) {
                            item {
                                FilterChip(
                                    selected = false,
                                    onClick = { webViewRef?.goForward() },
                                    leadingIcon = {
                                        Icon(
                                            Icons.AutoMirrored.Filled.ArrowForward,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    },
                                    label = { Text("Forward", style = MaterialTheme.typography.labelSmall) },
                                    modifier = Modifier.testTag("browser_forward_button")
                                )
                            }
                        }
                        item {
                            FilterChip(
                                selected = state.desktopUserAgent,
                                onClick = { viewModel.toggleDesktopUserAgent() },
                                leadingIcon = {
                                    Icon(
                                        imageVector = if (state.desktopUserAgent) Icons.Default.DesktopWindows else Icons.Default.Smartphone,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                label = {
                                    Text(
                                        if (state.desktopUserAgent) "Desktop" else "Mobile",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                },
                                modifier = Modifier.testTag("browser_ua_toggle")
                            )
                        }
                        item {
                            FilterChip(
                                selected = state.cleanSafariMode,
                                onClick = { viewModel.toggleCleanSafariMode() },
                                label = {
                                    Text(
                                        "Clean HLS",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                },
                                modifier = Modifier.testTag("browser_clean_hls_toggle")
                            )
                        }
                        if (state.hasBlobPlayerOnPage && state.pageStreams.isEmpty()) {
                            item {
                                FilterChip(
                                    selected = true,
                                    onClick = {
                                        webViewRef?.evaluateJavascript(smartInjectScript, null)
                                        webViewRef?.evaluateJavascript(SnifferUrlMatcher.PLAY_TO_CAPTURE_SCRIPT, null)
                                        onShowMessage("Playing video to capture downloadable streams...")
                                        coroutineScope.launch {
                                            delay(1700L)
                                            webViewRef?.evaluateJavascript("if (window.__gnScanDom) window.__gnScanDom();", null)
                                        }
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.PlayArrow,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    },
                                    label = {
                                        Text(
                                            stringResource(R.string.browser_play_capture),
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                    },
                                    modifier = Modifier.testTag("browser_play_capture_chip")
                                )
                            }
                        }
                        items(QUICK_BOOKMARKS) { (label, url) ->
                            FilterChip(
                                selected = state.currentUrl.startsWith(url),
                                onClick = { viewModel.resolveAndLoad(url) },
                                label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier.testTag("bookmark_${label.lowercase().replace(' ', '_')}")
                            )
                        }
                    }

                    if (state.isLoading) {
                        LinearProgressIndicator(
                            progress = { (state.loadProgress / 100f).coerceIn(0.05f, 1f) },
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = gn.elevatedSurface,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp)
                        )
                    }
                }
            }

            // Embedded WebView with JS Sniffer + Network Interceptor + Renderer Crash Recovery
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (rendererCrashedCount > 2) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = "Browser Renderer Reset",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "The web page used excessive GPU/renderer memory. Reload safely in software mode or switch to another URL.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(14.dp))
                        androidx.compose.material3.Button(
                            onClick = {
                                rendererCrashedCount = 0
                                webViewGeneration += 1
                            }
                        ) {
                            Text("Reload Page")
                        }
                    }
                } else {
                    key(webViewGeneration) {
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { ctx ->
                                val initialSnap = viewModel.uiState.value
                                val startUrl = viewModel.navigationTrigger.value?.also { (id, _) ->
                                    lastConsumedNavId = id
                                }?.second ?: initialSnap.currentUrl
                                WebView(ctx).apply {
                                    webViewRef = this
                                    isFocusable = true
                                    isFocusableInTouchMode = true
                                    runCatching {
                                        setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
                                    }
                                    settings.javaScriptEnabled = true
                                    settings.domStorageEnabled = true
                                    settings.databaseEnabled = true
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
                                    settings.builtInZoomControls = true
                                    settings.displayZoomControls = false
                                    settings.setSupportMultipleWindows(false)
                                    settings.javaScriptCanOpenWindowsAutomatically = false
                                    settings.userAgentString = effectiveUserAgent(
                                        desktop = initialSnap.desktopUserAgent,
                                        cleanSafari = initialSnap.cleanSafariMode
                                    )
                                    runCatching {
                                        CookieManager.getInstance().setAcceptCookie(true)
                                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                                    }

                                    addJavascriptInterface(
                                        GnMediaJsBridge(
                                            currentPageUrlProvider = { viewModel.uiState.value.currentUrl },
                                            currentPageTitleProvider = { viewModel.uiState.value.pageTitle },
                                            onMediaDetected = { stream -> viewModel.onStreamDetected(stream) },
                                            onBlobPlayerDetected = { viewModel.onBlobPlayerDetected() },
                                            onOpenPickerRequested = {
                                                post { triggerQualitySheetOpen() }
                                            },
                                            onPageStateUpdated = { updatedUrl, updatedTitle ->
                                                post { viewModel.onJsPageStateUpdated(updatedUrl, updatedTitle) }
                                            }
                                        ),
                                        "GnMediaBridge"
                                    )
                                    addJavascriptInterface(
                                        viewModel.chromiumStreamBridge.jsInterface,
                                        "GnChunkBridge"
                                    )
                                    viewModel.chromiumStreamBridge.attachLiveWebView(this, startUrl)

                                    setDownloadListener { url, userAgent, _, mimeType, _ ->
                                        if (url.startsWith("http://") || url.startsWith("https://")) {
                                            val dlHeaders = buildWebStreamHeaders(
                                                mediaUrl = url,
                                                pageUrl = viewModel.uiState.value.currentUrl,
                                                desktopUa = viewModel.uiState.value.desktopUserAgent,
                                                webViewUserAgent = userAgent
                                            )
                                            viewModel.enqueueStreamDownload(url, headers = dlHeaders)
                                            onShowMessage("Added download (${mimeType.ifBlank { "file" }}) to queue")
                                        }
                                    }

                                    webChromeClient = object : WebChromeClient() {
                                        override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                            viewModel.updatePageStatus(
                                                url = view?.url,
                                                title = view?.title,
                                                isLoading = newProgress < 100,
                                                progress = newProgress,
                                                canGoBack = view?.canGoBack() == true,
                                                canGoForward = view?.canGoForward() == true
                                            )
                                        }

                                        override fun onReceivedTitle(view: WebView?, title: String?) {
                                            viewModel.updatePageStatus(
                                                url = view?.url,
                                                title = title,
                                                isLoading = view?.progress?.let { it < 100 } ?: false,
                                                progress = view?.progress ?: 100,
                                                canGoBack = view?.canGoBack() == true,
                                                canGoForward = view?.canGoForward() == true
                                            )
                                        }
                                    }

                                    webViewClient = object : WebViewClient() {
                                        override fun shouldOverrideUrlLoading(
                                            view: WebView?,
                                            request: WebResourceRequest?
                                        ): Boolean {
                                            val target = request?.url?.toString().orEmpty()
                                            val lowerTarget = target.lowercase()
                                            if (!com.example.security.UrlSecurityValidator.isSafeExternalHttpUrlSyntaxOnly(target)) {
                                                return true
                                            }
                                            if (lowerTarget.contains("accounts.google.com/servicelogin") ||
                                                lowerTarget.contains("accounts.google.com/v3/signin") ||
                                                lowerTarget.contains("accounts.google.com/interactivelogin")
                                            ) {
                                                onShowMessage("Sign-in prompt bypassed — guest mode active")
                                                return true
                                            }
                                            return false
                                        }

                                        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                            if (!url.isNullOrBlank() && !url.startsWith("chrome-error://")) {
                                                pageErrorMessage = null
                                                viewModel.onNewPageStarted(url)
                                                viewModel.chromiumStreamBridge.updateLivePageUrl(url)
                                            }
                                            view?.evaluateJavascript(smartInjectScript, null)
                                            viewModel.updatePageStatus(
                                                url = url,
                                                title = view?.title,
                                                isLoading = true,
                                                progress = 10,
                                                canGoBack = view?.canGoBack() == true,
                                                canGoForward = view?.canGoForward() == true
                                            )
                                        }

                                        override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                                            super.doUpdateVisitedHistory(view, url, isReload)
                                            val spaChanged = !url.isNullOrBlank() && viewModel.onSpaRouteChanged(url)
                                            if (!url.isNullOrBlank()) {
                                                viewModel.chromiumStreamBridge.updateLivePageUrl(url)
                                            }
                                            viewModel.updatePageStatus(
                                                url = url,
                                                title = view?.title,
                                                isLoading = view?.progress?.let { it < 100 } ?: false,
                                                progress = view?.progress ?: 100,
                                                canGoBack = view?.canGoBack() == true,
                                                canGoForward = view?.canGoForward() == true
                                            )
                                            if (!url.isNullOrBlank() && (spaChanged || url != lastInjectedHistoryUrl)) {
                                                lastInjectedHistoryUrl = url
                                                if (spaChanged) {
                                                    view?.evaluateJavascript(
                                                        "if(window.__gnResetSniffer){window.__gnResetSniffer();}else{window.__gnSeen=Object.create(null);}",
                                                        null
                                                    )
                                                }
                                                view?.evaluateJavascript(smartInjectScript, null)
                                            }
                                        }

                                        override fun onPageFinished(view: WebView?, url: String?) {
                                            view?.evaluateJavascript(smartInjectScript, null)
                                            viewModel.updatePageStatus(
                                                url = url,
                                                title = view?.title,
                                                isLoading = false,
                                                progress = 100,
                                                canGoBack = view?.canGoBack() == true,
                                                canGoForward = view?.canGoForward() == true
                                            )
                                        }

                                        override fun onReceivedError(
                                            view: WebView?,
                                            request: WebResourceRequest?,
                                            error: WebResourceError?
                                        ) {
                                            if (request?.isForMainFrame == true) {
                                                val code = error?.errorCode ?: 0
                                                // Ignore ERR_ABORTED (-1) triggered by user stop or redirect handoff
                                                if (code != ERROR_UNKNOWN && code != -1) {
                                                    val desc = error?.description?.toString().orEmpty()
                                                        .ifBlank { "Network or host connection error" }
                                                    pageErrorMessage = desc
                                                }
                                            }
                                        }

                                        override fun shouldInterceptRequest(
                                            view: WebView?,
                                            request: WebResourceRequest?
                                        ): WebResourceResponse? {
                                            val reqUrl = request?.url?.toString().orEmpty()
                                            if (SnifferUrlMatcher.shouldIgnoreInterceptedRequest(request?.method, reqUrl)) {
                                                return super.shouldInterceptRequest(view, request)
                                            }
                                            val reqHeadersMap = request?.requestHeaders.orEmpty()
                                            val isSignedCdn = com.example.download.DownloadProber.isSignedCdnUrl(reqUrl)
                                            val cookie = if (isSignedCdn) {
                                                null
                                            } else {
                                                runCatching {
                                                    CookieManager.getInstance().getCookie(reqUrl)
                                                        ?: CookieManager.getInstance().getCookie(viewModel.uiState.value.currentUrl)
                                                }.getOrNull()
                                            }
                                            val snap = viewModel.uiState.value
                                            val defaultUa = effectiveUserAgent(snap.desktopUserAgent, snap.cleanSafariMode)
                                            val captured = buildMap {
                                                reqHeadersMap.forEach { (k, v) ->
                                                    val keep = if (isSignedCdn) {
                                                        k.equals("User-Agent", true) || k.equals("Authorization", true)
                                                    } else {
                                                        k.equals("Referer", true) ||
                                                            k.equals("Origin", true) ||
                                                            k.equals("User-Agent", true) ||
                                                            k.equals("Authorization", true)
                                                    }
                                                    if (keep && v.isNotBlank()) put(k, v)
                                                }
                                                if (!containsKey("User-Agent")) {
                                                    put("User-Agent", defaultUa)
                                                }
                                                if (!cookie.isNullOrBlank()) put("Cookie", cookie)
                                            }
                                            if (SnifferUrlMatcher.isMediaCandidate(reqUrl)) {
                                                val mime = SnifferUrlMatcher.guessMime(reqUrl)
                                                viewModel.onStreamDetected(
                                                    DetectedStream(
                                                        mediaUrl = reqUrl,
                                                        pageUrl = viewModel.uiState.value.currentUrl,
                                                        pageTitle = viewModel.uiState.value.pageTitle,
                                                        mimeType = mime,
                                                        qualityLabel = SnifferUrlMatcher.inferQualityLabel(reqUrl, mime),
                                                        requestHeaders = captured
                                                    )
                                                )
                                            } else if (SnifferUrlMatcher.isOpaqueRangeMediaProbeCandidate(reqUrl, reqHeadersMap)) {
                                                viewModel.inspectOpaqueMediaCandidate(
                                                    url = reqUrl,
                                                    pageUrl = viewModel.uiState.value.currentUrl,
                                                    pageTitle = viewModel.uiState.value.pageTitle,
                                                    headers = captured
                                                )
                                            }
                                            return super.shouldInterceptRequest(view, request)
                                        }

                                        override fun onRenderProcessGone(
                                            view: WebView?,
                                            detail: RenderProcessGoneDetail?
                                        ): Boolean {
                                            runCatching {
                                                (view?.parent as? android.view.ViewGroup)?.removeView(view)
                                                view?.stopLoading()
                                                view?.destroy()
                                            }
                                            webViewRef = null
                                            rendererCrashedCount += 1
                                            if (rendererCrashedCount <= 2) {
                                                webViewGeneration += 1
                                                onShowMessage("Recovered browser page")
                                            } else {
                                                onShowMessage("Web renderer reset — tap Reload Page to continue")
                                            }
                                            return true
                                        }
                                    }

                                    loadUrl(startUrl)
                                }
                            }
                        )
                    }
                }

                pageErrorMessage?.let { errDesc ->
                    TechnicalSurfaceCard(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(horizontal = 14.dp, vertical = 12.dp)
                            .testTag("browser_error_banner"),
                        highlighted = true
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Warning,
                                    contentDescription = null,
                                    tint = gn.warning,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(
                                    text = stringResource(R.string.browser_page_error_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Text(
                                text = errDesc,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = {
                                        pageErrorMessage = null
                                        webViewRef?.reload()
                                    },
                                    modifier = Modifier
                                        .height(48.dp)
                                        .testTag("browser_error_retry_button")
                                ) {
                                    Text(stringResource(R.string.browser_retry))
                                }
                                OutlinedButton(
                                    onClick = {
                                        pageErrorMessage = null
                                        val cleanTarget = viewModel.prepareCleanModeReload()
                                        webViewRef?.settings?.userAgentString = SnifferUrlMatcher.SAFARI_IOS_UA
                                        webViewRef?.loadUrl(cleanTarget)
                                    },
                                    modifier = Modifier
                                        .height(48.dp)
                                        .testTag("browser_error_clean_hls_button")
                                ) {
                                    Text(stringResource(R.string.browser_clean_mode))
                                }
                            }
                        }
                    }
                }

                val canOfferFloatingDownload = state.pageStreams.isNotEmpty() ||
                    state.hasBlobPlayerOnPage ||
                    state.currentUrl.contains("archive.org/details/", ignoreCase = true) ||
                    state.currentUrl.contains("dailymotion.com/video/", ignoreCase = true) ||
                    state.currentUrl.startsWith("http")

                androidx.compose.animation.AnimatedVisibility(
                    visible = canOfferFloatingDownload,
                    enter = fadeIn() + scaleIn(),
                    exit = fadeOut() + scaleOut(),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 14.dp, bottom = 22.dp)
                ) {
                    Surface(
                        onClick = { triggerQualitySheetOpen() },
                        shape = CircleShape,
                        color = Color.Transparent,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.35f)),
                        shadowElevation = 8.dp,
                        modifier = Modifier
                            .scale(if (state.pageStreams.isNotEmpty()) pulseScale else 1f)
                            .testTag("browser_floating_sniffer_fab")
                    ) {
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(
                                    Brush.horizontalGradient(
                                        listOf(gn.accentGradientStart, gn.accentGradientEnd)
                                    )
                                )
                                .padding(horizontal = 18.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Download,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = when {
                                    state.pageStreams.isNotEmpty() ->
                                        "IDM Capture (${state.pageStreams.size})"
                                    state.hasBlobPlayerOnPage -> "Stream Info"
                                    else -> "Scan Stream"
                                },
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }
    }

    if (showMediaSheet) {
        val sheetData = resolvedQualityResult
        UnifiedQualityPickerSheet(
            title = sheetData?.title?.ifBlank { state.pageTitle } ?: state.pageTitle,
            sourceDomain = sheetData?.sourceDomain.orEmpty(),
            thumbnailUrl = sheetData?.thumbnailUrl,
            isResolving = isResolvingQuality,
            variants = sheetData?.variants.orEmpty(),
            isProtectedBlobSite = sheetData?.isProtectedBlobSite ?: (state.hasBlobPlayerOnPage && state.pageStreams.isEmpty()),
            noticeMessage = sheetData?.noticeMessage,
            defaultSegments = state.defaultSegments,
            onRescan = {
                webViewRef?.evaluateJavascript(smartInjectScript, null)
                triggerQualitySheetOpen()
                onShowMessage("Rescanned page DOM and manifest streams")
            },
            onPlayToCapture = {
                showMediaSheet = false
                webViewRef?.evaluateJavascript(smartInjectScript, null)
                webViewRef?.evaluateJavascript(SnifferUrlMatcher.PLAY_TO_CAPTURE_SCRIPT, null)
                onShowMessage("Playing video to capture downloadable streams...")
                coroutineScope.launch {
                    delay(1700L)
                    webViewRef?.evaluateJavascript("if (window.__gnScanDom) window.__gnScanDom();", null)
                    delay(450L)
                    if (viewModel.uiState.value.pageStreams.isNotEmpty()) {
                        triggerQualitySheetOpen()
                    }
                }
            },
            onReloadCleanMode = {
                showMediaSheet = false
                val cleanTarget = viewModel.prepareCleanModeReload()
                webViewRef?.settings?.userAgentString = SnifferUrlMatcher.SAFARI_IOS_UA
                webViewRef?.loadUrl(cleanTarget)
                onShowMessage("Reloading in Safari Clean HLS mode...")
            },
            onSearchOpenMedia = { queryTitle ->
                showMediaSheet = false
                val cleanedTitle = queryTitle
                    .replace(" - YouTube", "", ignoreCase = true)
                    .replace("YouTube", "", ignoreCase = true)
                    .trim()
                onSearchOpenMedia(cleanedTitle)
            },
            onPreviewVariant = { variant ->
                showMediaSheet = false
                val allOptions = sheetData?.variants.orEmpty().map { v ->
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
                        sourcePageUrl = v.sourcePageUrl ?: state.currentUrl
                    )
                }
                onPlayMedia(
                    ResolvedPlaybackMedia(
                        title = sheetData?.title?.ifBlank { state.pageTitle } ?: state.pageTitle,
                        subtitle = variant.label,
                        url = variant.videoUrl,
                        mimeType = variant.mimeType,
                        isAudioOnly = variant.isAudioOnly,
                        qualityOptions = allOptions,
                        headers = variant.headers,
                        thumbnailUrl = sheetData?.thumbnailUrl,
                        sourcePageUrl = state.currentUrl
                    )
                )
            },
            onDownloadVariant = { variant, segments, extractAudioAfter ->
                val title = sheetData?.title?.ifBlank { state.pageTitle } ?: state.pageTitle
                viewModel.enqueueResolvedVariant(
                    variant = variant,
                    title = title,
                    segments = segments,
                    extractAudioAfter = extractAudioAfter
                )
                onShowMessage("Queued ${variant.label} for download")
                showMediaSheet = false
            },
            onDismiss = { showMediaSheet = false }
        )
    }
}
