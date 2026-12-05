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
}

