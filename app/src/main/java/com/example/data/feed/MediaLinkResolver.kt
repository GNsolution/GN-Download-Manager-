package com.example.data.feed

import com.example.browser.DetectedStream
import com.example.browser.SnifferUrlMatcher
import com.example.download.DownloadProber
import com.example.media.ManifestParser
import com.example.media.ResolvedMediaVariant
import com.example.media.StreamKind
import com.example.security.UrlSecurityValidator
import kotlinx.coroutines.Dispatchers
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
    private val client: OkHttpClient = DownloadProber.defaultOkHttpClient()
) {
    private val youtubeExtractor = YouTubePublicStreamExtractor(client, prober)

    suspend fun resolveUrl(
        rawUrl: String,
        headers: Map<String, String> = emptyMap()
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

        // 1. YouTube: fetch unencrypted public streams first (no cipher/DRM bypass), then open-access fallback
        if (isYouTubeDomain(domain)) {
            val ytExtracted = runCatching { youtubeExtractor.extractPublicStreams(url) }.getOrNull()
            if (ytExtracted != null && ytExtracted.variants.isNotEmpty()) {
                return@withContext ResolvedLinkResult(
                    title = ytExtracted.title,
                    sourceDomain = "youtube.com",
                    pageUrl = url,
                    thumbnailUrl = ytExtracted.thumbnailUrl,
                    variants = ytExtracted.variants,
                    isProtectedBlobSite = false,
                    noticeMessage = null
                )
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
                                opt.toVariant(hdrs).copy(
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
                    "This YouTube video returned only ciphered or protected streams$baseReason. Watch without sign-in in IDM Browser or download matched open-access MP4/MP3 options below:"
                } else {
                    "This YouTube video has no unencrypted direct stream available$baseReason. Open in IDM Browser to watch guest-mode or search Discover for open-access MP4/MP3."
                }
            )
        }

        // 2. Internet Archive detail / embed URL -> full multi-resolution MP4 + MP3 options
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
                    variants = options.map { it.toVariant(archiveHeaders) }
                )
            }
        }

        // 3. Wikimedia Commons File page -> Wikimedia imageinfo direct file
        if (domain.contains("wikimedia.org") && url.contains("File:", ignoreCase = true)) {
            resolveWikimediaFilePage(url, headers)?.let { return@withContext it }
        }

        // 4. Dailymotion public video page -> public player metadata JSON + HLS quality parsing
        if (domain.contains("dailymotion.com") || domain == "dai.ly") {
            resolveDailymotionPublicUrl(url, headers)?.let { return@withContext it }
        }

        // 5. Direct HLS (.m3u8) or DASH (.mpd) manifest URL
        val lower = url.lowercase()
        if (lower.contains(".m3u8") || lower.contains("mpegurl")) {
            val hlsVariants = expandHlsPlaylist(url, "HLS Stream", headers)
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
            val dashVariants = expandDashPlaylist(url, headers)
            if (dashVariants.isNotEmpty()) {
                return@withContext ResolvedLinkResult(
                    title = url.substringAfterLast('/').substringBefore('?').ifBlank { "DASH Stream" },
                    sourceDomain = domain,
                    pageUrl = url,
                    variants = dashVariants
                )
            }
        }

        // 6. Probe URL headers: could be direct video/audio file OR HTML page OR manifest Content-Type
        val probe = prober.probe(url, headers)
        val probeMime = probe.mimeType.lowercase()

        if (probe.error == null && (probeMime.contains("mpegurl") || probe.finalUrl.lowercase().contains(".m3u8"))) {
            val hlsVariants = expandHlsPlaylist(probe.finalUrl, probe.fileName, headers)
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
            val dashVariants = expandDashPlaylist(probe.finalUrl, headers)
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
                sizeBytes = probe.totalBytes,
                isAudioOnly = probeMime.startsWith("audio/"),
                headers = headers
            )
            return@withContext ResolvedLinkResult(
                title = probe.fileName,
                sourceDomain = domain,
                pageUrl = url,
                variants = listOf(variant)
            )
        }

        // 7. HTML / Public Open-Graph / JSON-LD / embedded <video> scanner (blogs, public embeds, social pages)
        if (probeMime.contains("html") || probeMime.contains("xhtml") || probeMime.isBlank() || probe.error != null) {
            val htmlResult = resolvePublicHtmlPage(url, domain, headers)
            if (htmlResult.variants.isNotEmpty() || htmlResult.isProtectedBlobSite) {
                return@withContext htmlResult
            }
        }

        // 8. Generic downloadable binary fallback if probe succeeded and is not an HTML web page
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
                        headers = headers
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
            } ?: "No direct video link found. Open this page in IDM Browser Mode to capture live video streams automatically."
        )
    }

    suspend fun expandSniffedStreams(
        pageTitle: String,
        pageUrl: String,
        streams: List<DetectedStream>,
        hasBlobPlayerOnPage: Boolean,
        baseHeaders: Map<String, String>
    ): ResolvedLinkResult = withContext(Dispatchers.IO) {
        val domain = extractDomain(pageUrl)
        val expanded = mutableListOf<ResolvedMediaVariant>()
        var blocked403Count = 0

        val uniqueStreams = streams.distinctBy { SnifferUrlMatcher.canonicalMediaKey(it.mediaUrl) }

        for (stream in uniqueStreams) {
            val effectiveHeaders = baseHeaders + stream.requestHeaders
            val cleanUrl = SnifferUrlMatcher.stripEphemeralRangeParams(stream.mediaUrl)
            val lower = cleanUrl.lowercase()
            val mime = stream.mimeType.lowercase()

            when {
                lower.contains(".m3u8") || mime.contains("mpegurl") -> {
                    val hlsVariants = expandHlsPlaylist(cleanUrl, pageTitle, effectiveHeaders)
                    if (hlsVariants.isNotEmpty()) {
                        expanded += hlsVariants
                    } else {
                        val probed = runCatching { prober.probe(cleanUrl, effectiveHeaders) }.getOrNull()
                        if (probed?.statusCode == 403 || probed?.statusCode == 401) {
                            blocked403Count++
                        } else {
                            expanded += stream.copy(mediaUrl = cleanUrl).toFallbackVariant(effectiveHeaders, StreamKind.HLS)
                        }
                    }
                }
                lower.contains(".mpd") || mime.contains("dash+xml") -> {
                    val dashVariants = expandDashPlaylist(cleanUrl, effectiveHeaders)
                    if (dashVariants.isNotEmpty()) {
                        expanded += dashVariants
                    } else {
                        val probed = runCatching { prober.probe(cleanUrl, effectiveHeaders) }.getOrNull()
                        if (probed?.statusCode == 403 || probed?.statusCode == 401) {
                            blocked403Count++
                        } else {
                            expanded += stream.copy(mediaUrl = cleanUrl).toFallbackVariant(effectiveHeaders, StreamKind.DASH_MUXED)
                        }
                    }
                }
                else -> {
                    val probed = runCatching { prober.probe(cleanUrl, effectiveHeaders) }.getOrNull()
                    if (probed?.statusCode == 403 || probed?.statusCode == 401) {
                        blocked403Count++
                    } else if (probed?.error == null || cleanUrl == stream.mediaUrl) {
                        expanded += stream.copy(mediaUrl = cleanUrl).toFallbackVariant(
                            headers = effectiveHeaders,
                            kind = StreamKind.PROGRESSIVE,
                            sizeBytes = probed?.totalBytes ?: -1L
                        )
                    }
                }
            }
        }

        // If no playable streams expanded yet, try public page/unencrypted stream resolution
        if (expanded.isEmpty() && pageUrl.startsWith("http")) {
            val directResolved = resolveUrl(pageUrl, baseHeaders)
            if (directResolved.variants.isNotEmpty() || directResolved.isProtectedBlobSite) {
                return@withContext directResolved
            }
        }

        val sorted = expanded
            .distinctBy { it.videoUrl to it.label }
            .sortedWith(
                compareByDescending<ResolvedMediaVariant> { !it.isAudioOnly }
                    .thenByDescending { it.height }
                    .thenByDescending { it.bandwidthBps }
            )

        val protectedOrBlocked = sorted.isEmpty() && (hasBlobPlayerOnPage || blocked403Count > 0)
        val notice = when {
            sorted.isNotEmpty() -> null
            blocked403Count > 0 ->
                "The page player uses session-locked MSE/DRM streams (HTTP 403 on external fetch) that cannot be downloaded directly. Try another source or search open-access equivalents in Discover."
            hasBlobPlayerOnPage ->
                "This page uses segmented blob/MSE playback with no direct unencrypted stream URL. Play a different video or search Discover for open-access media."
            else ->
                "No streams captured yet. Play the video on the page first, then tap Rescan."
        }

        ResolvedLinkResult(
            title = pageTitle.ifBlank { domain.ifBlank { "Sniffed Media" } },
            sourceDomain = domain,
            pageUrl = pageUrl,
            variants = sorted,
            isProtectedBlobSite = protectedOrBlocked,
            noticeMessage = notice
        )
    }

    private fun expandHlsPlaylist(
        url: String,
        titleHint: String,
        headers: Map<String, String>
    ): List<ResolvedMediaVariant> {
        val body = fetchText(url, headers) ?: return emptyList()
        if (ManifestParser.isHlsMasterPlaylist(body)) {
            return ManifestParser.parseHlsMasterPlaylist(url, body, headers)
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
                    headers = headers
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
                    headers = headers
                )
            )
        }
        return emptyList()
    }

    private fun expandDashPlaylist(
        url: String,
        headers: Map<String, String>
    ): List<ResolvedMediaVariant> {
        val xml = fetchText(url, headers) ?: return emptyList()
        return ManifestParser.parseDashManifest(url, xml, headers)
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
                        variants += expandHlsPlaylist(streamUrl, title, dmHeaders)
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
                            headers = dmHeaders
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
                        headers = mapOf("User-Agent" to OpenMediaFeedRepository.WIKIMEDIA_UA)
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
                lower.contains(".m3u8") -> variants += expandHlsPlaylist(mediaUrl, title, pageHeaders)
                lower.contains(".mpd") -> variants += expandDashPlaylist(mediaUrl, pageHeaders)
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
                        headers = pageHeaders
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

    private fun extractHeightFromUrl(url: String): Int {
        val lower = url.lowercase()
        return when {
            lower.contains("2160") || lower.contains("4k") -> 2160
            lower.contains("1440") -> 1440
            lower.contains("1080") -> 1080
            lower.contains("720") -> 720
            lower.contains("480") -> 480
            lower.contains("360") -> 360
            else -> 0
        }
    }

    private fun MediaDownloadOption.toVariant(headers: Map<String, String>): ResolvedMediaVariant {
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
            headers = this.headers + headers
        )
    }

    private fun DetectedStream.toFallbackVariant(
        headers: Map<String, String>,
        kind: StreamKind,
        sizeBytes: Long = -1L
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
            headers = headers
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
