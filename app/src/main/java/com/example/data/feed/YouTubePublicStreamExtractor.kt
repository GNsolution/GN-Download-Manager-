package com.example.data.feed

import com.example.download.DownloadProber
import com.example.media.ManifestParser
import com.example.media.ResolvedMediaVariant
import com.example.media.StreamKind
import com.example.security.UrlSecurityValidator
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.concurrent.TimeUnit

data class YouTubePublicStreamResult(
    val videoId: String,
    val title: String,
    val author: String,
    val thumbnailUrl: String?,
    val variants: List<ResolvedMediaVariant>,
    val statusReason: String? = null
)

data class ParsedYouTubeFormat(
    val itag: Int,
    val url: String,
    val mimeType: String,
    val baseMime: String,
    val codecs: String,
    val height: Int,
    val width: Int,
    val bitrateBps: Long,
    val contentLength: Long,
    val qualityLabel: String,
    val isProgressive: Boolean,
    val isAudioOnly: Boolean
)

data class ParsedYouTubePlayerPayload(
    val title: String,
    val author: String,
    val thumbnailUrl: String?,
    val hlsManifestUrl: String?,
    val dashManifestUrl: String? = null,
    val formats: List<ParsedYouTubeFormat>,
    val playabilityStatus: String,
    val playabilityReason: String?
)

data class YouTubeClientConfig(
    val apiKey: String? = null,
    val visitorData: String? = null,
    val sts: Int? = null,
    val fetchedAtMs: Long = System.currentTimeMillis()
)

/**
 * Resolves strictly unencrypted, non-DRM, non-ciphered public streams from YouTube metadata
 * endpoints without performing any signature decryption or DRM bypass.
 */
class YouTubePublicStreamExtractor(
    private val client: OkHttpClient = DownloadProber.defaultOkHttpClient(),
    private val prober: DownloadProber = DownloadProber(client)
) {
    private val metadataClient: OkHttpClient = client.newBuilder()
        .connectTimeout(7, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var cachedConfig: YouTubeClientConfig? = null

    suspend fun extractPublicStreams(videoUrlOrId: String): YouTubePublicStreamResult? {
        val videoId = extractYouTubeVideoId(videoUrlOrId) ?: return null
        val pageUrl = "https://www.youtube.com/watch?v=$videoId"
        val cfg = getOrFetchClientConfig(videoId)

        val strategies = listOf(
            ClientProfile(
                name = "ANDROID_VR",
                clientName = "ANDROID_VR",
                clientVersion = "1.62.27",
                clientIdHeader = "28",
                userAgent = ANDROID_VR_YT_UA,
                sendBrowserOriginHeaders = false,
                extraClientFields = mapOf(
                    "deviceMake" to "Oculus",
                    "deviceModel" to "Quest 3",
                    "osName" to "Android",
                    "osVersion" to "14",
                    "androidSdkVersion" to 34
                )
            ),
            ClientProfile(
                name = "IOS",
                clientName = "IOS",
                clientVersion = "20.10.4",
                clientIdHeader = "5",
                userAgent = IOS_YT_UA,
                sendBrowserOriginHeaders = false,
                extraClientFields = mapOf(
                    "deviceMake" to "Apple",
                    "deviceModel" to "iPhone16,2",
                    "osName" to "iOS",
                    "osVersion" to "18.3.2.22D82"
                )
            ),
            ClientProfile(
                name = "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
                clientName = "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
                clientVersion = "2.0",
                clientIdHeader = "85",
                userAgent = TV_EMBED_UA,
                sendBrowserOriginHeaders = true,
                thirdPartyEmbedUrl = "https://www.youtube.com/embed/$videoId"
            ),
            ClientProfile(
                name = "WEB_EMBEDDED_PLAYER",
                clientName = "WEB_EMBEDDED_PLAYER",
                clientVersion = "1.20250305.01.00",
                clientIdHeader = "56",
                userAgent = DownloadProber.CHROME_DESKTOP_UA,
                sendBrowserOriginHeaders = true,
                thirdPartyEmbedUrl = "https://www.youtube.com/"
            ),
            ClientProfile(
                name = "ANDROID",
                clientName = "ANDROID",
                clientVersion = "20.10.38",
                clientIdHeader = "3",
                userAgent = ANDROID_YT_UA,
                sendBrowserOriginHeaders = false,
                extraClientFields = mapOf("androidSdkVersion" to 34)
            ),
            ClientProfile(
                name = "MWEB",
                clientName = "MWEB",
                clientVersion = "2.20250305.01.00",
                clientIdHeader = "2",
                userAgent = com.example.browser.SnifferUrlMatcher.SAFARI_IOS_UA,
                sendBrowserOriginHeaders = true
            )
        )

        var bestMetaTitle = ""
        var bestMetaAuthor = ""
        var bestMetaThumb: String? = null
        var lastReason: String? = null

        for (profile in strategies) {
            val payload = fetchViaPlayerApi(videoId, profile, cfg) ?: continue
            if (bestMetaTitle.isBlank() && payload.title.isNotBlank()) {
                bestMetaTitle = payload.title
            }
            if (bestMetaAuthor.isBlank() && payload.author.isNotBlank()) {
                bestMetaAuthor = payload.author
            }
            if (bestMetaThumb == null && payload.thumbnailUrl != null) {
                bestMetaThumb = payload.thumbnailUrl
            }
            if (payload.playabilityStatus != "OK") {
                lastReason = payload.playabilityReason
                continue
            }

            // Native mobile/VR clients must NOT attach browser Origin/Referer on googlevideo.com CDN requests
            val headers = if (profile.sendBrowserOriginHeaders) {
                mapOf(
                    "User-Agent" to profile.userAgent,
                    "Origin" to "https://www.youtube.com",
                    "Referer" to "https://www.youtube.com/watch?v=$videoId"
                )
            } else {
                mapOf("User-Agent" to profile.userAgent)
            }

            val verifiedVariants = verifyAndBuildVariants(videoId, pageUrl, payload, headers)
            if (verifiedVariants.isNotEmpty()) {
                return YouTubePublicStreamResult(
                    videoId = videoId,
                    title = payload.title.ifBlank { bestMetaTitle.ifBlank { "YouTube Video" } },
                    author = payload.author.ifBlank { bestMetaAuthor },
                    thumbnailUrl = payload.thumbnailUrl ?: bestMetaThumb,
                    variants = verifiedVariants
                )
            }
        }

        // Fallback strategy 1: Mobile Safari iOS HTML often returns direct non-DRM hlsManifestUrl
        val safariPayload = fetchViaMobileSafariHtml(videoId)
        if (safariPayload != null) {
            if (bestMetaTitle.isBlank()) bestMetaTitle = safariPayload.title
            if (bestMetaAuthor.isBlank()) bestMetaAuthor = safariPayload.author
            if (bestMetaThumb == null) bestMetaThumb = safariPayload.thumbnailUrl
            if (safariPayload.playabilityStatus == "OK" || !safariPayload.hlsManifestUrl.isNullOrBlank()) {
                val headers = mapOf(
                    "User-Agent" to com.example.browser.SnifferUrlMatcher.SAFARI_IOS_UA,
                    "Origin" to "https://m.youtube.com",
                    "Referer" to "https://m.youtube.com/watch?v=$videoId"
                )
                val verified = verifyAndBuildVariants(videoId, pageUrl, safariPayload, headers)
                if (verified.isNotEmpty()) {
                    return YouTubePublicStreamResult(
                        videoId = videoId,
                        title = safariPayload.title.ifBlank { bestMetaTitle.ifBlank { "YouTube Video" } },
                        author = safariPayload.author.ifBlank { bestMetaAuthor },
                        thumbnailUrl = safariPayload.thumbnailUrl ?: bestMetaThumb,
                        variants = verified
                    )
                }
            } else if (lastReason.isNullOrBlank()) {
                lastReason = safariPayload.playabilityReason
            }
        }

        // Fallback strategy 2: parse embedded public ytInitialPlayerResponse from watch HTML for plain URLs only
        val htmlPayload = fetchViaWatchHtml(videoId)
        if (htmlPayload != null) {
            if (bestMetaTitle.isBlank()) bestMetaTitle = htmlPayload.title
            if (bestMetaAuthor.isBlank()) bestMetaAuthor = htmlPayload.author
            if (bestMetaThumb == null) bestMetaThumb = htmlPayload.thumbnailUrl
            if (htmlPayload.playabilityStatus == "OK") {
                val headers = mapOf(
                    "User-Agent" to DownloadProber.CHROME_DESKTOP_UA,
                    "Origin" to "https://www.youtube.com",
                    "Referer" to "https://www.youtube.com/watch?v=$videoId"
                )
                val verified = verifyAndBuildVariants(videoId, pageUrl, htmlPayload, headers)
                if (verified.isNotEmpty()) {
                    return YouTubePublicStreamResult(
                        videoId = videoId,
                        title = htmlPayload.title.ifBlank { bestMetaTitle.ifBlank { "YouTube Video" } },
                        author = htmlPayload.author.ifBlank { bestMetaAuthor },
                        thumbnailUrl = htmlPayload.thumbnailUrl ?: bestMetaThumb,
                        variants = verified
                    )
                }
            } else if (lastReason.isNullOrBlank()) {
                lastReason = htmlPayload.playabilityReason
            }
        }

        return YouTubePublicStreamResult(
            videoId = videoId,
            title = bestMetaTitle.ifBlank { "YouTube Video" },
            author = bestMetaAuthor,
            thumbnailUrl = bestMetaThumb ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
            variants = emptyList(),
            statusReason = lastReason
        )
    }

    private fun getOrFetchClientConfig(videoId: String): YouTubeClientConfig? {
        val current = cachedConfig
        if (current != null && (System.currentTimeMillis() - current.fetchedAtMs) < CONFIG_TTL_MS) {
            return current
        }
        val html = fetchText(
            "https://www.youtube.com/embed/$videoId?hl=en",
            mapOf(
                "User-Agent" to DownloadProber.CHROME_DESKTOP_UA,
                "Accept-Language" to "en-US,en;q=0.9"
            )
        ) ?: return current
        val parsed = parseClientConfigFromHtml(html)
        if (parsed != null) {
            cachedConfig = parsed
        }
        return parsed ?: current
    }

    private suspend fun verifyAndBuildVariants(
        videoId: String,
        pageUrl: String,
        payload: ParsedYouTubePlayerPayload,
        headers: Map<String, String>
    ): List<ResolvedMediaVariant> = coroutineScope {
        val variants = mutableListOf<ResolvedMediaVariant>()

        val hlsDeferred = async {
            val hlsUrl = payload.hlsManifestUrl
            if (!hlsUrl.isNullOrBlank() && UrlSecurityValidator.isSafeNetworkTarget(hlsUrl)) {
                val hlsBody = fetchText(hlsUrl, headers)
                if (!hlsBody.isNullOrBlank() && ManifestParser.isHlsMasterPlaylist(hlsBody)) {
                    ManifestParser.parseHlsMasterPlaylist(hlsUrl, hlsBody, headers)
                        .map { it.copy(sourcePageUrl = pageUrl) }
                } else emptyList()
            } else emptyList()
        }

        val dashDeferred = async {
            val dashUrl = payload.dashManifestUrl
            if (!dashUrl.isNullOrBlank() && UrlSecurityValidator.isSafeNetworkTarget(dashUrl)) {
                val dashXml = fetchText(dashUrl, headers)
                if (!dashXml.isNullOrBlank()) {
                    ManifestParser.parseDashManifest(dashUrl, dashXml, headers)
                        .map { it.copy(sourcePageUrl = pageUrl) }
                } else emptyList()
            } else emptyList()
        }

        // Probe top 3 progressive candidates and top 3 audio candidates (covering M4A & WebM) in parallel
        val progressiveCandidates = payload.formats
            .filter { it.isProgressive && !it.isAudioOnly }
            .sortedWith(
                compareByDescending<ParsedYouTubeFormat> { it.baseMime == "video/mp4" }
                    .thenByDescending { it.height }
                    .thenByDescending { it.bitrateBps }
            )
            .take(3)

        val progressiveDeferred = progressiveCandidates.map { prog ->
            async {
                val probe = probeDirectCandidate(prog.url, headers) ?: return@async null
                val tier = ManifestParser.qualityTierLabel(prog.height, prog.bitrateBps)
                val ext = if (prog.baseMime.contains("webm")) "WebM" else "MP4"
                ResolvedMediaVariant(
                    id = "yt_prog_${videoId}_${prog.itag}",
                    label = "$tier Direct ($ext)",
                    formatTag = "${ext.uppercase()} • DIRECT",
                    videoUrl = probe.finalUrl.ifBlank { prog.url },
                    mimeType = prog.baseMime,
                    streamKind = StreamKind.PROGRESSIVE,
                    height = prog.height,
                    bandwidthBps = prog.bitrateBps,
                    sizeBytes = probe.totalBytes.takeIf { it > 0L } ?: prog.contentLength,
                    isAudioOnly = false,
                    headers = headers,
                    sourcePageUrl = pageUrl
                )
            }
        }

        val mp4AudioCandidate = payload.formats
            .filter { !it.isProgressive && it.isAudioOnly && it.baseMime == "audio/mp4" }
            .maxByOrNull { it.bitrateBps }
        val webmAudioCandidate = payload.formats
            .filter { !it.isProgressive && it.isAudioOnly && it.baseMime == "audio/webm" }
            .maxByOrNull { it.bitrateBps }
        val fallbackAudioCandidate = payload.formats
            .filter { !it.isProgressive && it.isAudioOnly }
            .maxByOrNull { it.bitrateBps }

        val audioPool = listOfNotNull(mp4AudioCandidate, webmAudioCandidate, fallbackAudioCandidate)
            .distinctBy { it.itag }

        val audioDeferred = audioPool.map { aud ->
            async {
                val probe = probeDirectCandidate(aud.url, headers) ?: return@async null
                val verifiedUrl = probe.finalUrl.ifBlank { aud.url }
                val len = probe.totalBytes.takeIf { it > 0L } ?: aud.contentLength
                aud.copy(url = verifiedUrl) to len
            }
        }

        variants += hlsDeferred.await()
        variants += dashDeferred.await()
        variants += progressiveDeferred.awaitAll().filterNotNull()
        val verifiedAudios = audioDeferred.awaitAll().filterNotNull()

        val verifiedMp4Audio = verifiedAudios.firstOrNull { it.first.baseMime == "audio/mp4" }
        val verifiedWebmAudio = verifiedAudios.firstOrNull { it.first.baseMime == "audio/webm" }
        val primaryAudio = verifiedMp4Audio ?: verifiedWebmAudio ?: verifiedAudios.firstOrNull()

        // Pair strictly matching container codecs (video/mp4 + audio/mp4, or video/webm + audio/webm)
        val pairedVideos = buildCompatibleAdaptivePairs(
            formats = payload.formats,
            mp4Audio = verifiedMp4Audio,
            webmAudio = verifiedWebmAudio,
            existingProgressiveHeights = variants.filter { !it.isAudioOnly }.map { it.height }.toSet()
        )

        if (pairedVideos.isNotEmpty()) {
            val muxedDeferred = pairedVideos.take(5).map { (vid, audPair) ->
                async {
                    val (audFmt, audBytes) = audPair
                    val vProbe = probeDirectCandidate(vid.url, headers) ?: return@async null
                    val vUrl = vProbe.finalUrl.ifBlank { vid.url }
                    val vBytes = vProbe.totalBytes.takeIf { it > 0L } ?: vid.contentLength
                    val combinedBytes = if (vBytes > 0L && audBytes > 0L) vBytes + audBytes else -1L
                    val tier = ManifestParser.qualityTierLabel(vid.height, vid.bitrateBps)
                    val isWebm = vid.baseMime.contains("webm")
                    ResolvedMediaVariant(
                        id = "yt_mux_${videoId}_${vid.itag}",
                        label = if (isWebm) "$tier (WebM)" else "$tier (MP4)",
                        formatTag = if (isWebm) "WEBM+OPUS MUX" else "MP4+AAC MUX",
                        videoUrl = vUrl,
                        audioUrl = audFmt.url,
                        mimeType = if (isWebm) "video/webm" else "video/mp4",
                        streamKind = StreamKind.DASH_MUXED,
                        height = vid.height,
                        bandwidthBps = vid.bitrateBps + audFmt.bitrateBps,
                        sizeBytes = combinedBytes,
                        isAudioOnly = false,
                        headers = headers,
                        sourcePageUrl = pageUrl
                    )
                }
            }
            variants += muxedDeferred.awaitAll().filterNotNull()
        }

        // Standalone Audio Track (M4A prioritized over WebM)
        if (primaryAudio != null) {
            val (audFmt, audBytes) = primaryAudio
            val ext = if (audFmt.baseMime.contains("webm")) "WebM" else "M4A"
            val kbps = if (audFmt.bitrateBps > 0L) " • ${audFmt.bitrateBps / 1000L}kbps" else ""
            variants += ResolvedMediaVariant(
                id = "yt_audio_${videoId}_${audFmt.itag}",
                label = "Audio Only ($ext$kbps)",
                formatTag = "${ext.uppercase()} AUDIO$kbps",
                videoUrl = audFmt.url,
                mimeType = audFmt.baseMime,
                streamKind = StreamKind.PROGRESSIVE,
                height = 0,
                bandwidthBps = audFmt.bitrateBps,
                sizeBytes = audBytes,
                isAudioOnly = true,
                headers = headers,
                sourcePageUrl = pageUrl
            )
        }

        variants
            .distinctBy { it.label to it.videoUrl }
            .sortedWith(
                compareByDescending<ResolvedMediaVariant> { !it.isAudioOnly }
                    .thenByDescending { it.height }
                    .thenByDescending { it.bandwidthBps }
            )
    }

    private suspend fun probeDirectCandidate(
        url: String,
        headers: Map<String, String>
    ): com.example.download.UrlProbeResult? {
        if (!UrlSecurityValidator.isSafeNetworkTarget(url)) return null
        val probe = runCatching { prober.probe(url, headers) }.getOrNull() ?: return null
        if (probe.error != null || probe.statusCode >= 400) return null
        return probe
    }

    private fun fetchViaPlayerApi(
        videoId: String,
        profile: ClientProfile,
        cfg: YouTubeClientConfig?
    ): ParsedYouTubePlayerPayload? {
        val keyParam = cfg?.apiKey?.takeIf { it.isNotBlank() }?.let { "&key=$it" }.orEmpty()
        val endpoint = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false$keyParam"
        if (!UrlSecurityValidator.isSafeNetworkTarget(endpoint)) return null

        val clientJson = JSONObject().apply {
            put("clientName", profile.clientName)
            put("clientVersion", profile.clientVersion)
            put("hl", "en")
            put("gl", "US")
            cfg?.visitorData?.takeIf { it.isNotBlank() }?.let { put("visitorData", it) }
            profile.extraClientFields.forEach { (k, v) -> put(k, v) }
        }
        val contextJson = JSONObject().apply {
            put("client", clientJson)
            profile.thirdPartyEmbedUrl?.let { embedUrl ->
                put("thirdParty", JSONObject().put("embedUrl", embedUrl))
            }
        }
        val payloadJson = JSONObject().apply {
            put("videoId", videoId)
            put("context", contextJson)
            if (cfg?.sts != null) {
                put(
                    "playbackContext",
                    JSONObject().put(
                        "contentPlaybackContext",
                        JSONObject().put("signatureTimestamp", cfg.sts)
                    )
                )
            }
            put("contentCheckOk", true)
            put("racyCheckOk", true)
        }.toString()

        val reqBuilder = Request.Builder()
            .url(endpoint)
            .post(payloadJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("User-Agent", profile.userAgent)
            .header("Content-Type", "application/json")
            .header("X-YouTube-Client-Name", profile.clientIdHeader)
            .header("X-YouTube-Client-Version", profile.clientVersion)
            .header("Origin", "https://www.youtube.com")
            .header("Referer", profile.thirdPartyEmbedUrl ?: "https://www.youtube.com/watch?v=$videoId")

        cfg?.visitorData?.takeIf { it.isNotBlank() }?.let {
            reqBuilder.header("X-Goog-Visitor-Id", it)
        }

        val body = runCatching {
            metadataClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        }.getOrNull() ?: return null

        return parsePlayerResponseJson(body)
    }

    private fun fetchViaMobileSafariHtml(videoId: String): ParsedYouTubePlayerPayload? {
        val mobileUrl = "https://m.youtube.com/watch?v=$videoId&app=m&has_verified=1&hl=en"
        val html = fetchText(
            mobileUrl,
            mapOf(
                "User-Agent" to com.example.browser.SnifferUrlMatcher.SAFARI_IOS_UA,
                "Accept-Language" to "en-US,en;q=0.9"
            )
        ) ?: return null
        parseClientConfigFromHtml(html)?.let { cachedConfig = it }
        val extractedJson = extractBalancedJsonAfterMarker(html, "ytInitialPlayerResponse")
        if (extractedJson != null) {
            parsePlayerResponseJson(extractedJson)?.let { return it }
        }
        val normalized = html
            .replace("\\/", "/")
            .replace("\\u0026", "&", ignoreCase = true)
            .replace("\\u002F", "/", ignoreCase = true)
            .replace("&amp;", "&")
        val hlsDirect = Regex("https://manifest\\.googlevideo\\.com/api/manifest/hls_variant/[^\"'\\s<>\\\\]+")
            .find(normalized)?.value
            ?.takeIf { UrlSecurityValidator.isSafeExternalHttpUrlSyntaxOnly(it) }
            ?: return null
        return ParsedYouTubePlayerPayload(
            title = "",
            author = "",
            thumbnailUrl = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
            hlsManifestUrl = hlsDirect,
            dashManifestUrl = null,
            formats = emptyList(),
            playabilityStatus = "OK",
            playabilityReason = null
        )
    }

    private fun fetchViaWatchHtml(videoId: String): ParsedYouTubePlayerPayload? {
        val watchUrl = "https://www.youtube.com/watch?v=$videoId&hl=en&bpctr=9999999999&has_verified=1"
        val html = fetchText(
            watchUrl,
            mapOf(
                "User-Agent" to DownloadProber.CHROME_DESKTOP_UA,
                "Accept-Language" to "en-US,en;q=0.9"
            )
        ) ?: return null
        parseClientConfigFromHtml(html)?.let { cachedConfig = it }
        val extractedJson = extractBalancedJsonAfterMarker(html, "ytInitialPlayerResponse") ?: return null
        return parsePlayerResponseJson(extractedJson)
    }

    private fun fetchText(url: String, headers: Map<String, String>): String? {
        if (!UrlSecurityValidator.isSafeNetworkTarget(url)) return null
        return runCatching {
            val b = Request.Builder().url(url).header("Accept", "*/*")
            headers.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) b.header(k, v) }
            metadataClient.newCall(b.build()).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        }.getOrNull()
    }

    private data class ClientProfile(
        val name: String,
        val clientName: String,
        val clientVersion: String,
        val clientIdHeader: String,
        val userAgent: String,
        val sendBrowserOriginHeaders: Boolean,
        val thirdPartyEmbedUrl: String? = null,
        val extraClientFields: Map<String, Any> = emptyMap()
    )

    companion object {
        private const val CONFIG_TTL_MS = 20L * 60L * 1000L

        private const val ANDROID_YT_UA =
            "com.google.android.youtube/20.10.38 (Linux; U; Android 14; en_US) gzip"
        private const val ANDROID_VR_YT_UA =
            "com.google.android.apps.youtube.vr.oculus/1.62.27 (Linux; U; Android 14; eureka-user Build/UP1A.231005.007) gzip"
        private const val IOS_YT_UA =
            "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
        private const val TV_EMBED_UA =
            "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version"

        fun parseClientConfigFromHtml(html: String): YouTubeClientConfig? {
            val apiKey = Regex("\"INNERTUBE_API_KEY\"\\s*:\\s*\"([A-Za-z0-9_-]{20,})\"")
                .find(html)?.groupValues?.getOrNull(1)
            val visitorData = Regex("\"VISITOR_DATA\"\\s*:\\s*\"([A-Za-z0-9_%-]{10,})\"")
                .find(html)?.groupValues?.getOrNull(1)
            val sts = Regex("\"STS\"\\s*:\\s*(\\d+)")
                .find(html)?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (apiKey == null && visitorData == null && sts == null) return null
            return YouTubeClientConfig(
                apiKey = apiKey,
                visitorData = visitorData,
                sts = sts
            )
        }

        fun buildCompatibleAdaptivePairs(
            formats: List<ParsedYouTubeFormat>,
            mp4Audio: Pair<ParsedYouTubeFormat, Long>?,
            webmAudio: Pair<ParsedYouTubeFormat, Long>?,
            existingProgressiveHeights: Set<Int> = emptySet()
        ): List<Pair<ParsedYouTubeFormat, Pair<ParsedYouTubeFormat, Long>>> {
            val candidates = formats
                .filter { !it.isProgressive && !it.isAudioOnly && it.height in 240..2160 }
                .sortedWith(
                    compareByDescending<ParsedYouTubeFormat> { it.baseMime == "video/mp4" }
                        .thenByDescending { it.codecs.contains("avc1", ignoreCase = true) }
                        .thenByDescending { it.height }
                        .thenByDescending { it.bitrateBps }
                )

            val selected = mutableListOf<Pair<ParsedYouTubeFormat, Pair<ParsedYouTubeFormat, Long>>>()
            val seenHeights = existingProgressiveHeights.toMutableSet()
            for (vid in candidates) {
                if (vid.height in seenHeights) continue
                val matchingAudio = when (vid.baseMime) {
                    "video/mp4" -> mp4Audio
                    "video/webm" -> webmAudio
                    else -> null
                } ?: continue
                seenHeights += vid.height
                selected += vid to matchingAudio
            }
            return selected
        }

        fun extractYouTubeVideoId(rawUrl: String): String? {
            val trimmed = rawUrl.trim()
            if (Regex("^[A-Za-z0-9_-]{11}$").matches(trimmed)) return trimmed

            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
            val host = uri.host?.lowercase()?.removePrefix("www.") ?: return null
            val path = uri.path.orEmpty()

            if (host == "youtu.be") {
                val seg = path.trim('/').substringBefore('/')
                return seg.takeIf { Regex("^[A-Za-z0-9_-]{11}$").matches(it) }
            }

            if (host.endsWith("youtube.com") || host.endsWith("youtube-nocookie.com")) {
                val queryV = uri.rawQuery
                    ?.split('&')
                    ?.firstOrNull { it.startsWith("v=") }
                    ?.substringAfter("v=")
                    ?.substringBefore('&')
                if (!queryV.isNullOrBlank() && Regex("^[A-Za-z0-9_-]{11}$").matches(queryV)) {
                    return queryV
                }
                val pathMatch = Regex("^/(?:shorts|embed|live|v)/([A-Za-z0-9_-]{11})(?:[/?#]|$)")
                    .find(path)?.groupValues?.getOrNull(1)
                if (!pathMatch.isNullOrBlank()) return pathMatch
            }
            return null
        }

        fun extractBalancedJsonAfterMarker(html: String, marker: String): String? {
            val markerIdx = html.indexOf(marker)
            if (markerIdx == -1) return null
            val braceStart = html.indexOf('{', markerIdx)
            if (braceStart == -1) return null

            var depth = 0
            var inString = false
            var escaped = false
            val limit = minOf(html.length, braceStart + 650_000)
            for (i in braceStart until limit) {
                val ch = html[i]
                if (escaped) {
                    escaped = false
                    continue
                }
                if (ch == '\\' && inString) {
                    escaped = true
                    continue
                }
                if (ch == '"') {
                    inString = !inString
                    continue
                }
                if (!inString) {
                    if (ch == '{') depth++
                    else if (ch == '}') {
                        depth--
                        if (depth == 0) {
                            return html.substring(braceStart, i + 1)
                        }
                    }
                }
            }
            return null
        }

        fun parsePlayerResponseJson(json: String): ParsedYouTubePlayerPayload? {
            return runCatching {
                val root = JSONObject(json)
                val playability = root.optJSONObject("playabilityStatus")
                val status = playability?.optString("status")?.uppercase()?.ifBlank { "UNKNOWN" } ?: "UNKNOWN"
                val reason = playability?.optString("reason")?.trim()?.ifBlank { null }

                val details = root.optJSONObject("videoDetails")
                val title = details?.optString("title")?.trim().orEmpty()
                val author = details?.optString("author")?.trim().orEmpty()
                val thumbs = details?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
                val thumbUrl = if (thumbs != null && thumbs.length() > 0) {
                    thumbs.optJSONObject(thumbs.length() - 1)?.optString("url")
                        ?.takeIf { UrlSecurityValidator.isSafeExternalHttpUrlSyntaxOnly(it) }
                } else null

                val streaming = root.optJSONObject("streamingData")
                val hlsUrl = streaming?.optString("hlsManifestUrl")?.trim()
                    ?.takeIf { it.isNotBlank() && UrlSecurityValidator.isSafeExternalHttpUrlSyntaxOnly(it) }
                val dashUrl = streaming?.optString("dashManifestUrl")?.trim()
                    ?.takeIf { it.isNotBlank() && UrlSecurityValidator.isSafeExternalHttpUrlSyntaxOnly(it) }

                val formats = mutableListOf<ParsedYouTubeFormat>()
                parseFormatsArray(streaming?.optJSONArray("formats"), isProgressive = true, out = formats)
                parseFormatsArray(streaming?.optJSONArray("adaptiveFormats"), isProgressive = false, out = formats)

                ParsedYouTubePlayerPayload(
                    title = title,
                    author = author,
                    thumbnailUrl = thumbUrl,
                    hlsManifestUrl = hlsUrl,
                    dashManifestUrl = dashUrl,
                    formats = formats,
                    playabilityStatus = status,
                    playabilityReason = reason
                )
            }.getOrNull()
        }

        private fun parseFormatsArray(
            array: JSONArray?,
            isProgressive: Boolean,
            out: MutableList<ParsedYouTubeFormat>
        ) {
            if (array == null) return
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                // Never attempt cipher/signature decoding or DRM-protected streams
                if (obj.has("signatureCipher") || obj.has("cipher") || obj.has("drmFamilies")) continue
                val directUrl = obj.optString("url").trim()
                if (directUrl.isBlank()) continue
                if (!UrlSecurityValidator.isSafeExternalHttpUrlSyntaxOnly(directUrl)) continue

                val fullMime = obj.optString("mimeType").trim()
                val baseMime = fullMime.substringBefore(';').trim().lowercase()
                if (!baseMime.startsWith("video/") && !baseMime.startsWith("audio/")) continue

                val codecs = Regex("codecs=\"([^\"]+)\"", RegexOption.IGNORE_CASE)
                    .find(fullMime)?.groupValues?.getOrNull(1).orEmpty()

                val isAudio = baseMime.startsWith("audio/")
                out += ParsedYouTubeFormat(
                    itag = obj.optInt("itag", i),
                    url = directUrl,
                    mimeType = fullMime,
                    baseMime = baseMime,
                    codecs = codecs,
                    height = obj.optInt("height", 0),
                    width = obj.optInt("width", 0),
                    bitrateBps = obj.optLong("bitrate", 0L),
                    contentLength = obj.optString("contentLength").toLongOrNull() ?: obj.optLong("contentLength", -1L),
                    qualityLabel = obj.optString("qualityLabel").trim(),
                    isProgressive = isProgressive,
                    isAudioOnly = isAudio
                )
            }
        }
    }
}
