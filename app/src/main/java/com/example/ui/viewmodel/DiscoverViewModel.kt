package com.example.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.GnDownloaderApp
import com.example.browser.DetectedStream
import com.example.data.db.DownloadTaskEntity
import com.example.data.feed.DiscoverCategory
import com.example.data.feed.DiscoverMediaItem
import com.example.data.feed.InterestProfile
import com.example.data.feed.InterestProfileEngine
import com.example.data.feed.MediaDownloadOption
import com.example.data.feed.ResolvedLinkResult
import com.example.data.feed.ResolvedPlaybackMedia
import com.example.media.ResolvedMediaVariant
import com.example.util.FormatUtils
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed class QualityPickerState {
    data object Hidden : QualityPickerState()
    data class Loading(
        val item: DiscoverMediaItem,
        val stageText: String = "Capturing live stream & available qualities..."
    ) : QualityPickerState()
    data class Ready(
        val item: DiscoverMediaItem,
        val resolved: ResolvedLinkResult,
        val defaultSegments: Int
    ) : QualityPickerState()
    data class Error(val item: DiscoverMediaItem, val message: String) : QualityPickerState()
}

data class DiscoverUiState(
    val selectedCategory: DiscoverCategory = DiscoverCategory.FOR_YOU,
    val searchQuery: String = "",
    val items: List<DiscoverMediaItem> = emptyList(),
    val recentDownloads: List<DownloadTaskEntity> = emptyList(),
    val interestProfile: InterestProfile = InterestProfile(),
    val isLoading: Boolean = true,
    val isLoadingMore: Boolean = false,
    val resolvingPlayId: String? = null,
    val resolvingPreviewId: String? = null,
    val inlinePreviewEnabled: Boolean = true,
    val activeInlinePreview: Pair<String, ResolvedPlaybackMedia>? = null,
    val youtubeRecommendations: List<DiscoverMediaItem> = emptyList(),
    val activeQueueCount: Int = 0,
    val errorMessage: String? = null
)

class DiscoverViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as GnDownloaderApp
    private val repository = app.repository
    private val feedRepository = app.openMediaFeedRepository
    private val linkResolver = app.mediaLinkResolver
    private val downloadEngine = app.downloadEngine
    private val prefsRepo = app.preferencesRepository

    private val _selectedCategory = MutableStateFlow(DiscoverCategory.FOR_YOU)
    private val _searchQuery = MutableStateFlow("")
    private val initialFeedSnapshot = feedRepository.curatedSnapshot(DiscoverCategory.FOR_YOU, "", InterestProfile())
    private val initialYoutubeSnapshot = feedRepository.youtubeRecommendationsSnapshot(DiscoverCategory.FOR_YOU, "", InterestProfile(), limit = 10)
    private val _items = MutableStateFlow(initialFeedSnapshot)
    private val _isLoading = MutableStateFlow(initialFeedSnapshot.isEmpty())
    private val _isLoadingMore = MutableStateFlow(false)
    private val _resolvingPlayId = MutableStateFlow<String?>(null)
    private val _resolvingPreviewId = MutableStateFlow<String?>(null)
    private val _activeInlinePreview = MutableStateFlow<Pair<String, ResolvedPlaybackMedia>?>(null)
    private val _youtubeRecommendations = MutableStateFlow(initialYoutubeSnapshot)
    private val _errorMessage = MutableStateFlow<String?>(null)
    private val _qualityPickerState = MutableStateFlow<QualityPickerState>(QualityPickerState.Hidden)
    val qualityPickerState: StateFlow<QualityPickerState> = _qualityPickerState.asStateFlow()

    private var currentPage = 1
    private var fetchJob: Job? = null
    private var defaultSegmentsCached = 4
    private var lastLoadedCategory: DiscoverCategory? = DiscoverCategory.FOR_YOU
    private var lastAppOpenRefreshAtMs: Long = 0L
    private var initialLaunchFetchDone = false

    private val interestFlow = combine(
        repository.allTasks,
        repository.recentSniffedMedia
    ) { tasks, sniffed ->
        InterestProfileEngine.extractProfile(tasks, sniffed)
    }.distinctUntilChanged()

    val uiState: StateFlow<DiscoverUiState> = combine(
        _selectedCategory,
        _searchQuery,
        _items,
        repository.allTasks.map { list -> list.map { it.task }.take(8) },
        interestFlow,
        _isLoading,
        _isLoadingMore,
        _resolvingPlayId,
        _resolvingPreviewId,
        _activeInlinePreview,
        _youtubeRecommendations,
        prefsRepo.preferences.map { it.inlineLivePreview }.distinctUntilChanged(),
        downloadEngine.summary,
        _errorMessage
    ) { arr ->
        @Suppress("UNCHECKED_CAST")
        DiscoverUiState(
            selectedCategory = arr[0] as DiscoverCategory,
            searchQuery = arr[1] as String,
            items = arr[2] as List<DiscoverMediaItem>,
            recentDownloads = arr[3] as List<DownloadTaskEntity>,
            interestProfile = arr[4] as InterestProfile,
            isLoading = arr[5] as Boolean,
            isLoadingMore = arr[6] as Boolean,
            resolvingPlayId = arr[7] as String?,
            resolvingPreviewId = arr[8] as String?,
            activeInlinePreview = arr[9] as Pair<String, ResolvedPlaybackMedia>?,
            youtubeRecommendations = arr[10] as List<DiscoverMediaItem>,
            inlinePreviewEnabled = arr[11] as Boolean,
            activeQueueCount = (arr[12] as com.example.download.ActiveTransferSummary).activeCount,
            errorMessage = arr[13] as String?
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = DiscoverUiState(
            items = initialFeedSnapshot,
            youtubeRecommendations = initialYoutubeSnapshot,
            isLoading = initialFeedSnapshot.isEmpty()
        )
    )

    init {
        viewModelScope.launch {
            prefsRepo.preferences.collect { prefs ->
                defaultSegmentsCached = prefs.defaultSegmentCount
                if (!prefs.inlineLivePreview && _activeInlinePreview.value != null) {
                    _activeInlinePreview.value = null
                }
            }
        }

        // Automatically update Discover FOR_YOU feed on launch (fresh live load) and whenever interests change
        viewModelScope.launch {
            interestFlow.collect { profile ->
                val isFirstLaunch = !initialLaunchFetchDone
                initialLaunchFetchDone = true
                if (isFirstLaunch) {
                    lastAppOpenRefreshAtMs = System.currentTimeMillis()
                }
                if (_selectedCategory.value == DiscoverCategory.FOR_YOU && _searchQuery.value.isBlank()) {
                    loadFeedPage(
                        page = 1,
                        profileOverride = profile,
                        forceRefresh = isFirstLaunch
                    )
                }
            }
        }
    }

    fun selectCategory(category: DiscoverCategory) {
        if (_selectedCategory.value == category) return
        _selectedCategory.value = category
        refreshFeed(forceRefresh = false)
    }

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun searchByKeyword(keyword: String) {
        _searchQuery.value = keyword
        refreshFeed(forceRefresh = true)
    }

    fun submitSearch() {
        refreshFeed(forceRefresh = true)
    }

    fun refreshFeed(forceRefresh: Boolean = true) {
        lastAppOpenRefreshAtMs = System.currentTimeMillis()
        if (forceRefresh) {
            feedRepository.clearTransientCaches()
        }
        loadFeedPage(
            page = 1,
            profileOverride = uiState.value.interestProfile,
            forceRefresh = forceRefresh
        )
    }

    fun refreshOnAppOpen() {
        val now = System.currentTimeMillis()
        if (now - lastAppOpenRefreshAtMs < 6_000L) return
        if (_isLoading.value || _isLoadingMore.value) return
        refreshFeed(forceRefresh = true)
    }

    fun loadMore() {
        if (_isLoading.value || _isLoadingMore.value) return
        val nextPage = currentPage + 1
        viewModelScope.launch {
            _isLoadingMore.value = true
            runCatching {
                feedRepository.fetchFeed(
                    category = _selectedCategory.value,
                    searchQuery = _searchQuery.value,
                    interestProfile = uiState.value.interestProfile,
                    page = nextPage
                )
            }.onSuccess { more ->
                if (more.isNotEmpty()) {
                    currentPage = nextPage
                    _items.value = (_items.value + more).distinctBy { it.id }
                }
            }
            _isLoadingMore.value = false
        }
    }

    private fun loadFeedPage(
        page: Int,
        profileOverride: InterestProfile,
        forceRefresh: Boolean = false
    ) {
        fetchJob?.cancel()
        val targetCategory = _selectedCategory.value
        val targetQuery = _searchQuery.value
        val categoryChanged = lastLoadedCategory != targetCategory
        lastLoadedCategory = targetCategory
        val keepExistingWhileRefreshing = forceRefresh && page == 1 && !categoryChanged &&
            targetQuery.isBlank() && _items.value.isNotEmpty()

        val instantItems = if (page == 1) {
            feedRepository.curatedSnapshot(targetCategory, targetQuery, profileOverride)
        } else {
            emptyList()
        }
        if (page == 1) {
            if (!keepExistingWhileRefreshing) {
                if (instantItems.isNotEmpty()) {
                    _items.value = instantItems
                    _isLoading.value = false
                } else {
                    _isLoading.value = true
                }
            } else {
                _isLoading.value = false
            }
            if (_youtubeRecommendations.value.isEmpty()) {
                _youtubeRecommendations.value = feedRepository.youtubeRecommendationsSnapshot(
                    category = targetCategory,
                    searchQuery = targetQuery,
                    interestProfile = profileOverride,
                    limit = 10
                )
            }
        } else {
            _isLoading.value = true
        }
        _errorMessage.value = null

        val launchedJob = viewModelScope.launch {
            currentPage = page
            if (page == 1) {
                launch {
                    runCatching {
                        feedRepository.fetchYouTubeRecommendations(
                            category = targetCategory,
                            searchQuery = targetQuery,
                            interestProfile = profileOverride,
                            limit = 10,
                            forceRefresh = forceRefresh
                        )
                    }.onSuccess { ytItems ->
                        if (ytItems.isNotEmpty()) {
                            _youtubeRecommendations.value = ytItems
                        }
                    }
                }
            }
            try {
                runCatching {
                    feedRepository.fetchFeed(
                        category = targetCategory,
                        searchQuery = targetQuery,
                        interestProfile = profileOverride,
                        page = page,
                        forceRefresh = forceRefresh
                    )
                }.onSuccess { list ->
                    if (list.isNotEmpty() || (!keepExistingWhileRefreshing && instantItems.isEmpty())) {
                        _items.value = list
                    }
                }.onFailure { err ->
                    val classified = com.example.util.AppErrorHandler.record("Discover Feed", err)
                    if (!keepExistingWhileRefreshing && instantItems.isEmpty()) {
                        _errorMessage.value = classified.toCompactMessage()
                    }
                }
            } finally {
                if (fetchJob === coroutineContext[Job]) {
                    _isLoading.value = false
                }
            }
        }
        fetchJob = launchedJob
    }

    fun toggleInlinePreview(
        item: DiscoverMediaItem,
        onError: (String) -> Unit
    ) {
        if (_activeInlinePreview.value?.first == item.id) {
            _activeInlinePreview.value = null
            return
        }
        if (_resolvingPreviewId.value != null) return
        viewModelScope.launch {
            _resolvingPreviewId.value = item.id
            runCatching {
                feedRepository.resolveBestPlaybackMedia(item)
            }.onSuccess { resolved ->
                _activeInlinePreview.value = item.id to resolved
            }.onFailure { err ->
                val classified = com.example.util.AppErrorHandler.record("Discover Preview", err)
                onError(classified.toCompactMessage())
            }
            _resolvingPreviewId.value = null
        }
    }

    fun stopInlinePreview() {
        _activeInlinePreview.value = null
    }

    fun resolveAndPlay(
        item: DiscoverMediaItem,
        onReadyToPlay: (ResolvedPlaybackMedia) -> Unit,
        onError: (String) -> Unit
    ) {
        _activeInlinePreview.value = null
        if (_resolvingPlayId.value != null) return
        viewModelScope.launch {
            _resolvingPlayId.value = item.id
            runCatching {
                feedRepository.resolveBestPlaybackMedia(item)
            }.onSuccess { resolved ->
                onReadyToPlay(resolved)
            }.onFailure { err ->
                val classified = com.example.util.AppErrorHandler.record("Discover Play", err)
                onError(classified.toCompactMessage())
            }
            _resolvingPlayId.value = null
        }
    }

    fun openQualityPicker(item: DiscoverMediaItem, forceRefresh: Boolean = false) {
        if (forceRefresh) {
            feedRepository.clearItemCache(item.id)
        }
        val stage = if (item.youtubeVideoId != null) {
            "Capturing public & live guest streams..."
        } else {
            "Checking available resolutions & audio formats..."
        }
        _qualityPickerState.value = QualityPickerState.Loading(item, stage)
        viewModelScope.launch {
            if (item.youtubeVideoId != null) {
                val ytWatchUrl = item.sourcePageUrl ?: "https://m.youtube.com/watch?v=${item.youtubeVideoId}"
                runCatching {
                    linkResolver.resolveUrl(ytWatchUrl, allowBackgroundCapture = true)
                }.onSuccess { resolved ->
                    val enriched = resolved.copy(
                        title = resolved.title.takeIf { it.isNotBlank() && it != "YouTube Video" } ?: item.title,
                        thumbnailUrl = resolved.thumbnailUrl ?: item.thumbnailUrl
                    )
                    _qualityPickerState.value = QualityPickerState.Ready(
                        item = item,
                        resolved = enriched,
                        defaultSegments = defaultSegmentsCached
                    )
                }.onFailure { err ->
                    _qualityPickerState.value = QualityPickerState.Error(
                        item = item,
                        message = err.message ?: "Could not load downloadable formats."
                    )
                }
                return@launch
            }

            runCatching {
                feedRepository.resolveDownloadOptions(item)
            }.onSuccess { options ->
                val variants = options.map { opt ->
                    ResolvedMediaVariant(
                        id = opt.id,
                        label = opt.label,
                        formatTag = opt.formatTag,
                        videoUrl = opt.url,
                        audioUrl = opt.audioUrl,
                        mimeType = opt.mimeType,
                        streamKind = opt.streamKind,
                        height = if (opt.isAudioOnly) 0 else opt.qualityRank,
                        sizeBytes = opt.sizeBytes,
                        isAudioOnly = opt.isAudioOnly,
                        headers = opt.headers,
                        sourcePageUrl = opt.sourcePageUrl ?: item.sourcePageUrl ?: opt.url
                    )
                }
                val resolved = ResolvedLinkResult(
                    title = item.title,
                    sourceDomain = item.creator,
                    pageUrl = item.sourcePageUrl ?: item.directMediaUrl.orEmpty(),
                    thumbnailUrl = item.thumbnailUrl,
                    variants = variants
                )
                _qualityPickerState.value = QualityPickerState.Ready(
                    item = item,
                    resolved = resolved,
                    defaultSegments = defaultSegmentsCached
                )
            }.onFailure { err ->
                _qualityPickerState.value = QualityPickerState.Error(
                    item = item,
                    message = err.message ?: "Could not load downloadable formats."
                )
            }
        }
    }

    fun openQualityPickerWithCapturedStreams(
        item: DiscoverMediaItem,
        capturedStreams: List<DetectedStream>,
        baseHeaders: Map<String, String>
    ) {
        if (capturedStreams.isEmpty()) {
            openQualityPicker(item)
            return
        }
        val watchUrl = item.sourcePageUrl ?: "https://m.youtube.com/watch?v=${item.youtubeVideoId}"
        _qualityPickerState.value = QualityPickerState.Loading(item, "Analyzing captured player streams...")
        viewModelScope.launch {
            runCatching {
                linkResolver.expandSniffedStreams(
                    pageTitle = item.title,
                    pageUrl = watchUrl,
                    streams = capturedStreams,
                    hasBlobPlayerOnPage = true,
                    baseHeaders = baseHeaders,
                    allowDirectPageFallback = true
                )
            }.onSuccess { resolved ->
                val enriched = resolved.copy(
                    title = item.title,
                    thumbnailUrl = resolved.thumbnailUrl ?: item.thumbnailUrl
                )
                _qualityPickerState.value = QualityPickerState.Ready(
                    item = item,
                    resolved = enriched,
                    defaultSegments = defaultSegmentsCached
                )
            }.onFailure {
                openQualityPicker(item)
            }
        }
    }

    fun dismissQualityPicker() {
        _qualityPickerState.value = QualityPickerState.Hidden
    }

    fun enqueueResolvedVariant(
        item: DiscoverMediaItem,
        variant: ResolvedMediaVariant,
        segments: Int,
        extractAudioAfter: Boolean,
        onQueued: (String) -> Unit
    ) {
        _qualityPickerState.value = QualityPickerState.Hidden
        viewModelScope.launch {
            val cleanBase = item.title.take(44).trim().ifBlank { "gn_media" }
            val archiveHeaders = if (item.archiveIdentifier != null) {
                mapOf(
                    "Referer" to "https://archive.org/details/${item.archiveIdentifier}",
                    "Origin" to "https://archive.org"
                )
            } else {
                emptyMap()
            }
            val effectiveVariant = variant.copy(
                headers = variant.headers.ifEmpty { archiveHeaders },
                sourcePageUrl = variant.sourcePageUrl
                    ?: item.sourcePageUrl
                    ?: item.youtubeVideoId?.let { "https://m.youtube.com/watch?v=$it" }
            )
            downloadEngine.enqueueResolvedVariant(
                variant = effectiveVariant,
                title = cleanBase,
                requestedSegments = segments,
                extractAudioAfterDownload = extractAudioAfter
            )
            onQueued("Queued $cleanBase (${variant.label})")
        }
    }

    fun enqueueSelectedOption(
        item: DiscoverMediaItem,
        option: MediaDownloadOption,
        segments: Int,
        onQueued: (String) -> Unit
    ) {
        _qualityPickerState.value = QualityPickerState.Hidden
        viewModelScope.launch {
            val ext = when {
                option.mimeType.contains("mpeg") -> "mp3"
                option.mimeType.contains("audio/mp4") -> "m4a"
                option.mimeType.contains("ogg") -> "ogg"
                option.mimeType.contains("flac") -> "flac"
                option.mimeType.contains("webm") -> "webm"
                option.mimeType.contains("matroska") -> "mkv"
                else -> "mp4"
            }
            val cleanBase = item.title.take(44).trim()
            val fileName = FormatUtils.sanitizeFileName("$cleanBase.$ext")
            val archiveHeaders = if (item.archiveIdentifier != null) {
                mapOf(
                    "Referer" to "https://archive.org/details/${item.archiveIdentifier}",
                    "Origin" to "https://archive.org"
                )
            } else {
                emptyMap()
            }
            val headers = option.headers.ifEmpty { archiveHeaders }
            val pageOrigin = option.sourcePageUrl ?: item.sourcePageUrl
            if (option.audioUrl != null || option.streamKind != com.example.media.StreamKind.PROGRESSIVE) {
                downloadEngine.enqueueResolvedVariant(
                    variant = ResolvedMediaVariant(
                        id = option.id,
                        label = option.label,
                        formatTag = option.formatTag,
                        videoUrl = option.url,
                        audioUrl = option.audioUrl,
                        mimeType = option.mimeType,
                        streamKind = option.streamKind,
                        height = option.qualityRank,
                        sizeBytes = option.sizeBytes,
                        isAudioOnly = option.isAudioOnly,
                        headers = headers,
                        sourcePageUrl = pageOrigin
                    ),
                    title = cleanBase,
                    requestedSegments = segments,
                    extractAudioAfterDownload = false
                )
                onQueued("Queued $cleanBase (${option.label})")
            } else {
                downloadEngine.enqueueDownload(
                    url = option.url,
                    customFileName = fileName,
                    requestedSegments = segments,
                    requestHeaders = headers,
                    sourcePageUrl = pageOrigin
                )
                onQueued("Queued $fileName (${option.label})")
            }
        }
    }
}
