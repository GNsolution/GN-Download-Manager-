package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.browser.SnifferUrlMatcher
import com.example.data.db.DownloadSegmentEntity
import com.example.data.db.DownloadStatus
import com.example.data.db.DownloadTaskEntity
import com.example.data.db.GnDatabase
import com.example.data.db.SegmentStatus
import com.example.util.FormatUtils
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun `app name matches GN Downloader`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("GN Downloader", context.getString(R.string.app_name))
    }

    @Test
    fun `cold start recovery marks interrupted active downloads as recoverable`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, GnDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.downloadDao()
            val taskId = dao.insertTask(
                DownloadTaskEntity(
                    url = "https://example.com/video_1080p.mp4",
                    fileName = "video_1080p.mp4",
                    mimeType = "video/mp4",
                    totalBytes = 10_000_000L,
                    downloadedBytes = 2_500_000L,
                    speedBytesPerSec = 500_000L,
                    segmentCount = 4,
                    supportsRange = true,
                    status = DownloadStatus.ACTIVE,
                    localTempPath = "/tmp/video.part",
                    outputUri = null,
                    errorMessage = null
                )
            )
            dao.insertSegments(
                listOf(
                    DownloadSegmentEntity(
                        taskId = taskId,
                        segmentIndex = 0,
                        startByte = 0L,
                        endByte = 4_999_999L,
                        downloadedBytes = 2_500_000L,
                        status = SegmentStatus.ACTIVE
                    ),
                    DownloadSegmentEntity(
                        taskId = taskId,
                        segmentIndex = 1,
                        startByte = 5_000_000L,
                        endByte = 9_999_999L,
                        downloadedBytes = 0L,
                        status = SegmentStatus.PENDING
                    )
                )
            )

            dao.pauseActiveSegmentsOnRecovery()
            val recoveredCount = dao.markInterruptedAsRecoverable()
            assertEquals(1, recoveredCount)

            val loaded = dao.getTaskWithSegments(taskId)!!
            assertEquals(DownloadStatus.RECOVERABLE, loaded.task.status)
            assertEquals(0L, loaded.task.speedBytesPerSec)
            assertEquals(SegmentStatus.PAUSED, loaded.segments.first { it.segmentIndex == 0 }.status)
        } finally {
            db.close()
        }
    }

    @Test
    fun `sniffer matcher detects media urls and resolution tags`() {
        assertTrue(SnifferUrlMatcher.isMediaCandidate("https://cdn.example.com/clip_1080p.mp4?token=abc"))
        assertTrue(SnifferUrlMatcher.isMediaCandidate("https://cdn.example.com/stream/playlist.m3u8"))
        assertFalse(SnifferUrlMatcher.isMediaCandidate("https://cdn.example.com/styles/app.css"))
        assertEquals("1080P", SnifferUrlMatcher.inferQualityLabel("https://cdn.example.com/clip_1080p.mp4", "video/mp4"))
        assertEquals("HLS Stream", SnifferUrlMatcher.inferQualityLabel("https://cdn.example.com/live.m3u8", "application/vnd.apple.mpegurl"))
    }

    @Test
    fun `format utils sanitizes filenames and formats sizes`() {
        assertEquals("my_video_file.mp4", FormatUtils.sanitizeFileName("my:video/file.mp4"))
        assertEquals("1.00 MB", FormatUtils.formatBytes(1024L * 1024L))
        assertEquals("01:05", FormatUtils.formatDurationMs(65_000L))
    }

    @Test
    fun `youtube extractor extracts balanced json and filters ciphered drm and ssrf urls`() {
        val html = """
            <html><script>var ytInitialPlayerResponse = {"videoDetails":{"title":"Test {Clip}","author":"Creator"},"playabilityStatus":{"status":"OK"},"streamingData":{"formats":[{"itag":18,"url":"https://rr1.googlevideo.com/videoplayback?itag=18","mimeType":"video/mp4; codecs=\"avc1.42001E, mp4a.40.2\"","height":360,"width":640,"bitrate":500000,"qualityLabel":"360p"},{"itag":22,"signatureCipher":"s=encrypted&url=https://rr1.googlevideo.com/ciphered","mimeType":"video/mp4","height":720},{"itag":99,"drmFamilies":["WIDEVINE"],"url":"https://rr1.googlevideo.com/drm","mimeType":"video/mp4","height":1080},{"itag":98,"url":"http://127.0.0.1/ssrf.mp4","mimeType":"video/mp4","height":480}],"adaptiveFormats":[{"itag":137,"url":"https://rr1.googlevideo.com/videoplayback?itag=137","mimeType":"video/mp4; codecs=\"avc1.640028\"","height":1080,"width":1920,"bitrate":3200000,"qualityLabel":"1080p"},{"itag":140,"url":"https://rr1.googlevideo.com/videoplayback?itag=140","mimeType":"audio/mp4; codecs=\"mp4a.40.2\"","bitrate":128000}]}};</script></html>
        """.trimIndent()

        val extractedJson = com.example.data.feed.YouTubePublicStreamExtractor
            .extractBalancedJsonAfterMarker(html, "var ytInitialPlayerResponse =")
        assertTrue(extractedJson != null)

        val payload = com.example.data.feed.YouTubePublicStreamExtractor
            .parsePlayerResponseJson(extractedJson!!)
        assertTrue(payload != null)
        assertEquals("OK", payload!!.playabilityStatus)
        assertEquals("Test {Clip}", payload.title)
        assertEquals("Creator", payload.author)
        assertEquals(3, payload.formats.size)
        assertEquals(listOf(18, 137, 140), payload.formats.map { it.itag })
        assertTrue(payload.formats.first { it.itag == 18 }.isProgressive)
        assertFalse(payload.formats.first { it.itag == 137 }.isProgressive)
        assertTrue(payload.formats.first { it.itag == 140 }.isAudioOnly)
    }

    @Test
    fun `youtube feed provider parses search results from ytInitialData html`() {
        val searchHtml = """
            <html><script>var ytInitialData = {"contents":{"twoColumnSearchResultsRenderer":{"primaryContents":{"sectionListRenderer":{"contents":[{"itemSectionRenderer":{"contents":[{"videoRenderer":{"videoId":"aqz-KE-bpKQ","title":{"runs":[{"text":"Big Buck Bunny 4K Open Film"}]},"ownerText":{"runs":[{"text":"Blender Foundation"}]},"lengthText":{"simpleText":"9:56"},"shortViewCountText":{"simpleText":"18M views"},"thumbnail":{"thumbnails":[{"url":"https://i.ytimg.com/vi/aqz-KE-bpKQ/hqdefault.jpg"}]}}},{"videoRenderer":{"videoId":"bad","title":{"runs":[{"text":"Invalid ID"}]}}}]}}]}}}}};</script></html>
        """.trimIndent()

        val results = com.example.data.feed.YouTubePublicFeedProvider.parseSearchHtml(searchHtml)
        assertEquals(1, results.size)
        val first = results.first()
        assertEquals("aqz-KE-bpKQ", first.youtubeVideoId)
        assertEquals("Big Buck Bunny 4K Open Film", first.title)
        assertEquals("Blender Foundation", first.creator)
        assertEquals("9:56", first.durationLabel)
        assertEquals("18M views", first.viewsLabel)
        assertEquals("https://m.youtube.com/watch?v=aqz-KE-bpKQ", first.sourcePageUrl)
    }

    @Test
    fun `database persists sourcePageUrl and preferredHeight for expired stream recovery`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, GnDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.downloadDao()
            val taskId = dao.insertTask(
                DownloadTaskEntity(
                    url = "https://rr1.googlevideo.com/videoplayback?itag=137",
                    fileName = "song_1080p.mp4",
                    mimeType = "video/mp4",
                    totalBytes = 25_000_000L,
                    downloadedBytes = 1_000_000L,
                    speedBytesPerSec = 0L,
                    segmentCount = 4,
                    supportsRange = true,
                    status = DownloadStatus.ACTIVE,
                    localTempPath = "/tmp/song.part",
                    outputUri = null,
                    errorMessage = null,
                    sourcePageUrl = "https://www.youtube.com/watch?v=aqz-KE-bpKQ",
                    preferredHeight = 1080
                )
            )
            val loaded = dao.getTaskWithSegments(taskId)!!.task
            assertEquals("https://www.youtube.com/watch?v=aqz-KE-bpKQ", loaded.sourcePageUrl)
            assertEquals(1080, loaded.preferredHeight)
        } finally {
            db.close()
        }
    }

    @Test
    fun `detector asset loader loads bundled json rules html css overlay and chunk bridge scripts`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val rules = com.example.browser.DetectorAssetLoader.loadPlatformRules(context)
        assertTrue(rules.isNotEmpty())
        val ytRule = rules.firstOrNull { it.id == "youtube" }
        assertTrue(ytRule != null)
        assertTrue(ytRule!!.supportsQueryRangeParam)
        assertTrue(ytRule.stripCookiesOnSignedCdn)

        val withOverlay = com.example.browser.DetectorAssetLoader.buildDetectorInjectionScript(context, showOverlay = true)
        assertTrue(withOverlay.contains("window.__gnShowOverlay = true"))
        assertTrue(withOverlay.contains("gn-detector-pill"))
        assertTrue(withOverlay.contains("addSourceBuffer"))

        val headless = com.example.browser.DetectorAssetLoader.buildDetectorInjectionScript(context, showOverlay = false)
        assertTrue(headless.contains("window.__gnShowOverlay = false"))

        val chunkBridge = com.example.browser.DetectorAssetLoader.loadChunkBridgeScript(context)
        assertTrue(chunkBridge.contains("__gnStreamTransfer"))
        assertTrue(chunkBridge.contains("GnChunkBridge"))
        assertTrue(chunkBridge.contains("var step = 8192"))
        assertTrue(chunkBridge.contains("extractClen"))

        val snifferJs = context.assets.open("detector/sniffer.js").bufferedReader().use { it.readText() }
        assertFalse(snifferJs.contains(".innerHTML"))
        assertTrue(snifferJs.contains("shadowRoot"))
        assertTrue(snifferJs.contains("hlsUrl"))
        assertEquals("Play & Capture", context.getString(R.string.browser_play_capture))
    }

    @Test
    fun `chromium stream bridge resolves lightweight robots txt origin prime urls`() {
        val ytPrime = com.example.download.ChromiumStreamBridge.resolveLightweightOriginPrimeUrl(
            mediaUrl = "https://rr4---sn-test.googlevideo.com/videoplayback?itag=137",
            sourcePageUrl = "https://m.youtube.com/watch?v=aqz-KE-bpKQ"
        )
        assertEquals("https://m.youtube.com/robots.txt", ytPrime)

        val defaultYtPrime = com.example.download.ChromiumStreamBridge.resolveLightweightOriginPrimeUrl(
            mediaUrl = "https://rr4---sn-test.googlevideo.com/videoplayback?itag=137",
            sourcePageUrl = null
        )
        assertEquals("https://www.youtube.com/robots.txt", defaultYtPrime)

        val genericPrime = com.example.download.ChromiumStreamBridge.resolveLightweightOriginPrimeUrl(
            mediaUrl = "https://cdn.example.org/videos/movie.mp4",
            sourcePageUrl = "https://archive.org/details/sample"
        )
        assertEquals("https://archive.org/robots.txt", genericPrime)
    }

    @Test
    fun `youtube public feed provider instant fallback emits crisp 16x9 mqdefault thumbnails`() {
        val provider = com.example.data.feed.YouTubePublicFeedProvider()
        val items = provider.instantFallbackRecommendations(
            category = com.example.data.feed.DiscoverCategory.YOUTUBE
        )
        assertTrue(items.isNotEmpty())
        assertTrue(items.all { it.thumbnailUrl.contains("/mqdefault.jpg") })
        assertTrue(items.all { it.thumbnailUrl.startsWith("https://i.ytimg.com/vi/") })
    }

    @Test
    fun `detector scripts and json rules block vnd yt ump payloads and sync spa page state`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val snifferJs = context.assets.open("detector/sniffer.js").bufferedReader().use { it.readText() }
        val chunkBridgeJs = context.assets.open("detector/chunk_bridge.js").bufferedReader().use { it.readText() }
        val rulesJson = context.assets.open("detector/rules.json").bufferedReader().use { it.readText() }

        assertTrue(snifferJs.contains("vnd.yt-ump"))
        assertTrue(snifferJs.contains("canonicalKey"))
        assertTrue(snifferJs.contains("syncPageState"))
        assertTrue(snifferJs.contains("reportPageState"))
        assertTrue(chunkBridgeJs.contains("vnd.yt-ump"))
        assertTrue(chunkBridgeJs.contains("x-protobuf"))
        assertTrue(rulesJson.contains("itag=\\\\d+"))
    }
}

