package com.example.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.GnDownloaderApp
import com.example.browser.DetectedStream
import com.example.browser.SnifferUrlMatcher
import com.example.data.db.SniffedMediaEntity
import com.example.data.feed.ResolvedLinkResult
import com.example.download.UrlProbeResult
import com.example.media.ResolvedMediaVariant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.net.URLEncoder
import java.util.Collections

data class BrowserUiState(
    val currentUrl: String = "https://archive.org/details/movies",
    val pageTitle: String = "GN Web Sniffer",
    val isLoading: Boolean = false,
    val loadProgress: Int = 0,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val desktopUserAgent: Boolean = false,
    val cleanSafariMode: Boolean = false,
    val hasBlobPlayerOnPage: Boolean = false,
    val defaultSegments: Int = 4,
    val pageStreams: List<DetectedStream> = emptyList(),
    val recentStreams: List<SniffedMediaEntity> = emptyList()
)

class BrowserViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as GnDownloaderApp
    private val repository = app.repository
    private val engine = app.downloadEngine
    private val prefsRepo = app.preferencesRepository
    private val linkResolver = app.mediaLinkResolver
    val chromiumStreamBridge = app.chromiumStreamBridge

    private val _currentUrl = MutableStateFlow("https://archive.org/details/movies")
    private val _pageTitle = MutableStateFlow("Archive Open Movies")
    private val _isLoading = MutableStateFlow(false)
    private val _loadProgress = MutableStateFlow(0)
    private val _canGoBack = MutableStateFlow(false)
    private val _canGoForward = MutableStateFlow(false)
    private val _cleanSafariMode = MutableStateFlow(false)
    private val _hasBlobPlayerOnPage = MutableStateFlow(false)
    private val _pageStreams = MutableStateFlow<List<DetectedStream>>(emptyList())
    private val _probedSizes = MutableStateFlow<Map<String, UrlProbeResult>>(emptyMap())
    val probedSizes: StateFlow<Map<String, UrlProbeResult>> = _probedSizes.asStateFlow()

    private val _isResolvingQuality = MutableStateFlow(false)
    val isResolvingQuality: StateFlow<Boolean> = _isResolvingQuality.asStateFlow()

    private val _resolvedQualityResult = MutableStateFlow<ResolvedLinkResult?>(null)
    val resolvedQualityResult: StateFlow<ResolvedLinkResult?> = _resolvedQualityResult.asStateFlow()

    private val _navigationTrigger = MutableStateFlow<Pair<Long, String>?>(null)
    val navigationTrigger: StateFlow<Pair<Long, String>?> = _navigationTrigger.asStateFlow()

    private val checkedCandidateUrls = Collections.synchronizedSet(HashSet<String>())

    val uiState: StateFlow<BrowserUiState> = combine(
        _currentUrl,
        _pageTitle,
        _isLoading,
        _loadProgress,
        _canGoBack,
        _canGoForward,
        prefsRepo.preferences,
        _cleanSafariMode,
        _hasBlobPlayerOnPage,
        _pageStreams,
        repository.recentSniffedMedia
    ) { values ->
        val prefs = values[6] as com.example.data.prefs.EnginePreferences
        @Suppress("UNCHECKED_CAST")
        BrowserUiState(
            currentUrl = values[0] as String,
            pageTitle = values[1] as String,
            isLoading = values[2] as Boolean,
            loadProgress = values[3] as Int,
            canGoBack = values[4] as Boolean,
            canGoForward = values[5] as Boolean,
            desktopUserAgent = prefs.desktopUserAgent,
            cleanSafariMode = values[7] as Boolean,
            hasBlobPlayerOnPage = values[8] as Boolean,
            defaultSegments = prefs.defaultSegmentCount,
            pageStreams = values[9] as List<DetectedStream>,
            recentStreams = values[10] as List<SniffedMediaEntity>
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = BrowserUiState()
    )

    fun resolveAndLoad(rawInput: String) {
        val trimmed = rawInput.trim()
        if (trimmed.isBlank()) return
        val resolved = when {
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
            trimmed.contains('.') && !trimmed.contains(' ') -> "https://$trimmed"
            else -> "https://duckduckgo.com/?q=${URLEncoder.encode(trimmed, "UTF-8")}"
        }
        val sameVideo = isSameMediaRoute(_currentUrl.value, resolved)
        _currentUrl.value = resolved
        if (!sameVideo) {
            _pageStreams.value = emptyList()
            _hasBlobPlayerOnPage.value = false
            _resolvedQualityResult.value = null
            checkedCandidateUrls.clear()
        }
        _navigationTrigger.value = System.currentTimeMillis() to resolved
    }

    fun updatePageStatus(
        url: String?,
        title: String?,
        isLoading: Boolean,
        progress: Int,
        canGoBack: Boolean,
        canGoForward: Boolean
    ) {
        if (!url.isNullOrBlank()) _currentUrl.value = url
        if (!title.isNullOrBlank()) _pageTitle.value = title
        _isLoading.value = isLoading
        _loadProgress.value = progress
        _canGoBack.value = canGoBack
        _canGoForward.value = canGoForward
    }

    private var lastNormalizedRoute: String = "https://archive.org/details/movies"

    fun onNewPageStarted(url: String) {
        val sameMedia = isSameMediaRoute(lastNormalizedRoute, url)
        lastNormalizedRoute = url.substringBefore('#')
        _currentUrl.value = url
        if (!sameMedia) {
            _pageStreams.value = emptyList()
            _hasBlobPlayerOnPage.value = false
            _resolvedQualityResult.value = null
            checkedCandidateUrls.clear()
        }
    }

    fun onSpaRouteChanged(url: String): Boolean {
        val normalized = url.substringBefore('#')
        if (normalized.isBlank() || normalized == lastNormalizedRoute) return false
        val sameMedia = isSameMediaRoute(lastNormalizedRoute, url)
        val wasBareRootToWatch = isRootLandingToWatchTransition(lastNormalizedRoute, normalized)
        lastNormalizedRoute = normalized
        _currentUrl.value = url
        if (sameMedia || wasBareRootToWatch) {
            return false
        }
        _pageStreams.value = emptyList()
        _hasBlobPlayerOnPage.value = false
        _resolvedQualityResult.value = null
        checkedCandidateUrls.clear()
        return true
    }

    fun onJsPageStateUpdated(pageUrl: String, pageTitle: String) {
        val cleanUrl = pageUrl.trim()
        if (cleanUrl.isNotBlank() && cleanUrl != _currentUrl.value) {
            onSpaRouteChanged(cleanUrl)
            chromiumStreamBridge.updateLivePageUrl(cleanUrl)
        }
        val cleanTitle = pageTitle.trim()
        if (cleanTitle.isNotBlank() &&
            !cleanTitle.equals("YouTube", ignoreCase = true) &&
            !cleanTitle.equals("about:blank", ignoreCase = true)
        ) {
            _pageTitle.value = cleanTitle
        }
    }

    fun onBlobPlayerDetected() {
        _hasBlobPlayerOnPage.value = true
    }

    fun prepareCleanModeReload(): String {
        val current = _currentUrl.value
        val ytId = com.example.data.feed.YouTubePublicStreamExtractor.extractYouTubeVideoId(current)
        val cleanTarget = if (!ytId.isNullOrBlank()) {
            "https://m.youtube.com/watch?v=$ytId&app=m&has_verified=1"
        } else {
            current
        }
        _cleanSafariMode.value = true
        _pageStreams.value = emptyList()
        _hasBlobPlayerOnPage.value = false
        _resolvedQualityResult.value = null
        checkedCandidateUrls.clear()
        _currentUrl.value = cleanTarget
        lastNormalizedRoute = cleanTarget
        return cleanTarget
    }

    fun openQualityPickerForPage(
        baseHeaders: Map<String, String>,
        urlOverride: String? = null,
        titleOverride: String? = null
    ) {
        val snapshot = uiState.value
        val effectiveUrl = urlOverride?.trim()?.takeIf {
            com.example.security.UrlSecurityValidator.isSafeExternalHttpUrlSyntaxOnly(it)
        } ?: snapshot.currentUrl
        val effectiveTitle = titleOverride?.trim()?.takeIf {
            it.isNotBlank() && !it.equals("YouTube", ignoreCase = true)
        } ?: snapshot.pageTitle
        if (effectiveUrl != snapshot.currentUrl || effectiveTitle != snapshot.pageTitle) {
            onJsPageStateUpdated(effectiveUrl, effectiveTitle)
        }
        _isResolvingQuality.value = true
        viewModelScope.launch {
            val result = runCatching {
                linkResolver.expandSniffedStreams(
                    pageTitle = effectiveTitle,
                    pageUrl = effectiveUrl,
                    streams = snapshot.pageStreams,
                    hasBlobPlayerOnPage = snapshot.hasBlobPlayerOnPage,
                    baseHeaders = baseHeaders,
                    isBrowserContext = true
                )
            }.getOrElse { err ->
                ResolvedLinkResult(
                    title = effectiveTitle,
                    sourceDomain = "",
                    pageUrl = effectiveUrl,
                    noticeMessage = err.message ?: "Unable to resolve stream qualities."
                )
            }
            _resolvedQualityResult.value = result
            _isResolvingQuality.value = false
        }
    }

    fun inspectOpaqueMediaCandidate(
        url: String,
        pageUrl: String,
        pageTitle: String,
        headers: Map<String, String>
    ) {
        val canonical = SnifferUrlMatcher.canonicalMediaKey(url)
        if (!checkedCandidateUrls.add(canonical)) return
        viewModelScope.launch {
            val res = engine.probeUrl(url, headers)
            val mime = res.mimeType.lowercase()
            val isMediaMime = mime.startsWith("video/") ||
                mime.startsWith("audio/") ||
                mime.contains("mpegurl") ||
                mime.contains("dash+xml")
            if (res.error == null && isMediaMime) {
                _probedSizes.value = _probedSizes.value + (url to res)
                onStreamDetected(
                    DetectedStream(
                        mediaUrl = res.finalUrl.ifBlank { url },
                        pageUrl = pageUrl,
                        pageTitle = pageTitle,
                        mimeType = res.mimeType,
                        qualityLabel = SnifferUrlMatcher.inferQualityLabel(res.finalUrl, res.mimeType),
                        requestHeaders = headers
                    )
                )
            }
        }
    }

    fun onStreamDetected(stream: DetectedStream) {
        if (SnifferUrlMatcher.isSabrOrUmpEnvelopeUrl(stream.mediaUrl) ||
            SnifferUrlMatcher.isSabrOrUmpMime(stream.mimeType)
        ) {
            return
        }
        val existing = _pageStreams.value
        val newKey = SnifferUrlMatcher.canonicalMediaKey(stream.mediaUrl)
        if (existing.any { SnifferUrlMatcher.canonicalMediaKey(it.mediaUrl) == newKey }) return
        _pageStreams.value = listOf(stream) + existing
        viewModelScope.launch {
            repository.addSniffedMedia(
                SniffedMediaEntity(
                    pageUrl = stream.pageUrl,
                    pageTitle = stream.pageTitle,
                    mediaUrl = stream.mediaUrl,
                    mimeType = stream.mimeType,
                    qualityLabel = stream.qualityLabel,
                    estimatedBytes = -1L,
                    detectedAt = stream.detectedAt
                )
            )
        }
    }

    fun probeStream(stream: DetectedStream, headers: Map<String, String> = emptyMap()) {
        if (_probedSizes.value.containsKey(stream.mediaUrl)) return
        viewModelScope.launch {
            val res = engine.probeUrl(stream.mediaUrl, headers)
            _probedSizes.value = _probedSizes.value + (stream.mediaUrl to res)
        }
    }

    fun enqueueStreamDownload(
        url: String,
        suggestedName: String? = null,
        segments: Int? = null,
        headers: Map<String, String> = emptyMap(),
        sourcePageUrl: String? = null
    ) {
        viewModelScope.launch {
            val preProbe = _probedSizes.value[url]
            engine.enqueueDownload(
                url = url,
                customFileName = suggestedName,
                requestedSegments = segments,
                preProbed = preProbe,
                requestHeaders = headers,
                sourcePageUrl = sourcePageUrl ?: _currentUrl.value
            )
        }
    }

    fun enqueueResolvedVariant(
        variant: ResolvedMediaVariant,
        title: String,
        segments: Int,
        extractAudioAfter: Boolean
    ) {
        viewModelScope.launch {
            runCatching {
                val safeVariant = if (variant.sourcePageUrl.isNullOrBlank()) {
                    variant.copy(sourcePageUrl = _currentUrl.value)
                } else variant
                engine.enqueueResolvedVariant(
                    variant = safeVariant,
                    title = title,
                    requestedSegments = segments,
                    extractAudioAfterDownload = extractAudioAfter
                )
            }.onFailure { err ->
                com.example.util.AppErrorHandler.record("Browser Enqueue", err)
            }
        }
    }

    fun toggleDesktopUserAgent() {
        _cleanSafariMode.value = false
        viewModelScope.launch {
            prefsRepo.setDesktopUserAgent(!uiState.value.desktopUserAgent)
        }
    }

    fun toggleCleanSafariMode() {
        _cleanSafariMode.value = !_cleanSafariMode.value
    }

    fun clearPageStreams() {
        _pageStreams.value = emptyList()
    }

    companion object {
        fun isSameMediaRoute(oldUrl: String, newUrl: String): Boolean {
            val a = oldUrl.substringBefore('#').trim()
            val b = newUrl.substringBefore('#').trim()
            if (a.isBlank() || b.isBlank()) return false
            if (a == b) return true
            val ytA = com.example.data.feed.YouTubePublicStreamExtractor.extractYouTubeVideoId(a)
            val ytB = com.example.data.feed.YouTubePublicStreamExtractor.extractYouTubeVideoId(b)
            return ytA != null && ytA == ytB
        }

        private fun isRootLandingToWatchTransition(oldUrl: String, newUrl: String): Boolean {
            return runCatching {
                val oldUri = java.net.URI(oldUrl)
                val newUri = java.net.URI(newUrl)
                val sameHost = oldUri.host.equals(newUri.host, ignoreCase = true)
                val oldIsRoot = oldUri.path.isNullOrBlank() || oldUri.path == "/"
                val newYtId = com.example.data.feed.YouTubePublicStreamExtractor.extractYouTubeVideoId(newUrl)
                sameHost && oldIsRoot && !newYtId.isNullOrBlank()
            }.getOrDefault(false)
        }
    }
}
