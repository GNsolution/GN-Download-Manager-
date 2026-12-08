package com.example.data.feed

import com.example.browser.CapturedPageResult
import com.example.browser.DetectedStream
import com.example.browser.SnifferUrlMatcher
import com.example.download.DownloadProber
import com.example.media.ManifestParser
import com.example.media.ResolvedMediaVariant
import com.example.media.StreamKind
import com.example.security.UrlSecurityValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder

data class ResolvedLinkResult(
    val title: String,
    val sourceDomain: String,
    val pageUrl: String,
    val thumbnailUrl: String? = null,
    val variants: List<ResolvedMediaVariant> = emptyList(),
    val isProtectedBlobSite: Boolean = false,
    val noticeMessage: String? = null
)

class MediaLinkResolver(
    private val openMediaRepo: OpenMediaFeedRepository,
    private val prober: DownloadProber = DownloadProber(),
    private val client: OkHttpClient = DownloadProber.defaultOkHttpClient(),
    private val backgroundCapture: (suspend (String) -> CapturedPageResult?)? = null
) {
    private val youtubeExtractor = YouTubePublicStreamExtractor(client, prober)

    suspend fun resolveUrl(
        rawUrl: String,
        headers: Map<String, String> = emptyMap(),
        allowBackgroundCapture: Boolean = true
    ): ResolvedLinkResult = withContext(Dispatchers.IO) {
        val url = normalizeUrl(rawUrl)
        val domain = extractDomain(url)

        if (!UrlSecurityValidator.isSafeExternalHttpUrlSyntaxOnly(url)) {
            return@withContext ResolvedLinkResult(
                title = "Unsupported URL",
                sourceDomain = domain,
                pageUrl = url,
                noticeMessage = "Only public HTTP and HTTPS links are supported."
            )
        }

        // 1. YouTube: multi-client public extractor -> automatic background WebView capture -> open-access fallback
        if (isYouTubeDomain(domain)) {
            val ytExtracted = runCatching { youtubeExtractor.extractPublicStreams(url) }.getOrNull()
            if (ytExtracted != null && ytExtracted.variants.isNotEmpty()) {
                return@withContext ResolvedLinkResult(
                    title = ytExtracted.title,
                    sourceDomain = "youtube.com",
                    pageUrl = url,
                    thumbnailUrl = ytExtracted.thumbnailUrl,
                    variants = ytExtracted.variants.map { it.copy(sourcePageUrl = url) },
                    isProtectedBlobSite = false,
                    noticeMessage = null
                )
            }

            val videoId = YouTubePublicStreamExtractor.extractYouTubeVideoId(url)
            if (allowBackgroundCapture && backgroundCapture != null && !videoId.isNullOrBlank()) {
                val captureUrl = "https://m.youtube.com/watch?v=$videoId&app=m&has_verified=1"
                val captured = runCatching { backgroundCapture.invoke(captureUrl) }.getOrNull()
                if (captured != null && captured.streams.isNotEmpty()) {
                    val expandedFromCapture = expandSniffedStreams(
                        pageTitle = captured.pageTitle.ifBlank { ytExtracted?.title.orEmpty() },
                        pageUrl = url,
                        streams = captured.streams,
                        hasBlobPlayerOnPage = captured.hasBlobPlayer,
                        baseHeaders = captured.baseHeaders,
                        allowDirectPageFallback = false,
                        isBrowserContext = false
                    )
                    if (expandedFromCapture.variants.isNotEmpty()) {
                        return@withContext expandedFromCapture.copy(
                            title = expandedFromCapture.title
                                .removeSuffix(" - YouTube")
                                .ifBlank { ytExtracted?.title ?: "YouTube Video" },
                            sourceDomain = "youtube.com",
                            thumbnailUrl = captured.thumbnailUrl ?: ytExtracted?.thumbnailUrl
                                ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
                            isProtectedBlobSite = false,
                            noticeMessage = null
                        )
                    }
                }
            }

            val oembed = fetchYouTubeOEmbedInfo(url)
            val cleanTitle = ytExtracted?.title?.takeIf { it.isNotBlank() && it != "YouTube Video" }
                ?: oembed?.title?.ifBlank { null }
                ?: "YouTube Video"
            val queryTerms = cleanTitle
                .replace(Regex("\\([^)]*\\)|\\[[^\\]]*\\]"), " ")
                .replace(Regex("[^A-Za-z0-9\\s]"), " ")
                .trim()
                .split(Regex("\\s+"))
                .filter { it.length >= 3 }
                .take(4)
                .joinToString(" ")

            val openMatches = if (queryTerms.isNotBlank()) {
                runCatching {
                    val items = openMediaRepo.fetchFeed(
                        category = DiscoverCategory.FOR_YOU,
                        searchQuery = queryTerms,
                        page = 1
                    ).filter { it.youtubeVideoId == null }.take(3)
                    items.flatMap { matchItem ->
                        runCatching {
                            val opts = openMediaRepo.resolveDownloadOptions(matchItem).take(3)
                            val hdrs = if (matchItem.archiveIdentifier != null) {
                                mapOf("Referer" to "https://archive.org/details/${matchItem.archiveIdentifier}")
                            } else emptyMap()
                            opts.map { opt ->
                                opt.toVariant(hdrs, url).copy(
                                    label = "${opt.label} • ${matchItem.title.take(26)}",
                                    formatTag = "OPEN MATCH • ${opt.formatTag}"
                                )
                            }
                        }.getOrDefault(emptyList())
                    }
                }.getOrDefault(emptyList())
            } else emptyList()

            val baseReason = ytExtracted?.statusReason?.let { " ($it)" }.orEmpty()
            return@withContext ResolvedLinkResult(
                title = cleanTitle,
                sourceDomain = "youtube.com",
                pageUrl = url,
                thumbnailUrl = ytExtracted?.thumbnailUrl ?: oembed?.thumbnailUrl,
                variants = openMatches.distinctBy { it.videoUrl },
                isProtectedBlobSite = true,
                noticeMessage = if (openMatches.isNotEmpty()) {
                    "Direct guest stream requires interactive playback$baseReason. Watch Free / open IDM Browser to capture on playback, or download matched open-access MP4/MP3 options below:"
                } else {
                    "Guest stream could not be captured automatically$baseReason. Tap IDM Browser or Watch Free to play once and capture MP4/MP3 automatically."
                }
            )
        }

        // 2. Internet Archive detail / embed URL
        extractArchiveIdentifier(url)?.let { archiveId ->
            val options = runCatching {
                openMediaRepo.resolveDownloadOptions(
                    DiscoverMediaItem(
                        id = "ia_$archiveId",
                        title = archiveId,
                        creator = "Internet Archive",
                        thumbnailUrl = "https://archive.org/services/img/$archiveId",
                        durationLabel = "MULTI-RES",
                        viewsLabel = "Archive",
                        mediaTypeLabel = "MP4 / MP3",
                        isAudioOnly = false,
                        archiveIdentifier = archiveId,
                        sourcePageUrl = "https://archive.org/details/$archiveId"
                    )
                )
            }.getOrDefault(emptyList())

            if (options.isNotEmpty()) {
                val archiveHeaders = mapOf(
                    "Referer" to "https://archive.org/details/$archiveId",
                    "Origin" to "https://archive.org"
                ) + headers
                return@withContext ResolvedLinkResult(
                    title = archiveId.replace('_', ' ').replace('-', ' '),
                    sourceDomain = "archive.org",
                    pageUrl = "https://archive.org/details/$archiveId",
                    thumbnailUrl = "https://archive.org/services/img/$archiveId",
                    variants = options.map { it.toVariant(archiveHeaders, url) }
                )
            }
        }

        // 3. Wikimedia Commons File page
        if (domain.contains("wikimedia.org") && url.contains("File:", ignoreCase = true)) {
            resolveWikimediaFilePage(url, headers)?.let { return@withContext it }
        }

        // 4. Dailymotion public video page
        if (domain.contains("dailymotion.com") || domain == "dai.ly") {
            resolveDailymotionPublicUrl(url, headers)?.let { return@withContext it }
        }

        // 5. Vimeo public player config
        if (domain.contains("vimeo.com")) {
            resolveVimeoPublicUrl(url, headers)?.let { return@withContext it }
        }

        // 6. Reddit / v.redd.it JSON + DASH/HLS + auto audio pairing
        if (domain.contains("reddit.com") || domain == "v.redd.it" || domain == "redd.it") {
            resolveRedditPublicUrl(url, headers)?.let { return@withContext it }
        }

        // 7. X / Twitter syndication public video variants
        if (domain == "x.com" || domain.endsWith(".x.com") ||
            domain == "twitter.com" || domain.endsWith(".twitter.com") ||
            domain.contains("fxtwitter.com") || domain.contains("vxtwitter.com")
        ) {
            resolveTwitterPublicUrl(url, headers)?.let { return@withContext it }
        }

        // 8. TikTok public hydration JSON
        if (domain.contains("tiktok.com")) {
            resolveTikTokPublicUrl(url, headers)?.let { return@withContext it }
        }

        // 9. Instagram public reel/post HTML & embed scanner
        if (domain.contains("instagram.com") || domain == "instagr.am") {
            resolveInstagramPublicUrl(url, headers)?.let { return@withContext it }
        }

        // 10. Facebook / fb.watch public video URLs
        if (domain.contains("facebook.com") || domain == "fb.watch" || domain == "fb.com") {
            resolveFacebookPublicUrl(url, headers)?.let { return@withContext it }
        }

        // 11. Direct HLS (.m3u8) or DASH (.mpd) manifest URL
        val lower = url.lowercase()
        if (lower.contains(".m3u8") || lower.contains("mpegurl")) {
            val hlsVariants = expandHlsPlaylist(url, "HLS Stream", headers, pageUrl = url)
            if (hlsVariants.isNotEmpty()) {
                return@withContext ResolvedLinkResult(
                    title = url.substringAfterLast('/').substringBefore('?').ifBlank { "HLS Stream" },
                    sourceDomain = domain,
                    pageUrl = url,
                    variants = hlsVariants
                )
            }
        }
        if (lower.contains(".mpd") || lower.contains("dash+xml")) {
            val dashVariants = expandDashPlaylist(url, headers, pageUrl = url)
            if (dashVariants.isNotEmpty()) {
                return@withContext ResolvedLinkResult(
                    title = url.substringAfterLast('/').substringBefore('?').ifBlank { "DASH Stream" },
                    sourceDomain = domain,
                    pageUrl = url,
                    variants = dashVariants
                )
            }
        }

        // 12. Probe URL headers: could be direct video/audio file OR HTML page OR manifest Content-Type
        val probe = prober.probe(url, headers)
        val probeMime = probe.mimeType.lowercase()

        if (probe.error == null && (probeMime.contains("mpegurl") || probe.finalUrl.lowercase().contains(".m3u8"))) {
            val hlsVariants = expandHlsPlaylist(probe.finalUrl, probe.fileName, headers, pageUrl = url)
            if (hlsVariants.isNotEmpty()) {
                return@withContext ResolvedLinkResult(
                    title = probe.fileName.substringBeforeLast('.'),
                    sourceDomain = domain,
                    pageUrl = url,
                    variants = hlsVariants
                )
            }
        }

        if (probe.error == null && (probeMime.contains("dash+xml") || probe.finalUrl.lowercase().contains(".mpd"))) {
            val dashVariants = expandDashPlaylist(probe.finalUrl, headers, pageUrl = url)
            if (dashVariants.isNotEmpty()) {
                return@withContext ResolvedLinkResult(
                    title = probe.fileName.substringBeforeLast('.'),
                    sourceDomain = domain,
                    pageUrl = url,
                    variants = dashVariants
                )
            }
        }

        if (probe.error == null && (probeMime.startsWith("video/") || probeMime.startsWith("audio/"))) {
            val variant = ResolvedMediaVariant(
                id = "direct_${probe.finalUrl.hashCode()}",
                label = if (probeMime.startsWith("audio/")) {
                    "Direct Audio (${probe.mimeType.substringAfter('/').uppercase()})"
                } else {
                    "${SnifferUrlMatcher.inferQualityLabel(probe.finalUrl, probe.mimeType)} (${probe.fileName.substringAfterLast('.', "mp4").uppercase()})"
                },
                formatTag = probe.mimeType.uppercase(),
                videoUrl = probe.finalUrl,
                mimeType = probe.mimeType,
                streamKind = StreamKind.PROGRESSIVE,
                height = SnifferUrlMatcher.inferHeight(probe.finalUrl),
                sizeBytes = probe.totalBytes,
                isAudioOnly = probeMime.startsWith("audio/"),
                headers = headers,
                sourcePageUrl = url
            )
            return@withContext ResolvedLinkResult(
                title = probe.fileName,
                sourceDomain = domain,
                pageUrl = url,
                variants = listOf(variant)
            )
        }

        // 13. HTML / Open-Graph / JSON-LD / embedded <video> scanner
        if (probeMime.contains("html") || probeMime.contains("xhtml") || probeMime.isBlank() || probe.error != null) {
            val htmlResult = resolvePublicHtmlPage(url, domain, headers)
            if (htmlResult.variants.isNotEmpty()) {
                return@withContext htmlResult
            }
        }

        // 14. Background WebView capture fallback for JS-rendered / SPA platforms (TikTok, IG, X, custom players)
        if (allowBackgroundCapture && backgroundCapture != null) {
            val captured = runCatching { backgroundCapture.invoke(url) }.getOrNull()
            if (captured != null && captured.streams.isNotEmpty()) {
                val expanded = expandSniffedStreams(
                    pageTitle = captured.pageTitle,
                    pageUrl = url,
                    streams = captured.streams,
                    hasBlobPlayerOnPage = captured.hasBlobPlayer,
                    baseHeaders = captured.baseHeaders,
                    allowDirectPageFallback = false
                )
                if (expanded.variants.isNotEmpty()) {
                    return@withContext expanded.copy(
                        thumbnailUrl = captured.thumbnailUrl ?: expanded.thumbnailUrl,
                        isProtectedBlobSite = false,
                        noticeMessage = null
                    )
                }
            }
        }

        // 15. Generic downloadable binary fallback if probe succeeded and is not an HTML web page
        if (probe.error == null && !probeMime.contains("html")) {
            return@withContext ResolvedLinkResult(
                title = probe.fileName,
                sourceDomain = domain,
                pageUrl = url,
                variants = listOf(
                    ResolvedMediaVariant(
                        id = "file_${probe.finalUrl.hashCode()}",
                        label = "Direct File (${probe.fileName.substringAfterLast('.', "BIN").uppercase()})",
                        formatTag = probe.mimeType,
                        videoUrl = probe.finalUrl,
                        mimeType = probe.mimeType,
                        streamKind = StreamKind.PROGRESSIVE,
                        sizeBytes = probe.totalBytes,
                        isAudioOnly = false,
                        headers = headers,
                        sourcePageUrl = url
                    )
                )
            )
        }

        ResolvedLinkResult(
            title = domain.ifBlank { "Web Link" },
            sourceDomain = domain,
            pageUrl = url,
            noticeMessage = probe.error?.let {
                "$it. Open this page in IDM Browser Mode to capture live video streams as it plays."
            } ?: "No direct video link found automatically. Open this page in IDM Browser Mode and play the video to capture streams."
        )
    }

    suspend fun expandSniffedStreams(
        pageTitle: String,
        pageUrl: String,
        streams: List<DetectedStream>,
        hasBlobPlayerOnPage: Boolean,
        baseHeaders: Map<String, String>,
        allowDirectPageFallback: Boolean = true,
        isBrowserContext: Boolean = false
    ): ResolvedLinkResult = withContext(Dispatchers.IO) {
        val domain = extractDomain(pageUrl)
        val expanded = mutableListOf<ResolvedMediaVariant>()
        var blocked403Count = 0

        val dedupedStreams = streams
            .filterNot {
                SnifferUrlMatcher.isSabrOrUmpEnvelopeUrl(it.mediaUrl) ||
                    SnifferUrlMatcher.isSabrOrUmpMime(it.mimeType)
            }
            .distinctBy { SnifferUrlMatcher.canonicalMediaKey(it.mediaUrl) }
        val nonUmpStreams = dedupedStreams.filterNot { SnifferUrlMatcher.isSignedUmpLockedUrl(it.mediaUrl) }
        val uniqueStreams = if (nonUmpStreams.isNotEmpty()) nonUmpStreams else dedupedStreams

        val adaptiveVideos = mutableListOf<ProbedSniffedTrack>()
        val adaptiveAudios = mutableListOf<ProbedSniffedTrack>()

        val directProbeTargets = mutableListOf<Pair<DetectedStream, String>>()

        for (stream in uniqueStreams) {
            val cleanUrl = SnifferUrlMatcher.stripEphemeralRangeParams(stream.mediaUrl)
            val lower = cleanUrl.lowercase()
            val mime = stream.mimeType.lowercase()
            val effectiveHeaders = buildSafeHeadersForStream(cleanUrl, baseHeaders, stream.requestHeaders)

            when {
                lower.contains(".m3u8") || mime.contains("mpegurl") -> {
                    val hlsVariants = expandHlsPlaylist(cleanUrl, pageTitle, effectiveHeaders, pageUrl = pageUrl)
                    if (hlsVariants.isNotEmpty()) {
                        expanded += hlsVariants
                    } else {
                        val probed = runCatching { prober.probe(cleanUrl, effectiveHeaders) }.getOrNull()
                        if (probed?.statusCode == 403 || probed?.statusCode == 401) {
                            blocked403Count++
                        } else {
                            expanded += stream.copy(mediaUrl = cleanUrl)
                                .toFallbackVariant(effectiveHeaders, StreamKind.HLS, pageUrl = pageUrl)
                        }
                    }
                }
                lower.contains(".mpd") || mime.contains("dash+xml") -> {
                    val dashVariants = expandDashPlaylist(cleanUrl, effectiveHeaders, pageUrl = pageUrl)
                    if (dashVariants.isNotEmpty()) {
                        expanded += dashVariants
                    } else {
                        val probed = runCatching { prober.probe(cleanUrl, effectiveHeaders) }.getOrNull()
                        if (probed?.statusCode == 403 || probed?.statusCode == 401) {
                            blocked403Count++
                        } else {
                            expanded += stream.copy(mediaUrl = cleanUrl)
                                .toFallbackVariant(effectiveHeaders, StreamKind.DASH_MUXED, pageUrl = pageUrl)
                        }
                    }
                }
                else -> {
                    directProbeTargets += stream to cleanUrl
                }
            }
        }

        // Probe direct/adaptive tracks in parallel for fast responsiveness
        val probedTracks = coroutineScope {
            directProbeTargets.take(18).map { (stream, cleanUrl) ->
                async {
                    val effectiveHeaders = buildSafeHeadersForStream(cleanUrl, baseHeaders, stream.requestHeaders)
                    var usedHeaders = effectiveHeaders
                    var probed = runCatching { prober.probe(cleanUrl, effectiveHeaders) }.getOrNull()
                    if (probed == null || probed.statusCode == 403 || probed.statusCode == 401) {
                        val bareHeaders = effectiveHeaders.filterKeys { k ->
                            !k.equals("Origin", true) &&
                                !k.equals("Referer", true) &&
                                !k.equals("Cookie", true)
                        }
                        if (bareHeaders != effectiveHeaders) {
                            val retry = runCatching { prober.probe(cleanUrl, bareHeaders) }.getOrNull()
                            if (retry != null && retry.error == null && retry.statusCode < 400) {
                                probed = retry
                                usedHeaders = bareHeaders
                            }
                        }
                    }
                    if (probed?.statusCode == 403 || probed?.statusCode == 401) {
                        val hasValidItagOrMediaMime = SnifferUrlMatcher.extractItag(cleanUrl) != null ||
                            stream.mimeType.startsWith("video/", true) ||
                            stream.mimeType.startsWith("audio/", true)
                        if (isBrowserContext && hasValidItagOrMediaMime && !SnifferUrlMatcher.isSabrOrUmpEnvelopeUrl(cleanUrl)) {
                            val height = maxOf(
                                SnifferUrlMatcher.inferHeight(cleanUrl),
                                extractHeightFromLabel(stream.qualityLabel)
                            )
                            val inferredMime = stream.mimeType.takeIf {
                                it.startsWith("video/") || it.startsWith("audio/")
                            } ?: SnifferUrlMatcher.guessMime(cleanUrl)
                            val track = ProbedSniffedTrack(
                                stream = stream.copy(mediaUrl = cleanUrl, mimeType = inferredMime),
                                url = cleanUrl,
                                mimeType = inferredMime.lowercase(),
                                height = height,
                                sizeBytes = com.example.download.ChromiumStreamBridge.extractClenFromUrl(cleanUrl),
                                headers = usedHeaders
                            )
                            track to false
                        } else {
                            null to true
                        }
                    } else {
                        val finalUrl = probed?.finalUrl?.takeIf { it.isNotBlank() } ?: cleanUrl
                        val resolvedMime = probed?.mimeType?.takeIf {
                            it.startsWith("video/") || it.startsWith("audio/")
                        } ?: stream.mimeType
                        val size = probed?.totalBytes?.takeIf { it > 0L }
                            ?: com.example.download.ChromiumStreamBridge.extractClenFromUrl(finalUrl)
                        val height = maxOf(
                            SnifferUrlMatcher.inferHeight(finalUrl),
                            extractHeightFromLabel(stream.qualityLabel)
                        )
                        val cleanFinalHeaders = probed?.effectiveHeaders?.ifEmpty { usedHeaders } ?: usedHeaders
                        val track = ProbedSniffedTrack(
                            stream = stream.copy(mediaUrl = finalUrl, mimeType = resolvedMime),
                            url = finalUrl,
                            mimeType = resolvedMime.lowercase(),
                            height = height,
                            sizeBytes = size,
                            headers = cleanFinalHeaders
                        )
                        track to false
                    }
                }
            }.awaitAll()
        }

        for ((track, was403) in probedTracks) {
            if (was403) {
                blocked403Count++
                continue
            }
            if (track == null) continue

            val isAdaptiveAudio = SnifferUrlMatcher.isAdaptiveAudioTrack(track.url, track.mimeType)
            val isAdaptiveVideo = SnifferUrlMatcher.isAdaptiveYouTubeVideo(track.url) ||
                (track.url.lowercase().contains("dash_") && track.mimeType.startsWith("video/"))

            when {
                isAdaptiveAudio -> adaptiveAudios += track
                isAdaptiveVideo -> adaptiveVideos += track
                else -> {
                    val isAudio = track.mimeType.startsWith("audio/")
                    val ext = if (track.mimeType.contains("webm")) "WebM" else if (isAudio) "M4A" else "MP4"
                    val label = if (isAudio) {
                        "Audio ($ext)"
                    } else if (track.height > 0) {
                        "${ManifestParser.qualityTierLabel(track.height, 0L)} ($ext)"
                    } else {
                        "Standard Stream ($ext)"
                    }
                    expanded += ResolvedMediaVariant(
                        id = "sniff_${track.url.hashCode()}",
                        label = label,
                        formatTag = "${ext.uppercase()} • DIRECT",
                        videoUrl = track.url,
                        mimeType = track.mimeType,
                        streamKind = StreamKind.PROGRESSIVE,
                        height = if (isAudio) 0 else track.height,
                        sizeBytes = track.sizeBytes,
                        isAudioOnly = isAudio,
                        headers = track.headers,
                        sourcePageUrl = pageUrl
                    )
                }
            }
        }

        // Smart container-matched A/V pairing for sniffed adaptive streams (e.g., YouTube videoplayback / Reddit DASH)
        val mp4Audio = adaptiveAudios.filter { it.mimeType.contains("mp4") || it.mimeType.contains("m4a") }
            .maxByOrNull { it.sizeBytes }
        val webmAudio = adaptiveAudios.filter { it.mimeType.contains("webm") || it.mimeType.contains("opus") }
            .maxByOrNull { it.sizeBytes }
        val fallbackAudio = adaptiveAudios.maxByOrNull { it.sizeBytes }

        for (vid in adaptiveVideos.sortedByDescending { it.height }) {
            val isWebm = vid.mimeType.contains("webm")
            val matchingAudio = if (isWebm) (webmAudio ?: fallbackAudio) else (mp4Audio ?: fallbackAudio)
            val tier = if (vid.height > 0) ManifestParser.qualityTierLabel(vid.height, 0L) else "Standard"
            if (matchingAudio != null) {
                val combinedBytes = if (vid.sizeBytes > 0L && matchingAudio.sizeBytes > 0L) {
                    vid.sizeBytes + matchingAudio.sizeBytes
                } else -1L
                expanded += ResolvedMediaVariant(
                    id = "sniff_mux_${vid.url.hashCode()}",
                    label = if (isWebm) "$tier (WebM)" else "$tier (MP4)",
                    formatTag = if (isWebm) "WEBM+OPUS MUX" else "MP4+AAC MUX",
                    videoUrl = vid.url,
                    audioUrl = matchingAudio.url,
                    mimeType = if (isWebm) "video/webm" else "video/mp4",
                    streamKind = StreamKind.DASH_MUXED,
                    height = vid.height,
                    sizeBytes = combinedBytes,
                    isAudioOnly = false,
                    headers = vid.headers,
                    sourcePageUrl = pageUrl
                )
            } else {
                expanded += ResolvedMediaVariant(
                    id = "sniff_vid_${vid.url.hashCode()}",
                    label = "$tier Video (${if (isWebm) "WebM" else "MP4"})",
                    formatTag = if (isWebm) "WEBM VIDEO" else "MP4 VIDEO",
                    videoUrl = vid.url,
                    mimeType = vid.mimeType,
                    streamKind = StreamKind.PROGRESSIVE,
                    height = vid.height,
                    sizeBytes = vid.sizeBytes,
                    isAudioOnly = false,
                    headers = vid.headers,
                    sourcePageUrl = pageUrl
                )
            }
        }

        // Surface standalone Audio Only track from adaptive captures
        val bestStandaloneAudio = mp4Audio ?: webmAudio ?: fallbackAudio
        if (bestStandaloneAudio != null) {
            val ext = if (bestStandaloneAudio.mimeType.contains("webm")) "WebM" else "M4A"
            expanded += ResolvedMediaVariant(
                id = "sniff_aud_${bestStandaloneAudio.url.hashCode()}",
                label = "Audio Only ($ext)",
                formatTag = "${ext.uppercase()} AUDIO",
                videoUrl = bestStandaloneAudio.url,
                mimeType = bestStandaloneAudio.mimeType,
                streamKind = StreamKind.PROGRESSIVE,
                height = 0,
                sizeBytes = bestStandaloneAudio.sizeBytes,
                isAudioOnly = true,
                headers = bestStandaloneAudio.headers,
                sourcePageUrl = pageUrl
            )
        }

        // For YouTube or when sniffed tracks are incomplete (<2 video variants), also resolve full multi-quality options
        var resolvedTitleHint = pageTitle
        var resolvedThumbHint: String? = null
        val isYtWatchPage = isYouTubeDomain(domain) &&
            !YouTubePublicStreamExtractor.extractYouTubeVideoId(pageUrl).isNullOrBlank()
        val shouldAugmentFromPage = allowDirectPageFallback && pageUrl.startsWith("http") &&
            (expanded.isEmpty() || (isYtWatchPage && expanded.count { !it.isAudioOnly } < 2))

        if (shouldAugmentFromPage) {
            val directResolved = resolveUrl(pageUrl, baseHeaders, allowBackgroundCapture = false)
            if (directResolved.variants.isNotEmpty()) {
                if (expanded.isEmpty()) {
                    return@withContext directResolved
                }
                resolvedTitleHint = directResolved.title.takeIf {
                    it.isNotBlank() && it != "YouTube Video"
                } ?: pageTitle
                resolvedThumbHint = directResolved.thumbnailUrl
                val merged = (directResolved.variants + expanded)
                    .distinctBy { v -> v.isAudioOnly to v.height to SnifferUrlMatcher.canonicalMediaKey(v.videoUrl) }
                    .distinctBy { it.label }
                expanded.clear()
                expanded.addAll(merged)
            } else if (expanded.isEmpty()) {
                if (isBrowserContext) {
                    return@withContext directResolved.copy(
                        title = pageTitle.ifBlank { directResolved.title },
                        isProtectedBlobSite = true,
                        noticeMessage = "No downloadable stream captured yet. Tap Play to Capture while playing the video, or tap Reload Clean Mode to load Safari HLS streams."
                    )
                }
                if (directResolved.isProtectedBlobSite) {
                    return@withContext directResolved
                }
            }
        }

        val sorted = expanded
            .distinctBy { it.label to it.videoUrl }
            .sortedWith(
                compareByDescending<ResolvedMediaVariant> { !it.isAudioOnly }
                    .thenByDescending { it.height }
                    .thenByDescending { it.bandwidthBps }
            )

        val protectedOrBlocked = sorted.isEmpty() && (hasBlobPlayerOnPage || blocked403Count > 0)
        val notice = when {
            sorted.isNotEmpty() -> null
            isBrowserContext && blocked403Count > 0 ->
                "Player streams are session-locked (HTTP 403). Tap Reload Clean Mode for Safari HLS playback, or tap Play to Capture."
            isBrowserContext ->
                "No streams captured yet. Tap Play to Capture while the video plays, or tap Reload Clean Mode."
            blocked403Count > 0 ->
                "The page player uses session-locked MSE/DRM streams (HTTP 403 on external fetch). Try playing the video first or search Discover for open-access equivalents."
            hasBlobPlayerOnPage ->
                "This page uses segmented blob/MSE playback. Play the video briefly on the page and tap Rescan, or switch to another video."
            else ->
                "No streams captured yet. Play the video on the page first, then tap Rescan."
        }

        ResolvedLinkResult(
            title = resolvedTitleHint.ifBlank { domain.ifBlank { "Sniffed Media" } },
            sourceDomain = domain,
            pageUrl = pageUrl,
            thumbnailUrl = resolvedThumbHint,
            variants = sorted,
            isProtectedBlobSite = protectedOrBlocked,
            noticeMessage = notice
        )
    }

    private fun buildSafeHeadersForStream(
        streamUrl: String,
        baseHeaders: Map<String, String>,
        streamHeaders: Map<String, String>
    ): Map<String, String> {
        val merged = baseHeaders + streamHeaders
        val lower = streamUrl.lowercase()
        // For googlevideo.com and signed CDN URLs, strip Referer/Origin/Cookie unless explicitly needed on non-googlevideo hosts
        return if (lower.contains("googlevideo.com") || DownloadProber.isSignedCdnUrl(streamUrl)) {
            DownloadProber.sanitizeCdnHeaders(streamUrl, merged, stripCookies = lower.contains("googlevideo.com"))
        } else {
            merged
        }
    }

    private fun expandHlsPlaylist(
        url: String,
        titleHint: String,
        headers: Map<String, String>,
        pageUrl: String = url
    ): List<ResolvedMediaVariant> {
        val body = fetchText(url, headers) ?: return emptyList()
        if (ManifestParser.isHlsMasterPlaylist(body)) {
            return ManifestParser.parseHlsMasterPlaylist(url, body, headers)
                .map { it.copy(sourcePageUrl = pageUrl) }
        }
        if (ManifestParser.isHlsMediaPlaylist(body)) {
            val media = ManifestParser.parseHlsMediaPlaylist(url, body)
            if (media.hasUnsupportedDrm) return emptyList()
            val label = SnifferUrlMatcher.inferQualityLabel(url, "application/vnd.apple.mpegurl")
            return listOf(
                ResolvedMediaVariant(
                    id = "hls_single_${url.hashCode()}",
                    label = if (label == "HLS Stream") "Best Available (HLS -> MP4)" else "$label (HLS -> MP4)",
                    formatTag = "HLS • ${media.segments.size} segments",
                    videoUrl = url,
                    mimeType = "video/mp4",
                    streamKind = StreamKind.HLS,
                    height = extractHeightFromUrl(url),
                    isAudioOnly = false,
                    headers = headers,
                    sourcePageUrl = pageUrl
                ),
                ResolvedMediaVariant(
                    id = "hls_single_audio_${url.hashCode()}",
                    label = "Audio Only (Extract M4A)",
                    formatTag = "ON-DEVICE AAC EXTRACT",
                    videoUrl = url,
                    mimeType = "audio/mp4",
                    streamKind = StreamKind.HLS,
                    height = 0,
                    isAudioOnly = true,
                    headers = headers,
                    sourcePageUrl = pageUrl
                )
            )
        }
        return emptyList()
    }

    private fun expandDashPlaylist(
        url: String,
        headers: Map<String, String>,
        pageUrl: String = url
    ): List<ResolvedMediaVariant> {
        val xml = fetchText(url, headers) ?: return emptyList()
        return ManifestParser.parseDashManifest(url, xml, headers)
            .map { it.copy(sourcePageUrl = pageUrl) }
    }

    private fun resolveVimeoPublicUrl(
        url: String,
        headers: Map<String, String>
    ): ResolvedLinkResult? {
        val videoId = Regex("vimeo\\.com/(?:video/|channels/[^/]+/|groups/[^/]+/videos/)?(\\d+)", RegexOption.IGNORE_CASE)
            .find(url)?.groupValues?.getOrNull(1) ?: return null
        val configUrl = "https://player.vimeo.com/video/$videoId/config"
        val vmHeaders = mapOf(
            "Referer" to "https://vimeo.com/",
            "User-Agent" to DownloadProber.CHROME_DESKTOP_UA
        ) + headers
        val raw = fetchText(configUrl, vmHeaders) ?: return null
        return runCatching {
            val root = JSONObject(raw)
            val video = root.optJSONObject("video")
            val title = video?.optString("title")?.takeIf { it.isNotBlank() } ?: "Vimeo $videoId"
            val thumb = video?.optJSONObject("thumbs")?.let { t ->
                t.optString("1280").ifBlank { t.optString("640") }.ifBlank { t.optString("base") }
            }
            val files = root.optJSONObject("request")?.optJSONObject("files") ?: return@runCatching null
            val variants = mutableListOf<ResolvedMediaVariant>()

            val prog = files.optJSONArray("progressive")
            if (prog != null) {
                for (i in 0 until prog.length()) {
                    val item = prog.optJSONObject(i) ?: continue
                    val vUrl = item.optString("url").trim()
                    if (!vUrl.startsWith("http")) continue
                    val h = item.optInt("height", 0)
                    val q = item.optString("quality").ifBlank { ManifestParser.qualityTierLabel(h, 0L) }
                    variants += ResolvedMediaVariant(
                        id = "vimeo_${h}_$i",
                        label = "$q (MP4)",
                        formatTag = "VIMEO MP4",
                        videoUrl = vUrl,
                        mimeType = "video/mp4",
                        streamKind = StreamKind.PROGRESSIVE,
                        height = h,
                        headers = vmHeaders,
                        sourcePageUrl = url
                    )
                }
            }
            val hlsObj = files.optJSONObject("hls")
            val hlsCdns = hlsObj?.optJSONObject("cdns")
            if (hlsCdns != null) {
                val keys = hlsCdns.keys()
                if (keys.hasNext()) {
                    val firstCdn = hlsCdns.optJSONObject(keys.next())
                    val m3u8 = firstCdn?.optString("url")?.trim().orEmpty()
                    if (m3u8.startsWith("http")) {
                        variants += expandHlsPlaylist(m3u8, title, vmHeaders, pageUrl = url)
                    }
                }
            }
            if (variants.isEmpty()) null else ResolvedLinkResult(
                title = title,
                sourceDomain = "vimeo.com",
                pageUrl = url,
                thumbnailUrl = thumb?.takeIf { it.startsWith("http") },
                variants = variants.distinctBy { it.label to it.videoUrl }
                    .sortedWith(compareByDescending<ResolvedMediaVariant> { !it.isAudioOnly }.thenByDescending { it.height })
            )
        }.getOrNull()
    }

    private fun resolveRedditPublicUrl(
        url: String,
        headers: Map<String, String>
    ): ResolvedLinkResult? {
        val cleanBase = url.substringBefore('?').trimEnd('/')
        val jsonUrl = if (cleanBase.endsWith(".json")) cleanBase else "$cleanBase.json?raw_json=1"
        val rHeaders = mapOf(
            "User-Agent" to DownloadProber.CHROME_DESKTOP_UA,
            "Accept" to "application/json"
        ) + headers
        val raw = fetchText(jsonUrl, rHeaders) ?: return null
        return runCatching {
            val arr = org.json.JSONArray(raw)
            val postData = arr.optJSONObject(0)
                ?.optJSONObject("data")
                ?.optJSONArray("children")
                ?.optJSONObject(0)
                ?.optJSONObject("data") ?: return@runCatching null
            val title = postData.optString("title").ifBlank { "Reddit Video" }
            val thumb = postData.optString("thumbnail").takeIf { it.startsWith("http") }
            val redditVideo = postData.optJSONObject("secure_media")?.optJSONObject("reddit_video")
                ?: postData.optJSONObject("media")?.optJSONObject("reddit_video")
                ?: return@runCatching null

            val hlsUrl = redditVideo.optString("hls_url").trim()
            val dashUrl = redditVideo.optString("dash_url").trim()
            val fallbackUrl = redditVideo.optString("fallback_url").trim()
            val variants = mutableListOf<ResolvedMediaVariant>()

            if (hlsUrl.startsWith("http")) {
                variants += expandHlsPlaylist(hlsUrl, title, rHeaders, pageUrl = url)
            }
            if (variants.isEmpty() && dashUrl.startsWith("http")) {
                variants += expandDashPlaylist(dashUrl, rHeaders, pageUrl = url)
            }
            if (variants.isEmpty() && fallbackUrl.startsWith("http")) {
                val baseDir = fallbackUrl.substringBeforeLast('/')
                val audioCandidates = listOf(
                    "$baseDir/DASH_AUDIO_128.mp4",
                    "$baseDir/DASH_AUDIO_64.mp4",
                    "$baseDir/DASH_audio.mp4"
                )
                val workingAudio = audioCandidates.firstOrNull { cand ->
                    val respCode = runCatching {
                        client.newCall(Request.Builder().url(cand).head().build()).execute().use { it.code }
                    }.getOrDefault(404)
                    respCode in 200..299
                }
                val h = redditVideo.optInt("height", 720)
                variants += ResolvedMediaVariant(
                    id = "reddit_${fallbackUrl.hashCode()}",
                    label = "${ManifestParser.qualityTierLabel(h, 0L)} (MP4)",
                    formatTag = if (workingAudio != null) "REDDIT A/V MUX" else "REDDIT MP4",
                    videoUrl = fallbackUrl,
                    audioUrl = workingAudio,
                    mimeType = "video/mp4",
                    streamKind = if (workingAudio != null) StreamKind.DASH_MUXED else StreamKind.PROGRESSIVE,
                    height = h,
                    headers = rHeaders,
                    sourcePageUrl = url
                )
                if (workingAudio != null) {
                    variants += ResolvedMediaVariant(
                        id = "reddit_audio_${workingAudio.hashCode()}",
                        label = "Audio Only (M4A)",
                        formatTag = "REDDIT AUDIO",
                        videoUrl = workingAudio,
                        mimeType = "audio/mp4",
                        streamKind = StreamKind.PROGRESSIVE,
                        isAudioOnly = true,
                        headers = rHeaders,
                        sourcePageUrl = url
                    )
                }
            }
            if (variants.isEmpty()) null else ResolvedLinkResult(
                title = title,
                sourceDomain = "reddit.com",
                pageUrl = url,
                thumbnailUrl = thumb,
                variants = variants.distinctBy { it.label to it.videoUrl }
            )
        }.getOrNull()
    }

    private fun resolveTwitterPublicUrl(
        url: String,
        headers: Map<String, String>
    ): ResolvedLinkResult? {
        val tweetId = Regex("/status(?:es)?/(\\d+)", RegexOption.IGNORE_CASE)
            .find(url)?.groupValues?.getOrNull(1) ?: return null
        val apiUrl = "https://cdn.syndication.twimg.com/tweet-result?id=$tweetId&token=a"
        val tHeaders = mapOf(
            "User-Agent" to DownloadProber.CHROME_DESKTOP_UA,
            "Referer" to "https://platform.twitter.com/"
        ) + headers
        val raw = fetchText(apiUrl, tHeaders) ?: return null
        return runCatching {
            val root = JSONObject(raw)
            val textTitle = root.optString("text").replace(Regex("https?://\\S+"), "").trim()
                .takeIf { it.isNotBlank() }?.take(60) ?: "X Post $tweetId"
            val mediaDetails = root.optJSONArray("mediaDetails") ?: return@runCatching null
            val variants = mutableListOf<ResolvedMediaVariant>()
            var thumb: String? = null
            for (i in 0 until mediaDetails.length()) {
                val md = mediaDetails.optJSONObject(i) ?: continue
                if (thumb == null) {
                    thumb = md.optString("media_url_https").takeIf { it.startsWith("http") }
                }
                val vVars = md.optJSONObject("video_info")?.optJSONArray("variants") ?: continue
                for (j in 0 until vVars.length()) {
                    val v = vVars.optJSONObject(j) ?: continue
                    val vUrl = v.optString("url").trim()
                    val ct = v.optString("content_type").lowercase()
                    val bw = v.optLong("bitrate", 0L)
                    if (!vUrl.startsWith("http")) continue
                    if (ct.contains("mpegurl") || vUrl.contains(".m3u8")) {
                        variants += expandHlsPlaylist(vUrl, textTitle, tHeaders, pageUrl = url)
                    } else if (ct.contains("mp4")) {
                        val h = extractHeightFromUrl(vUrl).takeIf { it > 0 } ?: when {
                            bw >= 2_000_000L -> 720
                            bw >= 800_000L -> 480
                            else -> 360
                        }
                        variants += ResolvedMediaVariant(
                            id = "tw_${i}_$j",
                            label = "${ManifestParser.qualityTierLabel(h, bw)} (MP4)",
                            formatTag = "X/TWITTER MP4",
                            videoUrl = vUrl,
                            mimeType = "video/mp4",
                            streamKind = StreamKind.PROGRESSIVE,
                            height = h,
                            bandwidthBps = bw,
                            headers = tHeaders,
                            sourcePageUrl = url
                        )
                    }
                }
            }
            if (variants.isEmpty()) null else ResolvedLinkResult(
                title = textTitle,
                sourceDomain = "x.com",
                pageUrl = url,
                thumbnailUrl = thumb,
                variants = variants.distinctBy { it.label to it.videoUrl }
                    .sortedWith(compareByDescending<ResolvedMediaVariant> { !it.isAudioOnly }.thenByDescending { it.height }.thenByDescending { it.bandwidthBps })
            )
        }.getOrNull()
    }

    private fun resolveTikTokPublicUrl(
        url: String,
        headers: Map<String, String>
    ): ResolvedLinkResult? {
        val ttHeaders = mapOf(
            "User-Agent" to DownloadProber.CHROME_DESKTOP_UA,
            "Referer" to "https://www.tiktok.com/",
            "Accept-Language" to "en-US,en;q=0.9"
        ) + headers
        val html = fetchText(url, ttHeaders) ?: return null
        val candidates = extractEmbeddedMediaCandidates(html)
        if (candidates.isEmpty()) return null
        val variants = candidates.mapNotNull { (mediaUrl, hintHeight) ->
            if (!mediaUrl.startsWith("http")) return@mapNotNull null
            val mime = SnifferUrlMatcher.guessMime(mediaUrl)
            val h = maxOf(hintHeight, extractHeightFromUrl(mediaUrl))
            ResolvedMediaVariant(
                id = "tt_${mediaUrl.hashCode()}",
                label = "${ManifestParser.qualityTierLabel(h, 0L)} (MP4)",
                formatTag = "TIKTOK MP4",
                videoUrl = mediaUrl,
                mimeType = if (mime.startsWith("audio/")) mime else "video/mp4",
                streamKind = if (mediaUrl.contains(".m3u8")) StreamKind.HLS else StreamKind.PROGRESSIVE,
                height = h,
                isAudioOnly = mime.startsWith("audio/"),
                headers = ttHeaders,
                sourcePageUrl = url
            )
        }
        return if (variants.isEmpty()) null else ResolvedLinkResult(
            title = "TikTok Video",
            sourceDomain = "tiktok.com",
            pageUrl = url,
            variants = variants.distinctBy { it.videoUrl }
        )
    }

    private fun resolveInstagramPublicUrl(
        url: String,
        headers: Map<String, String>
    ): ResolvedLinkResult? {
        val igHeaders = mapOf(
            "User-Agent" to DownloadProber.CHROME_DESKTOP_UA,
            "Referer" to "https://www.instagram.com/",
            "Accept-Language" to "en-US,en;q=0.9"
        ) + headers
        val embedCandidate = url.substringBefore('?').trimEnd('/') + "/embed/captioned/"
        val html = fetchText(url, igHeaders) ?: fetchText(embedCandidate, igHeaders) ?: return null
        val extraVideoRegex = Regex("\"(?:video_url|url)\"\\s*:\\s*\"(https?[^\"\\\\]+\\.mp4[^\"\\\\]*)\"")
        val found = linkedMapOf<String, Int>()
        extraVideoRegex.findAll(html).take(6).forEach { m ->
            val u = unescapeEmbeddedUrl(m.groupValues[1])
            if (u.startsWith("http")) found.putIfAbsent(u, 720)
        }
        extractEmbeddedMediaCandidates(html).forEach { (u, h) -> found.putIfAbsent(u, h) }
        if (found.isEmpty()) return null

        val variants = found.entries.map { (mediaUrl, hHint) ->
            val h = maxOf(hHint, extractHeightFromUrl(mediaUrl))
            ResolvedMediaVariant(
                id = "ig_${mediaUrl.hashCode()}",
                label = "${ManifestParser.qualityTierLabel(h, 0L)} (MP4)",
                formatTag = "INSTAGRAM MP4",
                videoUrl = mediaUrl,
                mimeType = "video/mp4",
                streamKind = StreamKind.PROGRESSIVE,
                height = h,
                headers = igHeaders,
                sourcePageUrl = url
            )
        }
        return ResolvedLinkResult(
            title = "Instagram Video",
            sourceDomain = "instagram.com",
            pageUrl = url,
            variants = variants.distinctBy { it.videoUrl }
        )
    }

    private fun resolveFacebookPublicUrl(
        url: String,
        headers: Map<String, String>
    ): ResolvedLinkResult? {
        val fbHeaders = mapOf(
            "User-Agent" to DownloadProber.CHROME_DESKTOP_UA,
            "Referer" to "https://www.facebook.com/",
            "Accept-Language" to "en-US,en;q=0.9"
        ) + headers
        val html = fetchText(url, fbHeaders) ?: return null
        val candidates = extractEmbeddedMediaCandidates(html)
        if (candidates.isEmpty()) return null

        val variants = candidates.mapNotNull { (mediaUrl, hHint) ->
            if (!mediaUrl.startsWith("http")) return@mapNotNull null
            val h = maxOf(hHint, extractHeightFromUrl(mediaUrl))
            ResolvedMediaVariant(
                id = "fb_${mediaUrl.hashCode()}",
                label = "${ManifestParser.qualityTierLabel(h, 0L)} (MP4)",
                formatTag = "FACEBOOK MP4",
                videoUrl = mediaUrl,
                mimeType = "video/mp4",
                streamKind = StreamKind.PROGRESSIVE,
                height = h,
                headers = fbHeaders,
                sourcePageUrl = url
            )
        }
        return if (variants.isEmpty()) null else ResolvedLinkResult(
            title = "Facebook Video",
            sourceDomain = "facebook.com",
            pageUrl = url,
            variants = variants.distinctBy { it.videoUrl }
                .sortedByDescending { it.height }
        )
    }

    private fun resolveDailymotionPublicUrl(
        url: String,
        headers: Map<String, String>
    ): ResolvedLinkResult? {
        val videoId = Regex("(?:dailymotion\\.com/video/|dai\\.ly/)([A-Za-z0-9]+)", RegexOption.IGNORE_CASE)
            .find(url)?.groupValues?.getOrNull(1) ?: return null
        val metaUrl = "https://www.dailymotion.com/player/metadata/video/$videoId"
        val dmHeaders = mapOf(
            "Referer" to "https://www.dailymotion.com/video/$videoId",
            "Origin" to "https://www.dailymotion.com",
            "User-Agent" to DownloadProber.CHROME_DESKTOP_UA
        ) + headers
        val rawJson = fetchText(metaUrl, dmHeaders) ?: return null
        return runCatching {
            val obj = JSONObject(rawJson)
            if (obj.has("error")) return@runCatching null
            val title = obj.optString("title").ifBlank { "Dailymotion $videoId" }
            val thumb = obj.optJSONObject("posters")?.let { p ->
                p.optString("720").ifBlank { p.optString("480") }.ifBlank { p.optString("360") }
            }
            val qualities = obj.optJSONObject("qualities") ?: return@runCatching null
            val variants = mutableListOf<ResolvedMediaVariant>()
            val qKeys = qualities.keys()
            while (qKeys.hasNext()) {
                val key = qKeys.next()
                val arr = qualities.optJSONArray(key) ?: continue
                for (i in 0 until arr.length()) {
                    val entry = arr.optJSONObject(i) ?: continue
                    val streamUrl = entry.optString("url").trim()
                    val type = entry.optString("type").lowercase()
                    if (!streamUrl.startsWith("http")) continue
                    if (type.contains("mpegurl") || streamUrl.contains(".m3u8")) {
                        variants += expandHlsPlaylist(streamUrl, title, dmHeaders, pageUrl = url)
                    } else if (type.contains("mp4") || streamUrl.contains(".mp4")) {
                        val h = key.toIntOrNull() ?: extractHeightFromUrl(streamUrl)
                        variants += ResolvedMediaVariant(
                            id = "dm_${key}_$i",
                            label = "${ManifestParser.qualityTierLabel(h, 0L)} (MP4)",
                            formatTag = "DAILYMOTION MP4",
                            videoUrl = streamUrl,
                            mimeType = "video/mp4",
                            streamKind = StreamKind.PROGRESSIVE,
                            height = h,
                            headers = dmHeaders,
                            sourcePageUrl = url
                        )
                    }
                }
            }
            if (variants.isEmpty()) null else ResolvedLinkResult(
                title = title,
                sourceDomain = "dailymotion.com",
                pageUrl = url,
                thumbnailUrl = thumb?.takeIf { it.startsWith("http") },
                variants = variants.distinctBy { it.label to it.videoUrl }
                    .sortedWith(compareByDescending<ResolvedMediaVariant> { !it.isAudioOnly }.thenByDescending { it.height })
            )
        }.getOrNull()
    }

    private fun resolveWikimediaFilePage(
        url: String,
        headers: Map<String, String>
    ): ResolvedLinkResult? {
        val filePart = url.substringAfter("File:", "").substringBefore('?').substringBefore('#')
        if (filePart.isBlank()) return null
        val encoded = URLEncoder.encode("File:$filePart", "UTF-8")
        val apiUrl = "https://commons.wikimedia.org/w/api.php?action=query&titles=$encoded&prop=imageinfo&iiprop=url|mime|size|thumburl&iiurlwidth=640&format=json"
        val raw = fetchText(apiUrl, headers + mapOf("User-Agent" to OpenMediaFeedRepository.WIKIMEDIA_UA))
            ?: return null
        return runCatching {
            val pages = JSONObject(raw).optJSONObject("query")?.optJSONObject("pages") ?: return@runCatching null
            val key = pages.keys().asSequence().firstOrNull() ?: return@runCatching null
            val page = pages.optJSONObject(key) ?: return@runCatching null
            val info = page.optJSONArray("imageinfo")?.optJSONObject(0) ?: return@runCatching null
            val mediaUrl = info.optString("url").takeIf { it.startsWith("http") } ?: return@runCatching null
            val mime = info.optString("mime", "video/mp4").lowercase()
            val size = info.optLong("size", -1L)
            val thumb = info.optString("thumburl").takeIf { it.startsWith("http") }
            val title = filePart.replace('_', ' ').substringBeforeLast('.')
            ResolvedLinkResult(
                title = title,
                sourceDomain = "commons.wikimedia.org",
                pageUrl = url,
                thumbnailUrl = thumb,
                variants = listOf(
                    ResolvedMediaVariant(
                        id = "wiki_${mediaUrl.hashCode()}",
                        label = if (mime.startsWith("audio/")) "Audio (${mime.substringAfter('/').uppercase()})" else "Original (${mime.substringAfter('/').uppercase()})",
                        formatTag = "WIKIMEDIA OPEN CC",
                        videoUrl = mediaUrl,
                        mimeType = mime,
                        streamKind = StreamKind.PROGRESSIVE,
                        sizeBytes = size,
                        isAudioOnly = mime.startsWith("audio/"),
                        headers = mapOf("User-Agent" to OpenMediaFeedRepository.WIKIMEDIA_UA),
                        sourcePageUrl = url
                    )
                )
            )
        }.getOrNull()
    }

    private fun resolvePublicHtmlPage(
        url: String,
        domain: String,
        headers: Map<String, String>
    ): ResolvedLinkResult {
        val html = fetchText(url, headers + mapOf("User-Agent" to DownloadProber.CHROME_DESKTOP_UA))
            ?: return ResolvedLinkResult(title = domain, sourceDomain = domain, pageUrl = url)

        val rawTitle = Regex("<meta[^>]+property=[\"']og:title[\"'][^>]+content=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.getOrNull(1)
            ?: Regex("<title>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                .find(html)?.groupValues?.getOrNull(1)?.trim()
            ?: domain
        val title = unescapeHtmlEntities(rawTitle).ifBlank { domain }

        val thumb = Regex("<meta[^>]+property=[\"']og:image[\"'][^>]+content=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.getOrNull(1)?.let { unescapeEmbeddedUrl(it) }

        val candidates = extractEmbeddedMediaCandidates(html)

        val pageHeaders = mapOf(
            "Referer" to url,
            "User-Agent" to DownloadProber.CHROME_DESKTOP_UA
        ) + headers

        val variants = mutableListOf<ResolvedMediaVariant>()
        for ((mediaUrl, heightHint) in candidates) {
            val lower = mediaUrl.lowercase()
            when {
                lower.contains(".m3u8") -> variants += expandHlsPlaylist(mediaUrl, title, pageHeaders, pageUrl = url)
                lower.contains(".mpd") -> variants += expandDashPlaylist(mediaUrl, pageHeaders, pageUrl = url)
                else -> {
                    val mime = SnifferUrlMatcher.guessMime(mediaUrl)
                    val h = maxOf(heightHint, extractHeightFromUrl(mediaUrl))
                    val extTag = mediaUrl.substringAfterLast('.').substringBefore('?')
                        .takeIf { it.length in 2..4 }?.uppercase() ?: "MP4"
                    variants += ResolvedMediaVariant(
                        id = "html_${mediaUrl.hashCode()}",
                        label = "${ManifestParser.qualityTierLabel(h, 0L)} ($extTag)",
                        formatTag = mime.uppercase(),
                        videoUrl = mediaUrl,
                        mimeType = mime,
                        streamKind = StreamKind.PROGRESSIVE,
                        height = h,
                        isAudioOnly = mime.startsWith("audio/"),
                        headers = pageHeaders,
                        sourcePageUrl = url
                    )
                }
            }
        }

        return ResolvedLinkResult(
            title = title.ifBlank { domain },
            sourceDomain = domain,
            pageUrl = url,
            thumbnailUrl = thumb?.takeIf { it.startsWith("http") },
            variants = variants.distinctBy { it.videoUrl to it.label }
                .sortedWith(compareByDescending<ResolvedMediaVariant> { !it.isAudioOnly }.thenByDescending { it.height }),
            noticeMessage = if (variants.isEmpty()) {
                "No direct public video found from server probe. Open this page in IDM Browser Mode and play the video to capture live streams."
            } else null
        )
    }

    private data class ProbedSniffedTrack(
        val stream: DetectedStream,
        val url: String,
        val mimeType: String,
        val height: Int,
        val sizeBytes: Long,
        val headers: Map<String, String>
    )

    private data class YouTubeOEmbedInfo(
        val title: String,
        val authorName: String,
        val thumbnailUrl: String?
    )

    private fun fetchYouTubeOEmbedInfo(videoUrl: String): YouTubeOEmbedInfo? {
        val encoded = URLEncoder.encode(videoUrl, "UTF-8")
        val oembed = "https://www.youtube.com/oembed?url=$encoded&format=json"
        val body = fetchText(oembed, emptyMap()) ?: return null
        return runCatching {
            val obj = JSONObject(body)
            val title = obj.optString("title").trim()
            val author = obj.optString("author_name").trim()
            val thumb = obj.optString("thumbnail_url").takeIf { it.startsWith("http") }
            if (title.isBlank() && thumb == null) null
            else YouTubeOEmbedInfo(title = title, authorName = author, thumbnailUrl = thumb)
        }.getOrNull()
    }

    private fun fetchText(url: String, headers: Map<String, String>): String? {
        if (!UrlSecurityValidator.isSafeNetworkTarget(url)) return null
        return runCatching {
            val reqBuilder = Request.Builder()
                .url(url)
                .header("User-Agent", headers["User-Agent"] ?: DownloadProber.DESKTOP_UA)
                .header("Accept", "*/*")
            headers.forEach { (k, v) ->
                if (k.isNotBlank() && v.isNotBlank() && !k.equals("User-Agent", true)) {
                    reqBuilder.header(k, v)
                }
            }
            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        }.getOrNull()
    }

    private fun extractArchiveIdentifier(url: String): String? {
        val match = Regex("archive\\.org/(?:details|embed)/([^/?#]+)", RegexOption.IGNORE_CASE).find(url)
        return match?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
    }

    private fun isYouTubeDomain(domain: String): Boolean {
        val d = domain.lowercase()
        return d == "youtu.be" || d.endsWith("youtube.com") || d.endsWith("youtube-nocookie.com")
    }

    private fun extractDomain(url: String): String =
        runCatching { URI(url).host.orEmpty().removePrefix("www.") }.getOrDefault("")

    private fun normalizeUrl(raw: String): String {
        val t = raw.trim()
        return if (t.contains("://")) t else "https://$t"
    }

    private fun extractHeightFromUrl(url: String): Int = SnifferUrlMatcher.inferHeight(url)

    private fun extractHeightFromLabel(label: String): Int {
        return Regex("(2160|1440|1080|720|480|360|240)")
            .find(label)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
    }

    private fun MediaDownloadOption.toVariant(
        headers: Map<String, String>,
        fallbackPageUrl: String? = null
    ): ResolvedMediaVariant {
        return ResolvedMediaVariant(
            id = id,
            label = label,
            formatTag = formatTag,
            videoUrl = url,
            audioUrl = audioUrl,
            mimeType = mimeType,
            streamKind = streamKind,
            height = if (isAudioOnly) 0 else qualityRank,
            sizeBytes = sizeBytes,
            isAudioOnly = isAudioOnly,
            headers = this.headers + headers,
            sourcePageUrl = this.sourcePageUrl ?: fallbackPageUrl
        )
    }

    private fun DetectedStream.toFallbackVariant(
        headers: Map<String, String>,
        kind: StreamKind,
        sizeBytes: Long = -1L,
        pageUrl: String? = null
    ): ResolvedMediaVariant {
        val isAudio = mimeType.startsWith("audio/")
        return ResolvedMediaVariant(
            id = "sniff_${mediaUrl.hashCode()}",
            label = if (isAudio) "Audio (${mimeType.substringAfter('/').uppercase()})" else "${qualityLabel} (${mimeType.substringAfter('/').uppercase()})",
            formatTag = mimeType.uppercase(),
            videoUrl = mediaUrl,
            mimeType = mimeType,
            streamKind = kind,
            height = extractHeightFromUrl(mediaUrl),
            sizeBytes = sizeBytes,
            isAudioOnly = isAudio,
            headers = headers,
            sourcePageUrl = pageUrl
        )
    }

    companion object {
        private val JSON_VIDEO_KEY_HINTS = listOf(
            "playable_url_quality_hd" to 720,
            "browser_native_hd_url" to 720,
            "hd_src_no_ratelimit" to 720,
            "hd_src" to 720,
            "playable_url" to 480,
            "browser_native_sd_url" to 360,
            "sd_src_no_ratelimit" to 360,
            "sd_src" to 360,
            "downloadAddr" to 720,
            "playAddr" to 720,
            "playbackUrl" to 720,
            "contentUrl" to 720,
            "mp4Url" to 720,
            "videoUrl" to 480
        )

        fun unescapeHtmlEntities(raw: String): String {
            val base = raw
                .replace("&amp;", "&")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&apos;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&nbsp;", " ")
            return Regex("&#(\\d+);").replace(base) { match ->
                match.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: match.value
            }.trim()
        }

        fun unescapeEmbeddedUrl(raw: String): String {
            return raw
                .replace("\\/", "/")
                .replace("\\u002F", "/", ignoreCase = true)
                .replace("\\u0026", "&", ignoreCase = true)
                .replace("\\u003D", "=", ignoreCase = true)
                .replace("\\u003F", "?", ignoreCase = true)
                .replace("&amp;", "&")
                .trim()
        }

        fun extractEmbeddedMediaCandidates(html: String): List<Pair<String, Int>> {
            val found = linkedMapOf<String, Int>()

            val ogVideoRegex = Regex(
                "<meta[^>]+(?:property=[\"']og:video(?::url|:secure_url)?[\"']|name=[\"']twitter:player:stream[\"'])[^>]+content=[\"']([^\"']+)[\"']",
                RegexOption.IGNORE_CASE
            )
            ogVideoRegex.findAll(html).forEach { m ->
                val u = unescapeEmbeddedUrl(m.groupValues[1])
                if (u.startsWith("http")) found.putIfAbsent(u, 480)
            }

            val html5TagRegex = Regex(
                "<(?:video|source)[^>]+src=[\"'](https?://[^\"']+)[\"']",
                RegexOption.IGNORE_CASE
            )
            html5TagRegex.findAll(html).take(8).forEach { m ->
                val u = unescapeEmbeddedUrl(m.groupValues[1])
                if (u.startsWith("http") && !u.endsWith(".jpg", true) && !u.endsWith(".png", true)) {
                    found.putIfAbsent(u, 480)
                }
            }

            for ((key, hintHeight) in JSON_VIDEO_KEY_HINTS) {
                val keyRegex = Regex("\"$key\"\\s*:\\s*\"(https?[^\"\\\\]*(?:\\\\.[^\"\\\\]*)*)\"")
                keyRegex.findAll(html).take(4).forEach { m ->
                    val u = unescapeEmbeddedUrl(m.groupValues[1])
                    if (u.startsWith("http") && !u.endsWith(".jpg", true) && !u.endsWith(".png", true)) {
                        found[u] = maxOf(found[u] ?: 0, hintHeight)
                    }
                }
            }

            val unescapedHtml = html
                .replace("\\/", "/")
                .replace("\\u002F", "/", ignoreCase = true)
                .replace("\\u0026", "&", ignoreCase = true)
                .replace("&amp;", "&")
            val mediaRegex = Regex(
                "https?://[^\"'\\s<>\\\\]+(?:\\.(?:mp4|m3u8|mpd|m4a|mp3|webm)(?:\\?[^\"'\\s<>\\\\]*)?|\\?[^\"'\\s<>\\\\]*mime(?:_type)?=(?:video|audio)[^\"'\\s<>\\\\]*)",
                RegexOption.IGNORE_CASE
            )
            mediaRegex.findAll(unescapedHtml).take(12).forEach { m ->
                val u = m.value.trim()
                if (u.startsWith("http")) {
                    found.putIfAbsent(u, 0)
                }
            }

            return found.entries.map { it.key to it.value }
        }
    }
}
