package com.example

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.example.browser.BackgroundWebViewCapture
import com.example.data.db.DownloadTaskEntity
import com.example.data.db.GnDatabase
import com.example.data.feed.MediaLinkResolver
import com.example.data.feed.OpenMediaFeedRepository
import com.example.data.prefs.PreferencesRepository
import com.example.data.repo.DownloadRepository
import com.example.download.DownloadProber
import com.example.download.MultiSegmentDownloadEngine
import com.example.download.RefreshedStreamTarget
import com.example.download.StorageExporter
import com.example.media.AndroidMediaStudioEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import com.example.data.feed.YouTubePublicStreamExtractor
import com.example.util.AppErrorHandler
import kotlin.math.abs

class GnDownloaderApp : Application(), ImageLoaderFactory {

    private val appScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + AppErrorHandler.createCoroutineExceptionHandler("AppScope")
    )

    lateinit var database: GnDatabase
        private set
    lateinit var preferencesRepository: PreferencesRepository
        private set
    lateinit var repository: DownloadRepository
        private set
    lateinit var storageExporter: StorageExporter
        private set
    lateinit var downloadEngine: MultiSegmentDownloadEngine
        private set
    lateinit var mediaStudioEngine: AndroidMediaStudioEngine
        private set
    lateinit var openMediaFeedRepository: OpenMediaFeedRepository
        private set
    lateinit var backgroundWebViewCapture: BackgroundWebViewCapture
        private set
    lateinit var chromiumStreamBridge: com.example.download.ChromiumStreamBridge
        private set
    lateinit var mediaLinkResolver: MediaLinkResolver
        private set

    override fun onCreate() {
        super.onCreate()
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            AppErrorHandler.record("Uncaught (${thread.name})", throwable)
            previousHandler?.uncaughtException(thread, throwable)
        }

        database = GnDatabase.getInstance(this)
        preferencesRepository = PreferencesRepository(this)
        repository = DownloadRepository(
            downloadDao = database.downloadDao(),
            sniffedMediaDao = database.sniffedMediaDao(),
            mediaJobDao = database.mediaJobDao()
        )
        storageExporter = StorageExporter(this)
        mediaStudioEngine = AndroidMediaStudioEngine(
            context = this,
            storageExporter = storageExporter
        )
        chromiumStreamBridge = com.example.download.ChromiumStreamBridge(this)
        downloadEngine = MultiSegmentDownloadEngine(
            context = this,
            repository = repository,
            preferencesRepository = preferencesRepository,
            storageExporter = storageExporter,
            mediaStudioEngine = mediaStudioEngine,
            chromiumStreamBridge = chromiumStreamBridge
        )
        openMediaFeedRepository = OpenMediaFeedRepository()
        backgroundWebViewCapture = BackgroundWebViewCapture(this)
        mediaLinkResolver = MediaLinkResolver(
            openMediaRepo = openMediaFeedRepository,
            backgroundCapture = { targetUrl ->
                backgroundWebViewCapture.captureStreams(targetUrl)
            }
        )
        openMediaFeedRepository.fallbackLinkResolver = { targetUrl ->
            mediaLinkResolver.resolveUrl(rawUrl = targetUrl, allowBackgroundCapture = true)
        }
        downloadEngine.streamRefresher = { task -> refreshExpiredDownloadTask(task) }

        appScope.launch {
            if (preferencesRepository.preferences.first().autoRecoverOnLaunch) {
                downloadEngine.recoverInterruptedOnColdStart()
            }
        }
    }

    private suspend fun refreshExpiredDownloadTask(task: DownloadTaskEntity): RefreshedStreamTarget? {
        val pageUrl = task.sourcePageUrl?.takeIf { it.startsWith("http") } ?: return null
        val wantAudio = task.mimeType.startsWith("audio/")
        val wantMuxed = !task.audioSourceUrl.isNullOrBlank()

        var variants = runCatching {
            mediaLinkResolver.resolveUrl(rawUrl = pageUrl, allowBackgroundCapture = true)
        }.getOrNull()?.variants.orEmpty()

        if (variants.isEmpty() && YouTubePublicStreamExtractor.extractYouTubeVideoId(pageUrl) != null) {
            variants = runCatching {
                YouTubePublicStreamExtractor().extractPublicStreams(pageUrl)?.variants.orEmpty()
            }.getOrDefault(emptyList())
        }
        if (variants.isEmpty()) return null

        val matchingType = variants.filter { it.isAudioOnly == wantAudio }.ifEmpty { variants }
        val pool = if (wantMuxed) {
            matchingType.filter { !it.audioUrl.isNullOrBlank() }.ifEmpty { matchingType }
        } else matchingType

        val chosen = if (task.preferredHeight > 0) {
            pool.minByOrNull { abs(it.height - task.preferredHeight) }
        } else {
            pool.firstOrNull()
        } ?: return null

        val fallbackAudio = if (wantMuxed && chosen.audioUrl.isNullOrBlank()) {
            variants.firstOrNull { it.isAudioOnly }?.videoUrl
        } else chosen.audioUrl

        return RefreshedStreamTarget(
            videoUrl = chosen.videoUrl,
            audioUrl = fallbackAudio,
            headers = chosen.headers
        )
    }

    override fun newImageLoader(): ImageLoader {
        val imageClient = DownloadProber.defaultOkHttpClient().newBuilder()
            .addInterceptor { chain ->
                val req = chain.request()
                val host = req.url.host.lowercase()
                val builder = req.newBuilder()
                when {
                    host.contains("wikimedia.org") || host.contains("wikipedia.org") -> {
                        if (req.header("User-Agent") == null) {
                            builder.header("User-Agent", OpenMediaFeedRepository.WIKIMEDIA_UA)
                        }
                    }
                    host.contains("archive.org") -> {
                        if (req.header("User-Agent") == null) {
                            builder.header("User-Agent", DownloadProber.CHROME_DESKTOP_UA)
                        }
                        if (req.header("Referer") == null) {
                            builder.header("Referer", "https://archive.org/")
                        }
                    }
                    host.contains("ytimg.com") || host.contains("youtube.com") -> {
                        if (req.header("User-Agent") == null) {
                            builder.header("User-Agent", DownloadProber.CHROME_DESKTOP_UA)
                        }
                        if (req.header("Referer") == null) {
                            builder.header("Referer", "https://www.youtube.com/")
                        }
                    }
                    else -> {
                        if (req.header("User-Agent") == null) {
                            builder.header("User-Agent", DownloadProber.CHROME_DESKTOP_UA)
                        }
                    }
                }
                chain.proceed(builder.build())
            }
            .build()

        return ImageLoader.Builder(this)
            .okHttpClient { imageClient }
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.24)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    .maxSizeBytes(64L * 1024 * 1024)
                    .build()
            }
            .respectCacheHeaders(false)
            .crossfade(true)
            .build()
    }
}
