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
    val formats: List<ParsedYouTubeFormat>,
    val playabilityStatus: String,
    val playabilityReason: String?
)

/**
 * Resolves strictly unencrypted, non-DRM, non-ciphered public streams from YouTube metadata
 * endpoints without performing any signature decryption or DRM bypass.
 */
class YouTubePublicStreamExtractor(
    private val client: OkHttpClient = DownloadProber.defaultOkHttpClient(),
    private val prober: DownloadProber = DownloadProber(client)
) {

    suspend fun extractPublicStreams(videoUrlOrId: String): YouTubePublicStreamResult? {
        val videoId = extractYouTubeVideoId(videoUrlOrId) ?: return null

        val strategies = listOf(
            ClientProfile(
                name = "ANDROID",
                clientName = "ANDROID",
                clientVersion = "19.29.37",
                clientIdHeader = "3",
                userAgent = ANDROID_YT_UA,
                extraClientFields = mapOf("androidSdkVersion" to 30)
            ),
            ClientProfile(
                name = "ANDROID_VR",
                clientName = "ANDROID_VR",
                clientVersion = "1.56.21",
                clientIdHeader = "28",
                userAgent = ANDROID_VR_YT_UA,
                extraClientFields = mapOf(
                    "deviceMake" to "Oculus",
                    "deviceModel" to "Quest 3",
                    "osName" to "Android",
                    "osVersion" to "12L",
                    "androidSdkVersion" to 32
                )
            ),
            ClientProfile(
                name = "IOS",
                clientName = "IOS",
                clientVersion = "19.29.1",
                clientIdHeader = "5",
                userAgent = IOS_YT_UA,
                extraClientFields = mapOf("deviceMake" to "Apple", "deviceModel" to "iPhone16,2")
            )
        )

        var bestMetaTitle = ""
        var bestMetaAuthor = ""
        var bestMetaThumb: String? = null
        var lastReason: String? = null

        for (profile in strategies) {
            val payload = fetchViaPlayerApi(videoId, profile) ?: continue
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

            val headers = mapOf(
                "User-Agent" to profile.userAgent,
                "Origin" to "https://www.youtube.com",
                "Referer" to "https://www.youtube.com/watch?v=$videoId"
            )
            val verifiedVariants = verifyAndBuildVariants(videoId, payload, headers)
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

        // Fallback strategy: parse embedded public ytInitialPlayerResponse from watch HTML for plain URLs only
        val htmlPayload = fetchViaWatchHtml(videoId)
        if (htmlPayload != null) {
            if (bestMetaTitle.isBlank()) bestMetaTitle = htmlPayload.title
            if (bestMetaAuthor.isBlank()) bestMetaAuthor = htmlPayload.author
            if (bestMetaThumb == null) bestMetaThumb = htmlPayload.thumbnailUrl
            if (htmlPayload.playabilityStatus == "OK") {
                val headers = mapOf(
                    "User-Agent" to DownloadProber.CHROME_DESKTOP_UA,
                    "Referer" to "https://www.youtube.com/watch?v=$videoId"
                )
                val verified = verifyAndBuildVariants(videoId, htmlPayload, headers)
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

    private suspend fun verifyAndBuildVariants(
        videoId: String,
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
                    headers = headers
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
            val muxedDeferred = pairedVideos.take(4).map { (vid, audPair) ->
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
                        headers = headers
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
                headers = headers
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
        profile: ClientProfile
    ): ParsedYouTubePlayerPayload? {
        val endpoint = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"
        if (!UrlSecurityValidator.isSafeNetworkTarget(endpoint)) return null

        val clientJson = JSONObject().apply {
            put("clientName", profile.clientName)
            put("clientVersion", profile.clientVersion)
            put("hl", "en")
            put("gl", "US")
            profile.extraClientFields.forEach { (k, v) -> put(k, v) }
        }
        val payloadJson = JSONObject().apply {
            put("videoId", videoId)
            put("context", JSONObject().put("client", clientJson))
            put("contentCheckOk", true)
            put("racyCheckOk", true)
        }.toString()

        val req = Request.Builder()
            .url(endpoint)
            .post(payloadJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("User-Agent", profile.userAgent)
            .header("Content-Type", "application/json")
            .header("X-YouTube-Client-Name", profile.clientIdHeader)
            .header("X-YouTube-Client-Version", profile.clientVersion)
            .header("Origin", "https://www.youtube.com")
            .header("Referer", "https://www.youtube.com/watch?v=$videoId")
            .build()

        val body = runCatching {
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        }.getOrNull() ?: return null

        return parsePlayerResponseJson(body)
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
        val extractedJson = extractBalancedJsonAfterMarker(html, "ytInitialPlayerResponse") ?: return null
        return parsePlayerResponseJson(extractedJson)
    }

    private fun fetchText(url: String, headers: Map<String, String>): String? {
        if (!UrlSecurityValidator.isSafeNetworkTarget(url)) return null
        return runCatching {
            val b = Request.Builder().url(url).header("Accept", "*/*")
            headers.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) b.header(k, v) }
            client.newCall(b.build()).execute().use { resp ->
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
        val extraClientFields: Map<String, Any> = emptyMap()
    )

    companion object {
        private const val ANDROID_YT_UA =
            "com.google.android.youtube/19.29.37 (Linux; U; Android 11; en_US) gzip"
        private const val ANDROID_VR_YT_UA =
            "com.google.android.apps.youtube.vr.oculus/1.56.21 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
        private const val IOS_YT_UA =
            "com.google.ios.youtube/19.29.1 (iPhone16,2; U; CPU iOS 17_5_1 like Mac OS X;)"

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

                val formats = mutableListOf<ParsedYouTubeFormat>()
                parseFormatsArray(streaming?.optJSONArray("formats"), isProgressive = true, out = formats)
                parseFormatsArray(streaming?.optJSONArray("adaptiveFormats"), isProgressive = false, out = formats)

                ParsedYouTubePlayerPayload(
                    title = title,
                    author = author,
                    thumbnailUrl = thumbUrl,
                    hlsManifestUrl = hlsUrl,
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
