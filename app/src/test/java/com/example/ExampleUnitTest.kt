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
        assertEquals("https://i.ytimg.com/vi/aqz-KE-bpKQ/mqdefault.jpg", item.thumbnailUrl)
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

    @Test
    fun `sniffer matcher detects youtube itag heights and adaptive audio tracks`() {
        val ytVideo1080 = "https://rr3---sn-4g5ednsd.googlevideo.com/videoplayback?itag=137&mime=video%2Fmp4&range=0-65535"
        val ytAudio140 = "https://rr3---sn-4g5ednsd.googlevideo.com/videoplayback?itag=140&mime=audio%2Fmp4"
        val redditAudio = "https://v.redd.it/abc123/DASH_AUDIO_128.mp4"

        assertTrue(SnifferUrlMatcher.isMediaCandidate(ytVideo1080))
        assertTrue(SnifferUrlMatcher.isAdaptiveYouTubeVideo(ytVideo1080))
        assertEquals(1080, SnifferUrlMatcher.inferHeight(ytVideo1080))
        assertEquals("1080P", SnifferUrlMatcher.inferQualityLabel(ytVideo1080, "video/mp4"))

        assertTrue(SnifferUrlMatcher.isMediaCandidate(ytAudio140))
        assertTrue(SnifferUrlMatcher.isAdaptiveAudioTrack(ytAudio140, "audio/mp4"))
        assertFalse(SnifferUrlMatcher.isAdaptiveYouTubeVideo(ytAudio140))

        assertTrue(SnifferUrlMatcher.isAdaptiveAudioTrack(redditAudio, "audio/mp4"))
    }

    @Test
    fun `youtube extractor parses innertube config visitor data and sts from html`() {
        val sampleHtml = """
            <script>ytcfg.set({"INNERTUBE_API_KEY":"AIzaSyDummyKeyValue1234567890","VISITOR_DATA":"Cgt12345_AbCdEf","STS":20145});</script>
        """.trimIndent()
        val cfg = com.example.data.feed.YouTubePublicStreamExtractor.parseClientConfigFromHtml(sampleHtml)
        assertTrue(cfg != null)
        assertEquals("AIzaSyDummyKeyValue1234567890", cfg!!.apiKey)
        assertEquals("Cgt12345_AbCdEf", cfg.visitorData)
        assertEquals(20145, cfg.sts)
    }

    @Test
    fun `media link resolver pairs sniffed adaptive video and audio and strips mismatched cdn origin headers`() =
        kotlinx.coroutines.runBlocking {
            val resolver = com.example.data.feed.MediaLinkResolver(
                openMediaRepo = com.example.data.feed.OpenMediaFeedRepository()
            )
            val streams = listOf(
                com.example.browser.DetectedStream(
                    mediaUrl = "https://rr1---sn-test.googlevideo.com/videoplayback?itag=137&mime=video%2Fmp4&range=0-4096",
                    pageUrl = "https://m.youtube.com/watch?v=aqz-KE-bpKQ",
                    pageTitle = "Test Video",
                    mimeType = "video/mp4",
                    qualityLabel = "1080P",
                    requestHeaders = mapOf("User-Agent" to "GuestUA")
                ),
                com.example.browser.DetectedStream(
                    mediaUrl = "https://rr1---sn-test.googlevideo.com/videoplayback?itag=140&mime=audio%2Fmp4&range=0-2048",
                    pageUrl = "https://m.youtube.com/watch?v=aqz-KE-bpKQ",
                    pageTitle = "Test Video",
                    mimeType = "audio/mp4",
                    qualityLabel = "Stream",
                    requestHeaders = mapOf("User-Agent" to "GuestUA")
                )
            )
            val result = resolver.expandSniffedStreams(
                pageTitle = "Test Video",
                pageUrl = "https://www.youtube.com/watch?v=aqz-KE-bpKQ",
                streams = streams,
                hasBlobPlayerOnPage = true,
                baseHeaders = mapOf(
                    "Origin" to "https://m.youtube.com",
                    "Referer" to "https://m.youtube.com/",
                    "User-Agent" to "BaseUA"
                ),
                allowDirectPageFallback = false
            )
            val muxed = result.variants.firstOrNull { it.streamKind == com.example.media.StreamKind.DASH_MUXED }
            val audioOnly = result.variants.firstOrNull { it.isAudioOnly }
            assertTrue(muxed != null)
            assertTrue(audioOnly != null)
            assertEquals(1080, muxed!!.height)
            assertEquals("https://www.youtube.com/watch?v=aqz-KE-bpKQ", muxed.sourcePageUrl)
            assertFalse(muxed.headers.containsKey("Origin"))
            assertFalse(muxed.headers.containsKey("Referer"))
            assertEquals("GuestUA", muxed.headers["User-Agent"])
        }

    @Test
    fun `sniffer filters post requests handles itag only urls and strips unsigned ump params`() {
        assertTrue(
            SnifferUrlMatcher.shouldIgnoreInterceptedRequest(
                method = "POST",
                url = "https://rr3.googlevideo.com/videoplayback?itag=137&ump=1"
            )
        )
        assertFalse(
            SnifferUrlMatcher.shouldIgnoreInterceptedRequest(
                method = "GET",
                url = "https://rr3.googlevideo.com/videoplayback?itag=137"
            )
        )
        assertTrue(
            SnifferUrlMatcher.isMediaCandidate("https://rr3.googlevideo.com/videoplayback?expire=999&itag=137&source=youtube")
        )

        val runtimeUmpUrl =
            "https://rr3.googlevideo.com/videoplayback?expire=999&sparams=expire,itag&itag=18&ump=1&srfvp=1&alr=yes&range=0-1024"
        assertFalse(SnifferUrlMatcher.isSignedUmpLockedUrl(runtimeUmpUrl))
        assertEquals(
            "https://rr3.googlevideo.com/videoplayback?expire=999&sparams=expire,itag&itag=18",
            SnifferUrlMatcher.stripEphemeralRangeParams(runtimeUmpUrl)
        )

        val signedUmpUrl =
            "https://rr3.googlevideo.com/videoplayback?expire=999&sparams=expire,itag,ump&itag=137&ump=1&range=0-1024"
        assertTrue(SnifferUrlMatcher.isSignedUmpLockedUrl(signedUmpUrl))
        assertEquals(
            "https://rr3.googlevideo.com/videoplayback?expire=999&sparams=expire,itag,ump&itag=137&ump=1",
            SnifferUrlMatcher.stripEphemeralRangeParams(signedUmpUrl)
        )
    }

    @Test
    fun `browser route matcher preserves same youtube video across query changes and browser notice avoids discover prompt`() =
        kotlinx.coroutines.runBlocking {
            assertTrue(
                com.example.ui.viewmodel.BrowserViewModel.isSameMediaRoute(
                    "https://m.youtube.com/watch?v=CEbB9kdu8ng",
                    "https://m.youtube.com/watch?v=CEbB9kdu8ng&pp=igg%3D"
                )
            )
            assertFalse(
                com.example.ui.viewmodel.BrowserViewModel.isSameMediaRoute(
                    "https://m.youtube.com/watch?v=CEbB9kdu8ng",
                    "https://m.youtube.com/watch?v=aqz-KE-bpKQ"
                )
            )

            val resolver = com.example.data.feed.MediaLinkResolver(
                openMediaRepo = com.example.data.feed.OpenMediaFeedRepository()
            )
            val emptyBrowserResult = resolver.expandSniffedStreams(
                pageTitle = "Guzarish",
                pageUrl = "https://m.youtube.com/watch?v=CEbB9kdu8ng",
                streams = emptyList(),
                hasBlobPlayerOnPage = true,
                baseHeaders = emptyMap(),
                allowDirectPageFallback = false,
                isBrowserContext = true
            )
            val notice = emptyBrowserResult.noticeMessage.orEmpty()
            assertTrue(notice.contains("Play to Capture"))
            assertTrue(notice.contains("Reload Clean Mode"))
            assertFalse(notice.contains("Watch Free"))
        }

    @Test
    fun `discover repository provides instant curated and youtube snapshots without network`() {
        val repo = com.example.data.feed.OpenMediaFeedRepository()
        val forYou = repo.curatedSnapshot(com.example.data.feed.DiscoverCategory.FOR_YOU, "")
        val music = repo.curatedSnapshot(com.example.data.feed.DiscoverCategory.MUSIC, "")
        val youtube = repo.curatedSnapshot(com.example.data.feed.DiscoverCategory.YOUTUBE, "")
        val shelf = repo.youtubeRecommendationsSnapshot(com.example.data.feed.DiscoverCategory.FOR_YOU, "", limit = 10)

        assertTrue(forYou.isNotEmpty())
        assertTrue(music.isNotEmpty())
        assertTrue(music.all { it.isAudioOnly })
        assertTrue(youtube.isNotEmpty())
        assertTrue(youtube.all { it.youtubeVideoId != null })
        assertTrue(shelf.isNotEmpty())
    }

    @Test
    fun `app error handler classifies errors records history and formats diagnostics`() {
        com.example.util.AppErrorHandler.clearHistory()

        val http403 = com.example.util.AppErrorHandler.record(
            source = "DASH Mux Transfer",
            throwable = com.example.download.HttpStreamExpiredException(403, "HTTP 403 downloading track")
        )
        assertEquals(com.example.util.ErrorCategory.STREAM_EXPIRED, http403.category)
        assertEquals(403, http403.httpCode)
        assertTrue(http403.title.contains("403"))

        val dns = com.example.util.AppErrorHandler.classify(
            throwable = java.net.UnknownHostException("rr4.googlevideo.com")
        )
        assertEquals(com.example.util.ErrorCategory.NETWORK_DNS, dns.category)

        val storage = com.example.util.AppErrorHandler.classify(
            rawMessage = "write failed: ENOSPC (No space left on device)"
        )
        assertEquals(com.example.util.ErrorCategory.STORAGE_FULL, storage.category)

        val htmlPayload = com.example.util.AppErrorHandler.classify(
            rawMessage = "Server returned text/html page instead of media track"
        )
        assertEquals(com.example.util.ErrorCategory.INVALID_HTML_PAYLOAD, htmlPayload.category)

        val drm = com.example.util.AppErrorHandler.classify(
            rawMessage = "Protected DRM (SAMPLE-AES) stream"
        )
        assertEquals(com.example.util.ErrorCategory.DRM_PROTECTED, drm.category)
        assertFalse(drm.isRecoverable)

        assertEquals(1, com.example.util.AppErrorHandler.recentErrors.value.size)
        val diag = com.example.util.AppErrorHandler.formatDiagnosticsText()
        assertTrue(diag.contains("DASH Mux Transfer"))
        assertTrue(diag.contains("403"))

        com.example.util.AppErrorHandler.clearHistory()
        assertTrue(com.example.util.AppErrorHandler.recentErrors.value.isEmpty())
    }

    @Test
    fun `download prober sanitizes signed cdn headers and preserves safe user agent`() {
        val gvUrl = "https://rr4---sn-2uja-pncy.googlevideo.com/videoplayback?expire=1799999999&ip=1.2.3.4&itag=137"
        assertTrue(com.example.download.DownloadProber.isSignedCdnUrl(gvUrl))

        val dirty = mapOf(
            "User-Agent" to "CustomUA",
            "Origin" to "https://m.youtube.com",
            "Referer" to "https://m.youtube.com/watch?v=CEbB9kdu8ng",
            "Cookie" to "VISITOR_INFO1_LIVE=xyz",
            "Range" to "bytes=0-1024"
        )
        val cleanNoCookie = com.example.download.DownloadProber.sanitizeCdnHeaders(gvUrl, dirty, stripCookies = true)
        assertEquals("CustomUA", cleanNoCookie["User-Agent"])
        assertFalse(cleanNoCookie.containsKey("Origin"))
        assertFalse(cleanNoCookie.containsKey("Referer"))
        assertFalse(cleanNoCookie.containsKey("Cookie"))
        assertFalse(cleanNoCookie.containsKey("Range"))

        val regularUrl = "https://cdn.example.org/videos/movie.mp4"
        assertFalse(com.example.download.DownloadProber.isSignedCdnUrl(regularUrl))
        val regularSanitized = com.example.download.DownloadProber.sanitizeCdnHeaders(regularUrl, dirty, stripCookies = true)
        assertEquals("https://m.youtube.com", regularSanitized["Origin"])
        assertEquals("https://m.youtube.com/watch?v=CEbB9kdu8ng", regularSanitized["Referer"])
    }

    @Test
    fun `native transfer bridge inspects magic headers and writes base64 chunks cleanly`() {
        val htmlBytes = "  \n<!DOCTYPE html><html><body>blocked</body></html>".toByteArray()
        assertEquals(
            com.example.nativeengine.MediaMagicType.HTML,
            com.example.nativeengine.NativeTransferBridge.inspectHeaderMagic(htmlBytes)
        )

        val mp4Bytes = byteArrayOf(0x00, 0x00, 0x00, 0x18, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte())
        assertEquals(
            com.example.nativeengine.MediaMagicType.MP4,
            com.example.nativeengine.NativeTransferBridge.inspectHeaderMagic(mp4Bytes)
        )

        val webmBytes = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x01, 0x00)
        assertEquals(
            com.example.nativeengine.MediaMagicType.WEBM,
            com.example.nativeengine.NativeTransferBridge.inspectHeaderMagic(webmBytes)
        )

        val hlsBytes = "#EXTM3U\n#EXT-X-VERSION:3".toByteArray()
        assertEquals(
            com.example.nativeengine.MediaMagicType.HLS_PLAYLIST,
            com.example.nativeengine.NativeTransferBridge.inspectHeaderMagic(hlsBytes)
        )

        val audioBytes = "ID3\u0003\u0000\u0000".toByteArray()
        assertEquals(
            com.example.nativeengine.MediaMagicType.AUDIO,
            com.example.nativeengine.NativeTransferBridge.inspectHeaderMagic(audioBytes)
        )

        val tmp = java.io.File.createTempFile("gn_native_test_", ".bin")
        try {
            assertTrue(com.example.nativeengine.NativeTransferBridge.preallocateFile(tmp, 10L))
            val b64 = java.util.Base64.getEncoder().encodeToString("HELLO".toByteArray())
            val written = com.example.nativeengine.NativeTransferBridge.decodeBase64AndWrite(tmp, 0L, b64)
            assertEquals(5L, written)
            val tail = "WORLD".toByteArray()
            assertEquals(5L, com.example.nativeengine.NativeTransferBridge.writeChunk(tmp, 5L, tail, tail.size))
            assertEquals("HELLOWORLD", tmp.readText())
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun `download prober rewrites query range params and playback model carries web fallback flag`() {
        val baseUrl = "https://rr4---sn-2uja.googlevideo.com/videoplayback?expire=9999&itag=137&range=0-100"
        val rewritten = com.example.download.DownloadProber.appendOrReplaceQueryRange(baseUrl, 0L, 65535L)
        assertTrue(rewritten.contains("expire=9999"))
        assertTrue(rewritten.contains("itag=137"))
        assertTrue(rewritten.contains("range=0-65535"))
        assertFalse(rewritten.contains("range=0-100"))

        val fallbackPlayback = com.example.data.feed.ResolvedPlaybackMedia(
            title = "Fallback Clip",
            subtitle = "YouTube • Browser Stream",
            url = "https://m.youtube.com/watch?v=CEbB9kdu8ng",
            mimeType = "text/html",
            isAudioOnly = false,
            sourcePageUrl = "https://m.youtube.com/watch?v=CEbB9kdu8ng",
            preferWebFallback = true
        )
        assertTrue(fallbackPlayback.preferWebFallback)
    }

    @Test
    fun `chromium stream bridge parses clen length query parameter cleanly`() {
        val videoUrl = "https://rr4---sn-test.googlevideo.com/videoplayback?expire=9999&clen=48291044&itag=137"
        val audioUrl = "https://rr4---sn-test.googlevideo.com/videoplayback?expire=9999&clen=4102900&itag=140"
        val vClen = com.example.download.ChromiumStreamBridge.extractClenFromUrl(videoUrl)
        val aClen = com.example.download.ChromiumStreamBridge.extractClenFromUrl(audioUrl)
        assertEquals(48_291_044L, vClen)
        assertEquals(4_102_900L, aClen)
        assertEquals(52_393_944L, vClen + aClen)
        assertEquals(-1L, com.example.download.ChromiumStreamBridge.extractClenFromUrl("https://cdn.example.com/clip.mp4"))
    }

    @Test
    fun `ump sabr urls and non media content types are rejected across sniffer and prober`() {
        val umpEncoded = "https://rr4---sn-2uja.googlevideo.com/videoplayback?expire=9999&mime=application%2Fvnd.yt-ump&itag=137"
        val sabrPath = "https://rr4---sn-2uja.googlevideo.com/sabr?sabr=1&c=MWEB"
        val headerlessPlayback = "https://rr4---sn-2uja.googlevideo.com/videoplayback?expire=9999&c=MWEB"
        val realTrack = "https://rr4---sn-2uja.googlevideo.com/videoplayback?expire=9999&itag=137&mime=video%2Fmp4&clen=48291044"

        assertTrue(SnifferUrlMatcher.isSabrOrUmpMime("application/vnd.yt-ump"))
        assertTrue(SnifferUrlMatcher.isSabrOrUmpEnvelopeUrl(umpEncoded))
        assertTrue(SnifferUrlMatcher.isSabrOrUmpEnvelopeUrl(sabrPath))
        assertTrue(SnifferUrlMatcher.isSabrOrUmpEnvelopeUrl(headerlessPlayback))
        assertFalse(SnifferUrlMatcher.isSabrOrUmpEnvelopeUrl(realTrack))

        assertFalse(SnifferUrlMatcher.isMediaCandidate(umpEncoded))
        assertFalse(SnifferUrlMatcher.isMediaCandidate(sabrPath))
        assertFalse(SnifferUrlMatcher.isMediaCandidate(headerlessPlayback))
        assertTrue(SnifferUrlMatcher.isMediaCandidate(realTrack))

        assertTrue(SnifferUrlMatcher.shouldIgnoreInterceptedRequest("GET", umpEncoded))
        assertTrue(SnifferUrlMatcher.shouldIgnoreInterceptedRequest("GET", sabrPath))
        assertFalse(SnifferUrlMatcher.shouldIgnoreInterceptedRequest("GET", realTrack))

        assertEquals(1024L, com.example.download.DownloadProber.MIN_VALID_MEDIA_BYTES)
        assertTrue(com.example.download.DownloadProber.isNonMediaContentType("application/vnd.yt-ump"))
        assertTrue(com.example.download.DownloadProber.isNonMediaContentType("text/html; charset=utf-8"))
        assertTrue(com.example.download.DownloadProber.isNonMediaContentType("application/json"))
        assertTrue(com.example.download.DownloadProber.isNonMediaContentType("application/x-protobuf"))
        assertFalse(com.example.download.DownloadProber.isNonMediaContentType("video/mp4"))
        assertFalse(com.example.download.DownloadProber.isNonMediaContentType("audio/mp4"))
        assertFalse(com.example.download.DownloadProber.isNonMediaContentType("application/vnd.apple.mpegurl", expectPlaylist = true))
    }

    @Test
    fun `media link resolver drops vnd yt ump streams and avoids auto stream track label`() =
        kotlinx.coroutines.runBlocking {
            val resolver = com.example.data.feed.MediaLinkResolver(
                openMediaRepo = com.example.data.feed.OpenMediaFeedRepository()
            )
            val streams = listOf(
                com.example.browser.DetectedStream(
                    mediaUrl = "https://rr4---sn-test.googlevideo.com/videoplayback?itag=18&mime=application%2Fvnd.yt-ump",
                    pageUrl = "https://m.youtube.com/watch?v=aqz-KE-bpKQ",
                    pageTitle = "Test Video",
                    mimeType = "application/vnd.yt-ump",
                    qualityLabel = "Stream"
                ),
                com.example.browser.DetectedStream(
                    mediaUrl = "https://cdn.example.com/fallback_stream.mp4",
                    pageUrl = "https://example.com/watch",
                    pageTitle = "Example Video",
                    mimeType = "video/mp4",
                    qualityLabel = "Stream"
                )
            )
            val result = resolver.expandSniffedStreams(
                pageTitle = "Example Video",
                pageUrl = "https://example.com/watch",
                streams = streams,
                hasBlobPlayerOnPage = false,
                baseHeaders = emptyMap(),
                allowDirectPageFallback = false,
                isBrowserContext = true
            )
            assertTrue(result.variants.none { it.videoUrl.contains("vnd.yt-ump") })
            assertTrue(result.variants.none { it.label == "Auto Stream Video Track" })
            assertTrue(result.variants.any { it.videoUrl == "https://cdn.example.com/fallback_stream.mp4" })
        }
}

