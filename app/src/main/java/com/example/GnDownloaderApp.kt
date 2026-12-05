package com.example

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.example.data.db.GnDatabase
import com.example.data.feed.MediaLinkResolver
import com.example.data.feed.OpenMediaFeedRepository
import com.example.data.prefs.PreferencesRepository
import com.example.data.repo.DownloadRepository
import com.example.download.DownloadProber
import com.example.download.MultiSegmentDownloadEngine
import com.example.download.StorageExporter
import com.example.media.AndroidMediaStudioEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class GnDownloaderApp : Application(), ImageLoaderFactory {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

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
    lateinit var mediaLinkResolver: MediaLinkResolver
        private set

    override fun onCreate() {
        super.onCreate()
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
        downloadEngine = MultiSegmentDownloadEngine(
            context = this,
            repository = repository,
            preferencesRepository = preferencesRepository,
            storageExporter = storageExporter,
            mediaStudioEngine = mediaStudioEngine
        )
        openMediaFeedRepository = OpenMediaFeedRepository()
        mediaLinkResolver = MediaLinkResolver(openMediaFeedRepository)

        appScope.launch {
            if (preferencesRepository.preferences.first().autoRecoverOnLaunch) {
                downloadEngine.recoverInterruptedOnColdStart()
            }
        }
    }

    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .okHttpClient { DownloadProber.defaultOkHttpClient() }
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.22)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    .maxSizeBytes(48L * 1024 * 1024)
                    .build()
            }
            .respectCacheHeaders(false)
            .crossfade(true)
            .build()
    }
}
