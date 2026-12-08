package com.example.media

import com.example.security.UrlSecurityValidator
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.net.URI
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

enum class StreamKind {
    PROGRESSIVE,
    HLS,
    DASH_MUXED
}

data class ResolvedMediaVariant(
    val id: String,
    val label: String,
    val formatTag: String,
    val videoUrl: String,
    val audioUrl: String? = null,
    val mimeType: String,
    val streamKind: StreamKind = StreamKind.PROGRESSIVE,
    val height: Int = 0,
    val bandwidthBps: Long = 0L,
    val sizeBytes: Long = -1L,
    val isAudioOnly: Boolean = false,
    val headers: Map<String, String> = emptyMap(),
    val sourcePageUrl: String? = null
)

data class HlsMediaPlaylist(
    val playlistUrl: String,
    val initSegmentUrl: String? = null,
    val segments: List<HlsSegmentEntry> = emptyList(),
    val encryptionMethod: String = "NONE",
    val keyUrl: String? = null,
    val keyIvHex: String? = null,
    val hasUnsupportedDrm: Boolean = false
)

data class HlsSegmentEntry(
    val index: Int,
    val url: String,
    val durationSec: Double
)

object ManifestParser {

    fun isHlsMasterPlaylist(content: String): Boolean =
        content.contains("#EXT-X-STREAM-INF", ignoreCase = true)

    fun isHlsMediaPlaylist(content: String): Boolean =
        content.contains("#EXTINF:", ignoreCase = true) ||
            content.contains("#EXT-X-TARGETDURATION", ignoreCase = true)

    fun parseHlsMasterPlaylist(
        playlistUrl: String,
        content: String,
        headers: Map<String, String> = emptyMap()
    ): List<ResolvedMediaVariant> {
        val lines = content.lines().map { it.trim() }
        val audioGroups = mutableMapOf<String, String>()

        // Pass 1: Extract #EXT-X-MEDIA TYPE=AUDIO renditions
        for (line in lines) {
            if (!line.startsWith("#EXT-X-MEDIA:", ignoreCase = true)) continue
            val attrs = parseAttributes(line.substringAfter(':'))
            if (attrs["TYPE"].equals("AUDIO", ignoreCase = true)) {
                val groupId = attrs["GROUP-ID"].orEmpty()
                val uri = attrs["URI"].orEmpty()
                if (groupId.isNotBlank() && uri.isNotBlank() && !audioGroups.containsKey(groupId)) {
                    audioGroups[groupId] = resolveRelativeUrl(playlistUrl, uri)
                }
            }
        }

        val variants = mutableListOf<ResolvedMediaVariant>()
        var idx = 0
        while (idx < lines.size) {
            val line = lines[idx]
            if (line.startsWith("#EXT-X-STREAM-INF:", ignoreCase = true)) {
                val attrs = parseAttributes(line.substringAfter(':'))
                var nextIdx = idx + 1
                while (nextIdx < lines.size && (lines[nextIdx].isBlank() || lines[nextIdx].startsWith("#"))) {
                    nextIdx++
                }
                if (nextIdx < lines.size) {
                    val rawUri = lines[nextIdx]
                    val resolvedVideoUrl = resolveRelativeUrl(playlistUrl, rawUri)
                    if (resolvedVideoUrl.isNotBlank()) {
                        val resolution = attrs["RESOLUTION"].orEmpty()
                        val height = resolution.substringAfter('x', "").toIntOrNull()
                            ?: resolution.substringAfter('X', "").toIntOrNull()
                            ?: inferHeightFromBandwidth(attrs["BANDWIDTH"]?.toLongOrNull() ?: 0L)
                        val bandwidth = attrs["BANDWIDTH"]?.toLongOrNull() ?: 0L
                        val audioGroup = attrs["AUDIO"].orEmpty()
                        val audioUrl = audioGroups[audioGroup] ?: audioGroups.values.firstOrNull()
                        val tierLabel = qualityTierLabel(height, bandwidth)
                        val bitrateKbps = if (bandwidth > 0L) " • ${bandwidth / 1000L}kbps" else ""

                        variants += ResolvedMediaVariant(
                            id = "hls_${variants.size}_$height",
                            label = "$tierLabel (MP4)",
                            formatTag = "HLS->MP4$bitrateKbps",
                            videoUrl = resolvedVideoUrl,
                            audioUrl = audioUrl,
                            mimeType = "video/mp4",
                            streamKind = StreamKind.HLS,
                            height = height,
                            bandwidthBps = bandwidth,
                            sizeBytes = -1L,
                            isAudioOnly = false,
                            headers = headers
                        )
                    }
                }
                idx = nextIdx
            }
            idx++
        }

        // Offer audio-only extraction option for HLS streams
        val primaryAudio = audioGroups.values.firstOrNull()
        val bestStream = variants.maxByOrNull { it.height * 1000L + it.bandwidthBps }
        if (primaryAudio != null) {
            variants += ResolvedMediaVariant(
                id = "hls_audio_group",
                label = "Audio Track (M4A)",
                formatTag = "HLS AUDIO • AAC",
                videoUrl = primaryAudio,
                mimeType = "audio/mp4",
                streamKind = StreamKind.HLS,
                height = 0,
                bandwidthBps = 128_000L,
                isAudioOnly = true,
                headers = headers
            )
        } else if (bestStream != null) {
            variants += ResolvedMediaVariant(
                id = "hls_audio_extract",
                label = "Audio Only (Extract M4A)",
                formatTag = "ON-DEVICE AAC EXTRACT",
                videoUrl = bestStream.videoUrl,
                mimeType = "audio/mp4",
                streamKind = StreamKind.HLS,
                height = 0,
                bandwidthBps = 128_000L,
                isAudioOnly = true,
                headers = headers
            )
        }

        return variants
            .distinctBy { it.label to it.videoUrl }
            .sortedWith(compareByDescending<ResolvedMediaVariant> { !it.isAudioOnly }.thenByDescending { it.height }.thenByDescending { it.bandwidthBps })
    }

    fun parseHlsMediaPlaylist(
        playlistUrl: String,
        content: String
    ): HlsMediaPlaylist {
        val lines = content.lines().map { it.trim() }
        val segments = mutableListOf<HlsSegmentEntry>()
        var initUrl: String? = null
        var pendingDuration = 0.0
        var encMethod = "NONE"
        var keyUrl: String? = null
        var keyIvHex: String? = null
        var unsupportedDrm = false

        for (line in lines) {
            if (line.isBlank()) continue
            when {
                line.startsWith("#EXT-X-MAP:", ignoreCase = true) -> {
                    val attrs = parseAttributes(line.substringAfter(':'))
                    val uri = attrs["URI"].orEmpty()
                    if (uri.isNotBlank()) {
                        initUrl = resolveRelativeUrl(playlistUrl, uri).ifBlank { null }
                    }
                }
                line.startsWith("#EXT-X-KEY:", ignoreCase = true) -> {
                    val attrs = parseAttributes(line.substringAfter(':'))
                    val method = attrs["METHOD"]?.uppercase().orEmpty()
                    if (method.isNotBlank() && method != "NONE") {
                        encMethod = method
                        if (method == "AES-128") {
                            val uri = attrs["URI"].orEmpty()
                            if (uri.isNotBlank()) {
                                keyUrl = resolveRelativeUrl(playlistUrl, uri).ifBlank { null }
                            }
                            keyIvHex = attrs["IV"]
                        } else {
                            unsupportedDrm = true
                        }
                    }
                }
                line.startsWith("#EXTINF:", ignoreCase = true) -> {
                    pendingDuration = line.substringAfter(':').substringBefore(',').toDoubleOrNull() ?: 0.0
                }
                line.startsWith("#") -> Unit
                else -> {
                    val resolvedSeg = resolveRelativeUrl(playlistUrl, line)
                    if (resolvedSeg.isNotBlank()) {
                        segments += HlsSegmentEntry(
                            index = segments.size,
                            url = resolvedSeg,
                            durationSec = pendingDuration
                        )
                    }
                    pendingDuration = 0.0
                }
            }
        }

        return HlsMediaPlaylist(
            playlistUrl = playlistUrl,
            initSegmentUrl = initUrl,
            segments = segments,
            encryptionMethod = encMethod,
            keyUrl = keyUrl,
            keyIvHex = keyIvHex,
            hasUnsupportedDrm = unsupportedDrm
        )
    }

    fun parseDashManifest(
        mpdUrl: String,
        xmlContent: String,
        headers: Map<String, String> = emptyMap()
    ): List<ResolvedMediaVariant> {
        return runCatching {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = false
                isExpandEntityReferences = false
                isXIncludeAware = false
                runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
                runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
                runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
                runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
                runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
            }
            val builder = factory.newDocumentBuilder()
            val doc = builder.parse(ByteArrayInputStream(xmlContent.toByteArray(Charsets.UTF_8)))

            val mpdBaseUrl = doc.documentElement.childElements("BaseURL").firstOrNull()?.textContent?.trim()
                ?.let { resolveRelativeUrl(mpdUrl, it) }?.ifBlank { null } ?: mpdUrl

            val videoReps = mutableListOf<DashRep>()
            val audioReps = mutableListOf<DashRep>()

            val periods = doc.getElementsByTagName("Period")
            for (p in 0 until periods.length) {
                val periodEl = periods.item(p) as? Element ?: continue
                val periodBase = periodEl.childElements("BaseURL").firstOrNull()?.textContent?.trim()
                    ?.let { resolveRelativeUrl(mpdBaseUrl, it) }?.ifBlank { null } ?: mpdBaseUrl

                val adaptations = periodEl.childElements("AdaptationSet")
                for (a in adaptations) {
                    val setMime = a.getAttribute("mimeType").lowercase()
                    val setContentType = a.getAttribute("contentType").lowercase()
                    val setBase = a.childElements("BaseURL").firstOrNull()?.textContent?.trim()
                        ?.let { resolveRelativeUrl(periodBase, it) }?.ifBlank { null } ?: periodBase

                    for (rep in a.childElements("Representation")) {
                        val repMime = rep.getAttribute("mimeType").lowercase().ifBlank { setMime }
                        val repBase = rep.childElements("BaseURL").firstOrNull()?.textContent?.trim()
                            ?.let { resolveRelativeUrl(setBase, it) }?.takeIf { it.isNotBlank() } ?: continue
                        val height = rep.getAttribute("height").toIntOrNull() ?: 0
                        val bw = rep.getAttribute("bandwidth").toLongOrNull() ?: 0L
                        val isAudio = repMime.startsWith("audio/") || setContentType == "audio"
                        val isVideo = repMime.startsWith("video/") || setContentType == "video" || height > 0
                        val entry = DashRep(url = repBase, mimeType = repMime.ifBlank { if (isAudio) "audio/mp4" else "video/mp4" }, height = height, bandwidth = bw)
                        if (isAudio) audioReps += entry else if (isVideo) videoReps += entry
                    }
                }
            }

            val bestAudio = audioReps.maxByOrNull { it.bandwidth }
            val result = mutableListOf<ResolvedMediaVariant>()

            videoReps
                .sortedWith(compareByDescending<DashRep> { it.height }.thenByDescending { it.bandwidth })
                .forEachIndexed { i, v ->
                    val tier = qualityTierLabel(v.height, v.bandwidth)
                    val hasSeparateAudio = bestAudio != null && bestAudio.url != v.url
                    result += ResolvedMediaVariant(
                        id = "dash_v_${i}_${v.height}",
                        label = "$tier (MP4)",
                        formatTag = if (hasSeparateAudio) "DASH MUXED MP4" else "DASH DIRECT",
                        videoUrl = v.url,
                        audioUrl = if (hasSeparateAudio) bestAudio?.url else null,
                        mimeType = "video/mp4",
                        streamKind = if (hasSeparateAudio) StreamKind.DASH_MUXED else StreamKind.PROGRESSIVE,
                        height = v.height,
                        bandwidthBps = v.bandwidth,
                        isAudioOnly = false,
                        headers = headers
                    )
                }

            bestAudio?.let { a ->
                result += ResolvedMediaVariant(
                    id = "dash_audio",
                    label = "Audio Track (${if (a.mimeType.contains("webm")) "WebM" else "M4A"})",
                    formatTag = "DASH AUDIO • ${a.bandwidth / 1000L}kbps",
                    videoUrl = a.url,
                    mimeType = a.mimeType,
                    streamKind = StreamKind.PROGRESSIVE,
                    height = 0,
                    bandwidthBps = a.bandwidth,
                    isAudioOnly = true,
                    headers = headers
                )
            }
            result.distinctBy { it.label to it.videoUrl }
        }.getOrDefault(emptyList())
    }

    fun resolveRelativeUrl(baseUrl: String, relative: String): String {
        val trimmed = relative.trim()
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            return if (UrlSecurityValidator.isSafeExternalHttpUrlSyntaxOnly(trimmed)) trimmed else ""
        }
        val resolved = runCatching {
            URI(baseUrl).resolve(trimmed).toString()
        }.getOrDefault("")
        return if (UrlSecurityValidator.isSafeExternalHttpUrlSyntaxOnly(resolved)) resolved else ""
    }

    fun qualityTierLabel(height: Int, bandwidthBps: Long): String = when {
        height >= 2160 -> "2160p 4K"
        height >= 1440 -> "1440p QHD"
        height >= 1080 -> "1080p Full HD"
        height >= 720 -> "720p HD"
        height >= 480 -> "480p SD"
        height >= 360 -> "360p Compact"
        height > 0 -> "${height}p"
        bandwidthBps >= 2_500_000L -> "1080p High"
        bandwidthBps >= 1_200_000L -> "720p Medium"
        bandwidthBps >= 500_000L -> "360p Fast"
        else -> "Auto Stream"
    }

    private fun inferHeightFromBandwidth(bw: Long): Int = when {
        bw >= 3_500_000L -> 1080
        bw >= 1_500_000L -> 720
        bw >= 800_000L -> 480
        bw > 0L -> 360
        else -> 0
    }

    private fun parseAttributes(raw: String): Map<String, String> {
        val map = mutableMapOf<String, String>()
        val regex = Regex("([A-Z0-9-]+)=(\"[^\"]*\"|[^,]*)")
        regex.findAll(raw).forEach { match ->
            val key = match.groupValues[1].uppercase()
            val value = match.groupValues[2].trim().trim('"')
            map[key] = value
        }
        return map
    }

    private fun Element.childElements(tagName: String): List<Element> {
        val out = mutableListOf<Element>()
        val children = childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node is Element && node.tagName == tagName) {
                out += node
            }
        }
        return out
    }

    private data class DashRep(
        val url: String,
        val mimeType: String,
        val height: Int,
        val bandwidth: Long
    )
}
