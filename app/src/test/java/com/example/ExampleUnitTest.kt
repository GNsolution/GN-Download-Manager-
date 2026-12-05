package com.example

import com.example.browser.SnifferUrlMatcher
import com.example.data.db.DownloadStatus
import com.example.data.db.DownloadTaskEntity
import com.example.data.db.DownloadTaskWithSegments
import com.example.data.feed.InterestProfileEngine
import com.example.util.FormatUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {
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
    fun `interest profile engine extracts music keywords from song downloads`() {
        val sampleTask = DownloadTaskWithSegments(
            task = DownloadTaskEntity(
                id = 1L,
                url = "https://example.com/acoustic_dance_song.mp3",
                fileName = "Acoustic Dance Song Mix.mp3",
                mimeType = "audio/mpeg",
                totalBytes = 4_200_000L,
                downloadedBytes = 4_200_000L,
                speedBytesPerSec = 0L,
                segmentCount = 4,
                supportsRange = true,
                status = DownloadStatus.COMPLETED,
                localTempPath = "/tmp/song.part",
                outputUri = "content://downloads/1",
                errorMessage = null
            ),
            segments = emptyList()
        )

        val profile = InterestProfileEngine.extractProfile(listOf(sampleTask), emptyList())
        assertTrue(profile.prefersAudio)
        assertTrue(profile.topKeywords.contains("music"))
        assertTrue(profile.topKeywords.contains("acoustic"))
    }

    @Test
    fun `theme mode and app language metadata behave as expected`() {
        assertEquals(3, com.example.data.prefs.ThemeMode.entries.size)
        assertEquals(6, com.example.data.prefs.AppLanguage.entries.size)
        assertEquals("ar", com.example.data.prefs.AppLanguage.AR.tag)
        assertEquals("ur", com.example.data.prefs.AppLanguage.UR.tag)
        assertEquals("English", com.example.data.prefs.AppLanguage.EN.nativeLabel)
        val defaults = com.example.data.prefs.EnginePreferences()
        assertEquals(com.example.data.prefs.ThemeMode.DARK, defaults.themeMode)
        assertTrue(defaults.inlineLivePreview)
        assertEquals(1.0f, defaults.defaultPlaybackSpeed, 0.001f)
    }

    @Test
    fun `resolved playback media carries headers and fallback quality options`() {
        val headers = mapOf("Referer" to "https://archive.org/", "User-Agent" to "TestUA")
        val option = com.example.data.feed.MediaDownloadOption(
            id = "hd",
            label = "720p MP4",
            formatTag = "MP4 • H.264",
            url = "https://cdn.example.com/video_720p.mp4",
            mimeType = "video/mp4",
            sizeBytes = 10_000_000L,
            isAudioOnly = false,
            qualityRank = 720
        )
        val media = com.example.data.feed.ResolvedPlaybackMedia(
            title = "Sample",
            subtitle = "Archive",
            url = option.url,
            mimeType = option.mimeType,
            isAudioOnly = false,
            qualityOptions = listOf(option),
            headers = headers,
            thumbnailUrl = "https://archive.org/services/img/sample",
            sourcePageUrl = "https://archive.org/details/sample"
        )
        assertEquals("https://archive.org/", media.headers["Referer"])
        assertEquals("https://archive.org/details/sample", media.sourcePageUrl)
        assertEquals("https://archive.org/services/img/sample", media.thumbnailUrl)
        assertEquals(1, media.qualityOptions.size)
        assertEquals("00:10", FormatUtils.formatEta(10_000L, 1_000L))
    }

    @Test
    fun `detected stream preserves headers and cookie jar works cleanly`() {
        val stream = com.example.browser.DetectedStream(
            mediaUrl = "https://cdn.example.com/video.mp4",
            pageUrl = "https://archive.org/details/sample",
            pageTitle = "Sample Video",
            mimeType = "video/mp4",
            qualityLabel = "720P",
            requestHeaders = mapOf("Referer" to "https://archive.org/details/sample")
        )
        assertEquals("https://archive.org/details/sample", stream.requestHeaders["Referer"])
        val jar = com.example.network.WebViewCookieJar()
        val client = com.example.download.DownloadProber.defaultOkHttpClient()
        assertEquals(0, jar.loadForRequest(okhttp3.HttpUrl.Builder().scheme("https").host("archive.org").build()).size)
        assertTrue(client.followRedirects)
    }

    @Test
    fun `sniffer matcher handles mime query params and opaque range probes`() {
        assertTrue(SnifferUrlMatcher.isMediaCandidate("https://cdn.example.com/play?mime=video%2Fmp4"))
        assertTrue(SnifferUrlMatcher.isMediaCandidate("https://cdn.example.com/stream?format=mp4&id=42"))
        assertEquals("audio/mp4", SnifferUrlMatcher.guessMime("https://cdn.example.com/play?mime=audio%2Fmp4"))
        assertEquals("video/webm", SnifferUrlMatcher.guessMime("https://cdn.example.com/play?mime=video/webm"))

        assertTrue(
            SnifferUrlMatcher.isOpaqueRangeMediaProbeCandidate(
                url = "https://cdn.example.com/stream/849",
                requestHeaders = mapOf("Range" to "bytes=0-1024")
            )
        )
        assertTrue(
            SnifferUrlMatcher.isOpaqueRangeMediaProbeCandidate(
                url = "https://cdn.example.com/stream/849",
                requestHeaders = mapOf("Accept" to "video/mp4, */*;q=0.8")
            )
        )
        assertFalse(
            SnifferUrlMatcher.isOpaqueRangeMediaProbeCandidate(
                url = "https://cdn.example.com/assets/app.js",
                requestHeaders = mapOf("Range" to "bytes=0-1024")
            )
        )
        assertFalse(SnifferUrlMatcher.isMediaCandidate("https://cdn.example.com/assets/poster.jpg?mime=video/mp4"))
    }

    @Test
    fun `manifest parser extracts 1080p 720p 360p and audio variants from hls master playlist`() {
        val master = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aac",NAME="English",URI="audio/main.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=600000,RESOLUTION=640x360,AUDIO="aac"
            low/prog.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1280x720,AUDIO="aac"
            mid/prog.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=4500000,RESOLUTION=1920x1080,AUDIO="aac"
            high/prog.m3u8
        """.trimIndent()

        val variants = com.example.media.ManifestParser.parseHlsMasterPlaylist(
            playlistUrl = "https://cdn.example.com/videos/master.m3u8",
            content = master
        )
        assertEquals(4, variants.size)
        assertEquals(1080, variants[0].height)
        assertEquals("https://cdn.example.com/videos/high/prog.m3u8", variants[0].videoUrl)
        assertEquals("https://cdn.example.com/videos/audio/main.m3u8", variants[0].audioUrl)
        assertEquals(720, variants[1].height)
        assertEquals(360, variants[2].height)
        assertTrue(variants[3].isAudioOnly)
    }

    @Test
    fun `manifest parser parses hls segments aes key and flags drm`() {
        val clearList = """
            #EXTM3U
            #EXT-X-MAP:URI="init.mp4"
            #EXT-X-KEY:METHOD=AES-128,URI="https://cdn.example.com/key.bin",IV=0x00000000000000000000000000000001
            #EXTINF:6.0,
            seg_0.m4s
            #EXTINF:5.5,
            seg_1.m4s
            #EXT-X-ENDLIST
        """.trimIndent()
        val parsed = com.example.media.ManifestParser.parseHlsMediaPlaylist("https://cdn.example.com/v/list.m3u8", clearList)
        assertFalse(parsed.hasUnsupportedDrm)
        assertEquals("AES-128", parsed.encryptionMethod)
        assertEquals("https://cdn.example.com/v/init.mp4", parsed.initSegmentUrl)
        assertEquals(2, parsed.segments.size)
        assertEquals("https://cdn.example.com/v/seg_0.m4s", parsed.segments[0].url)

        val drmList = """
            #EXTM3U
            #EXT-X-KEY:METHOD=SAMPLE-AES,URI="skd://fairplay"
            #EXTINF:4.0,
            seg_0.ts
        """.trimIndent()
        val drmParsed = com.example.media.ManifestParser.parseHlsMediaPlaylist("https://cdn.example.com/v/drm.m3u8", drmList)
        assertTrue(drmParsed.hasUnsupportedDrm)
    }

    @Test
    fun `manifest parser extracts video and split audio representations from dash mpd`() {
        val mpd = """
            <?xml version="1.0" encoding="utf-8"?>
            <MPD type="static">
              <Period>
                <AdaptationSet mimeType="video/mp4">
                  <Representation bandwidth="900000" height="360">
                    <BaseURL>v360.mp4</BaseURL>
                  </Representation>
                  <Representation bandwidth="3200000" height="1080">
                    <BaseURL>v1080.mp4</BaseURL>
                  </Representation>
                </AdaptationSet>
                <AdaptationSet mimeType="audio/mp4">
                  <Representation bandwidth="128000">
                    <BaseURL>audio.m4a</BaseURL>
                  </Representation>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()

        val dashVariants = com.example.media.ManifestParser.parseDashManifest("https://cdn.example.com/dash/stream.mpd", mpd)
        assertEquals(3, dashVariants.size)
        assertEquals(1080, dashVariants[0].height)
        assertEquals(com.example.media.StreamKind.DASH_MUXED, dashVariants[0].streamKind)
        assertEquals("https://cdn.example.com/dash/audio.m4a", dashVariants[0].audioUrl)
        assertTrue(dashVariants[2].isAudioOnly)
    }

    @Test
    fun `sniffer canonical key strips ephemeral range params while preserving auth`() {
        val chunkUrl = "https://cdn.example.com/videoplayback?expire=99999&mime_type=video_mp4&range=0-65535&rn=4&rbuf=1200&token=xyz"
        assertTrue(SnifferUrlMatcher.isMediaCandidate(chunkUrl))
        assertEquals("video/mp4", SnifferUrlMatcher.guessMime(chunkUrl))

        val canonical = SnifferUrlMatcher.canonicalMediaKey(chunkUrl)
        assertEquals(
            "https://cdn.example.com/videoplayback?expire=99999&mime_type=video_mp4&token=xyz",
            canonical
        )
        assertEquals(canonical, SnifferUrlMatcher.stripEphemeralRangeParams(chunkUrl))
    }

    @Test
    fun `media link resolver extracts and unescapes embedded json and og video urls`() {
        val html = """
            <html>
              <head>
                <meta property="og:video" content="https://cdn.example.com/og_480p.mp4?a=1&amp;b=2" />
              </head>
              <body>
                <script>
                  var data = {
                    "playable_url_quality_hd": "https:\/\/video.cdn.example\/hd_720.mp4?efg=abc\u0026oh=xyz",
                    "downloadAddr": "https:\/\/v16.cdn.example\/tt_clip.mp4?mime_type=video_mp4\u0026lr=all"
                  };
                </script>
              </body>
            </html>
        """.trimIndent()

        val candidates = com.example.data.feed.MediaLinkResolver.extractEmbeddedMediaCandidates(html)
        val urls = candidates.map { it.first }
        assertTrue(urls.contains("https://cdn.example.com/og_480p.mp4?a=1&b=2"))
        assertTrue(urls.contains("https://video.cdn.example/hd_720.mp4?efg=abc&oh=xyz"))
        assertTrue(urls.contains("https://v16.cdn.example/tt_clip.mp4?mime_type=video_mp4&lr=all"))
        assertEquals(720, candidates.first { it.first.contains("hd_720.mp4") }.second)
    }

    @Test
    fun `media link resolver extracts direct html5 video and source src tags`() {
        val html = """
            <video controls poster="https://cdn.example.com/poster.jpg">
                <source src="https://cdn.example.com/stream_no_ext?id=101" type="video/mp4" />
            </video>
        """.trimIndent()
        val candidates = com.example.data.feed.MediaLinkResolver.extractEmbeddedMediaCandidates(html)
        assertTrue(candidates.any { it.first == "https://cdn.example.com/stream_no_ext?id=101" })
    }

    @Test
    fun `youtube public feed provider parses atom rss recommendations without sign in`() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <feed xmlns:yt="http://www.youtube.com/xml/schemas/2015" xmlns:media="http://search.yahoo.com/mrss/">
              <entry>
                <yt:videoId>aqz-KE-bpKQ</yt:videoId>
                <title>Big Buck Bunny 60fps 4K</title>
                <author><name>Blender Foundation</name></author>
                <media:group>
                  <media:thumbnail url="https://i.ytimg.com/vi/aqz-KE-bpKQ/hqdefault.jpg" />
                  <media:community>
                    <media:statistics views="18500000" />
                  </media:community>
                </media:group>
              </entry>
            </feed>
        """.trimIndent()

        val items = com.example.data.feed.YouTubePublicFeedProvider.parseAtomFeedXml(xml, "movies", false)
        assertEquals(1, items.size)
        val item = items.first()
        assertEquals("aqz-KE-bpKQ", item.youtubeVideoId)
        assertEquals("Big Buck Bunny 60fps 4K", item.title)
        assertEquals("Blender Foundation", item.creator)
        assertEquals("https://i.ytimg.com/vi/aqz-KE-bpKQ/hqdefault.jpg", item.thumbnailUrl)
        assertEquals("18.5M Views", item.viewsLabel)
        assertEquals("NO SIGN-IN", item.durationLabel)
    }

    @Test
    fun `url security validator blocks internal loopback metadata private ips and unsafe schemes`() {
        val validator = com.example.security.UrlSecurityValidator
        assertTrue(validator.isSafeExternalHttpUrlSyntaxOnly("https://archive.org/details/movies"))
        assertTrue(validator.isSafeExternalHttpUrlSyntaxOnly("https://www.youtube.com/watch?v=aqz-KE-bpKQ"))
        assertFalse(validator.isSafeExternalHttpUrlSyntaxOnly("http://127.0.0.1:8080/video.mp4"))
        assertFalse(validator.isSafeExternalHttpUrlSyntaxOnly("http://localhost/secret"))
        assertFalse(validator.isSafeExternalHttpUrlSyntaxOnly("http://169.254.169.254/latest/meta-data/"))
        assertFalse(validator.isSafeExternalHttpUrlSyntaxOnly("http://192.168.1.10/stream.mp4"))
        assertFalse(validator.isSafeExternalHttpUrlSyntaxOnly("http://10.0.0.1/file.mp4"))
        assertFalse(validator.isSafeExternalHttpUrlSyntaxOnly("http://[::1]/stream.mp4"))
        assertFalse(validator.isSafeExternalHttpUrlSyntaxOnly("file:///etc/passwd"))
        assertFalse(validator.isSafeExternalHttpUrlSyntaxOnly("javascript:alert(1)"))
    }

    @Test
    fun `sanitizeFileName prevents traversal dots and path separators`() {
        val sanitized = FormatUtils.sanitizeFileName("../../etc/passwd")
        assertFalse(sanitized.contains(".."))
        assertFalse(sanitized.contains("/"))
        assertFalse(sanitized.contains("\\"))
        assertEquals("etc_passwd", sanitized)
        assertTrue(FormatUtils.sanitizeFileName("..").startsWith("download_"))
    }

    @Test
    fun `interest profile engine ignores youtube query param noise like expire and khmp`() {
        val task = DownloadTaskWithSegments(
            task = DownloadTaskEntity(
                id = 2L,
                url = "https://rr3.googlevideo.com/videoplayback?expire=173999&khmp=99ab&token=secret",
                fileName = "blender_sci_fi_short_1080p.mp4",
                mimeType = "video/mp4",
                totalBytes = 10_000_000L,
                downloadedBytes = 10_000_000L,
                speedBytesPerSec = 0L,
                segmentCount = 4,
                supportsRange = true,
                status = DownloadStatus.COMPLETED,
                localTempPath = "/tmp/blender.part",
                outputUri = "content://downloads/2",
                errorMessage = null
            ),
            segments = emptyList()
        )
        val profile = InterestProfileEngine.extractProfile(listOf(task), emptyList())
        assertFalse(profile.topKeywords.contains("youtube"))
        assertFalse(profile.topKeywords.contains("expire"))
        assertFalse(profile.topKeywords.contains("khmp"))
        assertFalse(profile.topKeywords.contains("googlevideo"))
        assertTrue(profile.topKeywords.contains("blender"))
    }

    @Test
    fun `manifest parser rejects xml doctype xxe payloads and private base urls`() {
        val xxeMpd = """
            <?xml version="1.0" encoding="utf-8"?>
            <!DOCTYPE foo [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
            <MPD type="static"><Period><AdaptationSet mimeType="video/mp4"><Representation height="720"><BaseURL>&xxe;</BaseURL></Representation></AdaptationSet></Period></MPD>
        """.trimIndent()
        assertTrue(com.example.media.ManifestParser.parseDashManifest("https://cdn.example.com/a.mpd", xxeMpd).isEmpty())

        val ssrfMpd = """
            <?xml version="1.0" encoding="utf-8"?>
            <MPD type="static">
              <Period>
                <AdaptationSet mimeType="video/mp4">
                  <Representation bandwidth="900000" height="720">
                    <BaseURL>http://169.254.169.254/latest/meta-data/</BaseURL>
                  </Representation>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        assertTrue(com.example.media.ManifestParser.parseDashManifest("https://cdn.example.com/b.mpd", ssrfMpd).isEmpty())
    }

    @Test
    fun `youtube extractor parses video ids from watch shorts embed live and youtu be urls`() {
        val extractor = com.example.data.feed.YouTubePublicStreamExtractor
        assertEquals("aqz-KE-bpKQ", extractor.extractYouTubeVideoId("https://www.youtube.com/watch?v=aqz-KE-bpKQ&t=12s"))
        assertEquals("aqz-KE-bpKQ", extractor.extractYouTubeVideoId("https://youtu.be/aqz-KE-bpKQ?si=abc"))
        assertEquals("aqz-KE-bpKQ", extractor.extractYouTubeVideoId("https://m.youtube.com/shorts/aqz-KE-bpKQ"))
        assertEquals("aqz-KE-bpKQ", extractor.extractYouTubeVideoId("https://www.youtube.com/embed/aqz-KE-bpKQ"))
        assertEquals("aqz-KE-bpKQ", extractor.extractYouTubeVideoId("https://www.youtube.com/live/aqz-KE-bpKQ?feature=share"))
        assertEquals("aqz-KE-bpKQ", extractor.extractYouTubeVideoId("aqz-KE-bpKQ"))
        assertEquals(null, extractor.extractYouTubeVideoId("https://vimeo.com/123456"))
    }

    @Test
    fun `youtube extractor pairs only matching video and audio containers`() {
        val mp4Audio = com.example.data.feed.ParsedYouTubeFormat(
            itag = 140,
            url = "https://rr1.googlevideo.com/audio_mp4",
            mimeType = "audio/mp4; codecs=\"mp4a.40.2\"",
            baseMime = "audio/mp4",
            codecs = "mp4a.40.2",
            height = 0,
            width = 0,
            bitrateBps = 128_000L,
            contentLength = 1_000_000L,
            qualityLabel = "",
            isProgressive = false,
            isAudioOnly = true
        )
        val mp4Video1080 = com.example.data.feed.ParsedYouTubeFormat(
            itag = 137,
            url = "https://rr1.googlevideo.com/v1080_mp4",
            mimeType = "video/mp4; codecs=\"avc1.640028\"",
            baseMime = "video/mp4",
            codecs = "avc1.640028",
            height = 1080,
            width = 1920,
            bitrateBps = 3_200_000L,
            contentLength = 20_000_000L,
            qualityLabel = "1080p",
            isProgressive = false,
            isAudioOnly = false
        )
        val webmVideo1440 = com.example.data.feed.ParsedYouTubeFormat(
            itag = 271,
            url = "https://rr1.googlevideo.com/v1440_webm",
            mimeType = "video/webm; codecs=\"vp9\"",
            baseMime = "video/webm",
            codecs = "vp9",
            height = 1440,
            width = 2560,
            bitrateBps = 5_000_000L,
            contentLength = 35_000_000L,
            qualityLabel = "1440p",
            isProgressive = false,
            isAudioOnly = false
        )

        // When only audio/mp4 exists, WebM VP9 video is excluded so MediaMuxer never mismatches
        val paired = com.example.data.feed.YouTubePublicStreamExtractor.buildCompatibleAdaptivePairs(
            formats = listOf(webmVideo1440, mp4Video1080),
            mp4Audio = mp4Audio to 1_000_000L,
            webmAudio = null,
            existingProgressiveHeights = setOf(360)
        )
        assertEquals(1, paired.size)
        assertEquals(137, paired.first().first.itag)
        assertEquals(140, paired.first().second.first.itag)
    }

    @Test
    fun `media link resolver unescapes html entities cleanly`() {
        assertEquals(
            "Blender \"Open\" Movie & Soundtrack's #1",
            com.example.data.feed.MediaLinkResolver.unescapeHtmlEntities(
                "Blender &quot;Open&quot; Movie &amp; Soundtrack&#39;s &#35;1"
            )
        )
    }
}

