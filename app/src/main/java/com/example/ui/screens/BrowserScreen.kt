package com.example.ui.screens

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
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
import androidx.compose.material.icons.filled.MovieFilter
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
import com.example.browser.GnMediaJsBridge
import com.example.browser.SnifferUrlMatcher
import com.example.data.feed.MediaDownloadOption
import com.example.data.feed.ResolvedPlaybackMedia
import com.example.ui.components.UnifiedQualityPickerSheet
import com.example.ui.theme.gnColors
import com.example.ui.viewmodel.BrowserViewModel
import kotlinx.coroutines.delay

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
    val cookie = runCatching {
        CookieManager.getInstance().getCookie(mediaUrl)
            ?: CookieManager.getInstance().getCookie(pageUrl)
    }.getOrNull()
    return buildMap {
        capturedHeaders.forEach { (k, v) ->
            if (k.isNotBlank() && v.isNotBlank()) put(k, v)
        }
        if (containsKey("Referer").not() && (pageUrl.startsWith("http://") || pageUrl.startsWith("https://"))) {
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

    var urlBarText by rememberSaveable { mutableStateOf(state.currentUrl) }
    var isUrlFocused by remember { mutableStateOf(false) }
    var showMediaSheet by rememberSaveable { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var webViewGeneration by remember { mutableIntStateOf(0) }
    var rendererCrashedCount by remember { mutableIntStateOf(0) }
    var lastInjectedHistoryUrl by remember { mutableStateOf("") }

    fun triggerQualitySheetOpen() {
        webViewRef?.evaluateJavascript(SnifferUrlMatcher.INJECT_SNIFFER_SCRIPT, null)
        val headers = buildWebStreamHeaders(
            mediaUrl = state.currentUrl,
            pageUrl = state.currentUrl,
            desktopUa = state.desktopUserAgent,
            webViewUserAgent = webViewRef?.settings?.userAgentString
        )
        showMediaSheet = true
        viewModel.openQualityPickerForPage(headers)
    }

    LaunchedEffect(state.currentUrl, isUrlFocused) {
        if (!isUrlFocused) {
            urlBarText = state.currentUrl
        }
    }

    LaunchedEffect(navTrigger) {
        navTrigger?.let { (_, targetUrl) ->
            rendererCrashedCount = 0
            webViewRef?.loadUrl(targetUrl)
        }
    }

    LaunchedEffect(state.desktopUserAgent) {
        webViewRef?.let { wv ->
            val targetUa = if (state.desktopUserAgent) {
                com.example.download.DownloadProber.CHROME_DESKTOP_UA
            } else {
                com.example.download.DownloadProber.DESKTOP_UA
            }
            if (wv.settings.userAgentString != targetUa) {
                wv.settings.userAgentString = targetUa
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
            webViewRef?.stopLoading()
            webViewRef?.destroy()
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
                                .size(40.dp)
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
                                if (state.isLoading) webViewRef?.stopLoading() else webViewRef?.reload()
                            },
                            modifier = Modifier
                                .size(40.dp)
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
                                .size(40.dp)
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
                                    settings.userAgentString = if (state.desktopUserAgent) {
                                        com.example.download.DownloadProber.CHROME_DESKTOP_UA
                                    } else {
                                        com.example.download.DownloadProber.DESKTOP_UA
                                    }
                                    runCatching {
                                        CookieManager.getInstance().setAcceptCookie(true)
                                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                                    }

                                    addJavascriptInterface(
                                        GnMediaJsBridge(
                                            currentPageUrlProvider = { viewModel.uiState.value.currentUrl },
                                            currentPageTitleProvider = { viewModel.uiState.value.pageTitle },
                                            onMediaDetected = { stream -> viewModel.onStreamDetected(stream) },
                                            onBlobPlayerDetected = { viewModel.onBlobPlayerDetected() }
                                        ),
                                        "GnMediaBridge"
                                    )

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
                                        // Block external app intents (vnd.youtube://, intent://, file://, local IPs)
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
                                    if (!url.isNullOrBlank()) {
                                        viewModel.onNewPageStarted(url)
                                    }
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
                                                "if(window.__gnSeen){window.__gnSeen.clear();}delete window.__gnHooked;",
                                                null
                                            )
                                        }
                                        view?.evaluateJavascript(SnifferUrlMatcher.INJECT_SNIFFER_SCRIPT, null)
                                    }
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    view?.evaluateJavascript(SnifferUrlMatcher.INJECT_SNIFFER_SCRIPT, null)
                                    viewModel.updatePageStatus(
                                        url = url,
                                        title = view?.title,
                                        isLoading = false,
                                        progress = 100,
                                        canGoBack = view?.canGoBack() == true,
                                        canGoForward = view?.canGoForward() == true
                                    )
                                }

                                override fun shouldInterceptRequest(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): WebResourceResponse? {
                                    val reqUrl = request?.url?.toString().orEmpty()
                                    val reqHeadersMap = request?.requestHeaders.orEmpty()
                                    val cookie = runCatching {
                                        CookieManager.getInstance().getCookie(reqUrl)
                                            ?: CookieManager.getInstance().getCookie(viewModel.uiState.value.currentUrl)
                                    }.getOrNull()
                                    val captured = buildMap {
                                        reqHeadersMap.forEach { (k, v) ->
                                            if (k.equals("Referer", true) ||
                                                k.equals("Origin", true) ||
                                                k.equals("User-Agent", true) ||
                                                k.equals("Authorization", true)
                                            ) {
                                                if (v.isNotBlank()) put(k, v)
                                            }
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

                            loadUrl(state.currentUrl)
                        }
                    }
                )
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
                webViewRef?.evaluateJavascript(SnifferUrlMatcher.INJECT_SNIFFER_SCRIPT, null)
                triggerQualitySheetOpen()
                onShowMessage("Rescanned page DOM and manifest streams")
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
                        headers = v.headers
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
