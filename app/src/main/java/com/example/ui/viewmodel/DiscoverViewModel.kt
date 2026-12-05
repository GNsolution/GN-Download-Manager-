package com.example.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.GnDownloaderApp
import com.example.data.db.DownloadTaskEntity
import com.example.data.feed.DiscoverCategory
import com.example.data.feed.DiscoverMediaItem
import com.example.data.feed.InterestProfile
import com.example.data.feed.InterestProfileEngine
import com.example.data.feed.MediaDownloadOption
import com.example.data.feed.OpenMediaFeedRepository
import com.example.data.feed.ResolvedPlaybackMedia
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
    data class Loading(val item: DiscoverMediaItem) : QualityPickerState()
    data class Ready(
        val item: DiscoverMediaItem,
        val options: List<MediaDownloadOption>,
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
    private val downloadEngine = app.downloadEngine
    private val prefsRepo = app.preferencesRepository

    private val _selectedCategory = MutableStateFlow(DiscoverCategory.FOR_YOU)
    private val _searchQuery = MutableStateFlow("")
    private val _items = MutableStateFlow<List<DiscoverMediaItem>>(emptyList())
    private val _isLoading = MutableStateFlow(true)
    private val _isLoadingMore = MutableStateFlow(false)
    private val _resolvingPlayId = MutableStateFlow<String?>(null)
    private val _resolvingPreviewId = MutableStateFlow<String?>(null)
    private val _activeInlinePreview = MutableStateFlow<Pair<String, ResolvedPlaybackMedia>?>(null)
    private val _youtubeRecommendations = MutableStateFlow<List<DiscoverMediaItem>>(emptyList())
    private val _errorMessage = MutableStateFlow<String?>(null)
    private val _qualityPickerState = MutableStateFlow<QualityPickerState>(QualityPickerState.Hidden)
    val qualityPickerState: StateFlow<QualityPickerState> = _qualityPickerState.asStateFlow()

    private var currentPage = 1
    private var fetchJob: Job? = null
    private var defaultSegmentsCached = 4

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
        initialValue = DiscoverUiState()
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

        // Automatically update Discover FOR_YOU feed whenever recent downloads/interests change
        viewModelScope.launch {
            interestFlow.collect { profile ->
                if (_selectedCategory.value == DiscoverCategory.FOR_YOU && _searchQuery.value.isBlank()) {
                    loadFeedPage(page = 1, profileOverride = profile)
                }
            }
        }
    }

    fun selectCategory(category: DiscoverCategory) {
        if (_selectedCategory.value == category) return
        _selectedCategory.value = category
        refreshFeed()
    }

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun searchByKeyword(keyword: String) {
        _searchQuery.value = keyword
        refreshFeed()
    }

    fun submitSearch() {
        refreshFeed()
    }

    fun refreshFeed() {
        loadFeedPage(page = 1, profileOverride = uiState.value.interestProfile)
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

    private fun loadFeedPage(page: Int, profileOverride: InterestProfile) {
        fetchJob?.cancel()
        fetchJob = viewModelScope.launch {
            currentPage = page
            _isLoading.value = true
            _errorMessage.value = null
            if (page == 1) {
                launch {
                    runCatching {
                        feedRepository.fetchYouTubeRecommendations(
                            category = _selectedCategory.value,
                            searchQuery = _searchQuery.value,
                            interestProfile = profileOverride,
                            limit = 10
                        )
                    }.onSuccess { ytItems ->
                        _youtubeRecommendations.value = ytItems
                    }
                }
            }
            runCatching {
                feedRepository.fetchFeed(
                    category = _selectedCategory.value,
                    searchQuery = _searchQuery.value,
                    interestProfile = profileOverride,
                    page = page
                )
            }.onSuccess { list ->
                _items.value = list
            }.onFailure { err ->
                _errorMessage.value = err.message ?: "Unable to load media feed"
            }
            _isLoading.value = false
        }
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
                onError(err.message ?: "Unable to start live preview")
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
                onError(err.message ?: "Unable to play this item")
            }
            _resolvingPlayId.value = null
        }
    }

    fun openQualityPicker(item: DiscoverMediaItem) {
        _qualityPickerState.value = QualityPickerState.Loading(item)
        viewModelScope.launch {
            runCatching {
                feedRepository.resolveDownloadOptions(item)
            }.onSuccess { options ->
                _qualityPickerState.value = QualityPickerState.Ready(
                    item = item,
                    options = options,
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

    fun dismissQualityPicker() {
        _qualityPickerState.value = QualityPickerState.Hidden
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
            if (option.audioUrl != null || option.streamKind != com.example.media.StreamKind.PROGRESSIVE) {
                downloadEngine.enqueueResolvedVariant(
                    variant = com.example.media.ResolvedMediaVariant(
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
                        headers = headers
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
                    requestHeaders = headers
                )
                onQueued("Queued $fileName (${option.label})")
            }
        }
    }
}
