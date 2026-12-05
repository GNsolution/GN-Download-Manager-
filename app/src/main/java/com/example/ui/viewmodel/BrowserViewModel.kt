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

    private val _currentUrl = MutableStateFlow("https://archive.org/details/movies")
    private val _pageTitle = MutableStateFlow("Archive Open Movies")
    private val _isLoading = MutableStateFlow(false)
    private val _loadProgress = MutableStateFlow(0)
    private val _canGoBack = MutableStateFlow(false)
    private val _canGoForward = MutableStateFlow(false)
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
            hasBlobPlayerOnPage = values[7] as Boolean,
            defaultSegments = prefs.defaultSegmentCount,
            pageStreams = values[8] as List<DetectedStream>,
            recentStreams = values[9] as List<SniffedMediaEntity>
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
        _currentUrl.value = resolved
        _pageStreams.value = emptyList()
        _hasBlobPlayerOnPage.value = false
        _resolvedQualityResult.value = null
        checkedCandidateUrls.clear()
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
        lastNormalizedRoute = url.substringBefore('#')
        _currentUrl.value = url
        _pageStreams.value = emptyList()
        _hasBlobPlayerOnPage.value = false
        _resolvedQualityResult.value = null
        checkedCandidateUrls.clear()
    }

    fun onSpaRouteChanged(url: String): Boolean {
        val normalized = url.substringBefore('#')
        if (normalized.isBlank() || normalized == lastNormalizedRoute) return false
        lastNormalizedRoute = normalized
        _currentUrl.value = url
        _pageStreams.value = emptyList()
        _hasBlobPlayerOnPage.value = false
        _resolvedQualityResult.value = null
        checkedCandidateUrls.clear()
        return true
    }

    fun onBlobPlayerDetected() {
        _hasBlobPlayerOnPage.value = true
    }

    fun openQualityPickerForPage(baseHeaders: Map<String, String>) {
        val snapshot = uiState.value
        _isResolvingQuality.value = true
        viewModelScope.launch {
            val result = runCatching {
                linkResolver.expandSniffedStreams(
                    pageTitle = snapshot.pageTitle,
                    pageUrl = snapshot.currentUrl,
                    streams = snapshot.pageStreams,
                    hasBlobPlayerOnPage = snapshot.hasBlobPlayerOnPage,
                    baseHeaders = baseHeaders
                )
            }.getOrElse { err ->
                ResolvedLinkResult(
                    title = snapshot.pageTitle,
                    sourceDomain = "",
                    pageUrl = snapshot.currentUrl,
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
        headers: Map<String, String> = emptyMap()
    ) {
        viewModelScope.launch {
            val preProbe = _probedSizes.value[url]
            engine.enqueueDownload(
                url = url,
                customFileName = suggestedName,
                requestedSegments = segments,
                preProbed = preProbe,
                requestHeaders = headers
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
            engine.enqueueResolvedVariant(
                variant = variant,
                title = title,
                requestedSegments = segments,
                extractAudioAfterDownload = extractAudioAfter
            )
        }
    }

    fun toggleDesktopUserAgent() {
        viewModelScope.launch {
            prefsRepo.setDesktopUserAgent(!uiState.value.desktopUserAgent)
        }
    }

    fun clearPageStreams() {
        _pageStreams.value = emptyList()
    }
}
