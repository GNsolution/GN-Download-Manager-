package com.example.data.feed

import com.example.download.DownloadProber
import com.example.media.StreamKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

enum class DiscoverCategory(val label: String, val archiveQuery: String) {
    FOR_YOU("FOR YOU", "mediatype:(movies OR audio) AND format:(MPEG4 OR MP3 OR \"VBR MP3\") AND NOT access-restricted-item:true"),
    YOUTUBE("YOUTUBE", "mediatype:(movies OR audio) AND format:(MPEG4 OR MP3 OR \"VBR MP3\") AND NOT access-restricted-item:true"),
    FEATURED("FEATURED", "mediatype:(movies) AND format:(MPEG4 OR \"h.264\") AND NOT access-restricted-item:true"),
    MUSIC("MUSIC", "mediatype:(audio) AND collection:(opensource_audio OR netlabels OR audio_music) AND format:(MP3 OR \"VBR MP3\") AND NOT access-restricted-item:true"),
    MOVIES("MOVIES", "collection:(feature_films OR sci_fi_horror OR classic_tv) AND mediatype:(movies) AND format:(MPEG4 OR \"h.264\") AND NOT access-restricted-item:true"),
    CLIPS("CLIPS", "collection:(opensource_movies OR animationandcartoons) AND mediatype:(movies) AND format:(MPEG4 OR \"h.264\") AND NOT access-restricted-item:true"),
    AUDIO("AUDIO", "mediatype:(audio) AND format:(MP3 OR \"VBR MP3\" OR \"MPEG-4 Audio\") AND NOT access-restricted-item:true")
}

data class MediaDownloadOption(
    val id: String,
    val label: String,
    val formatTag: String,
    val url: String,
    val mimeType: String,
    val sizeBytes: Long,
    val isAudioOnly: Boolean,
    val qualityRank: Int,
    val audioUrl: String? = null,
    val streamKind: StreamKind = StreamKind.PROGRESSIVE,
    val headers: Map<String, String> = emptyMap()
)

data class DiscoverMediaItem(
    val id: String,
    val title: String,
    val creator: String,
    val thumbnailUrl: String,
    val durationLabel: String,
    val viewsLabel: String,
    val mediaTypeLabel: String,
    val isAudioOnly: Boolean,
    val directMediaUrl: String? = null,
    val directOptions: List<MediaDownloadOption> = emptyList(),
    val archiveIdentifier: String? = null,
    val youtubeVideoId: String? = null,
    val interestTag: String? = null,
    val sourcePageUrl: String? = null
)

data class ResolvedPlaybackMedia(
    val title: String,
    val subtitle: String,
    val url: String,
    val mimeType: String,
    val isAudioOnly: Boolean,
    val qualityOptions: List<MediaDownloadOption> = emptyList(),
    val headers: Map<String, String> = emptyMap(),
    val thumbnailUrl: String? = null,
    val sourcePageUrl: String? = null
)

class OpenMediaFeedRepository(
    private val client: OkHttpClient = DownloadProber.defaultOkHttpClient(),
    private val prober: DownloadProber = DownloadProber(client)
) {
    private val optionsCache = ConcurrentHashMap<String, List<MediaDownloadOption>>()
    private val playbackCache = ConcurrentHashMap<String, ResolvedPlaybackMedia>()
    private val youtubeProvider = YouTubePublicFeedProvider(client)
    private val youtubeExtractor = YouTubePublicStreamExtractor(client, prober)

    suspend fun fetchYouTubeRecommendations(
        category: DiscoverCategory,
        searchQuery: String,
        interestProfile: InterestProfile = InterestProfile(),
        limit: Int = 10
    ): List<DiscoverMediaItem> = youtubeProvider.fetchRecommendations(
        category = category,
        searchQuery = searchQuery,
        interestProfile = interestProfile,
        limit = limit
    )

    suspend fun fetchFeed(
        category: DiscoverCategory,
        searchQuery: String,
        interestProfile: InterestProfile = InterestProfile(),
        page: Int = 1
    ): List<DiscoverMediaItem> = withContext(Dispatchers.IO) {
        if (category == DiscoverCategory.YOUTUBE) {
            return@withContext youtubeProvider.fetchRecommendations(
                category = category,
                searchQuery = searchQuery,
                interestProfile = interestProfile,
                limit = 16
            )
        }

        val curated = if (page == 1) curatedItemsFor(category, searchQuery, interestProfile) else emptyList()

        val (wikimediaItems, archiveItems) = coroutineScope {
            val wikiDeferred = async {
                runCatching { fetchWikimediaItems(category, searchQuery, interestProfile, page) }
                    .getOrDefault(emptyList())
            }
            val archiveDeferred = async {
                runCatching { fetchArchiveItems(category, searchQuery, interestProfile, page) }
                    .getOrDefault(emptyList())
            }
            wikiDeferred.await() to archiveDeferred.await()
        }

        val combined = buildList {
            if (curated.isNotEmpty()) {
                addAll(curated.take(3))
            }
            val maxInterleave = maxOf(wikimediaItems.size, archiveItems.size)
            for (i in 0 until maxInterleave) {
                if (i < wikimediaItems.size) add(wikimediaItems[i])
                if (i < archiveItems.size) add(archiveItems[i])
            }
            if (curated.size > 3) {
                addAll(curated.drop(3))
            }
        }
        combined.distinctBy { it.id }
    }

    private fun fetchWikimediaItems(
        category: DiscoverCategory,
        searchQuery: String,
        interestProfile: InterestProfile,
        page: Int
    ): List<DiscoverMediaItem> {
        val isAudioTab = category == DiscoverCategory.MUSIC || category == DiscoverCategory.AUDIO
        val fileTypeToken = if (isAudioTab) "filetype:audio" else "filetype:video"
        val topicTerm = when {
            searchQuery.isNotBlank() -> searchQuery.trim()
            category == DiscoverCategory.FOR_YOU && interestProfile.topKeywords.isNotEmpty() ->
                interestProfile.topKeywords.first()
            category == DiscoverCategory.MOVIES -> "film"
            category == DiscoverCategory.CLIPS -> "nature"
            isAudioTab -> "music"
            else -> "earth"
        }
        val query = "$topicTerm $fileTypeToken"
        val encodedQ = URLEncoder.encode(query, "UTF-8")
        val offset = ((page - 1).coerceAtLeast(0)) * 10
        val apiUrl =
            "https://commons.wikimedia.org/w/api.php?action=query&generator=search" +
                "&gsrnamespace=6&gsrsearch=$encodedQ&gsrlimit=10&gsroffset=$offset" +
                "&prop=imageinfo&iiprop=url|mime|size|extmetadata|thumburl&iiurlwidth=640&format=json"

        val req = Request.Builder()
            .url(apiUrl)
            .header("User-Agent", WIKIMEDIA_UA)
            .header("Accept", "application/json")
            .build()

        return client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use emptyList()
            val root = JSONObject(resp.body?.string().orEmpty())
            val pages = root.optJSONObject("query")?.optJSONObject("pages") ?: return@use emptyList()

            val items = mutableListOf<DiscoverMediaItem>()
            val keys = pages.keys()
            while (keys.hasNext()) {
                val pageKey = keys.next()
                val pageObj = pages.optJSONObject(pageKey) ?: continue
                val titleRaw = pageObj.optString("title").removePrefix("File:")
                val infoArr = pageObj.optJSONArray("imageinfo") ?: continue
                val info = infoArr.optJSONObject(0) ?: continue
                val mediaUrl = info.optString("url").trim()
                if (!mediaUrl.startsWith("http")) continue
                val mime = info.optString("mime").lowercase()
                val isVideo = mime.startsWith("video/") && (mime.contains("mp4") || mime.contains("webm"))
                val isAudio = mime.startsWith("audio/") && (mime.contains("mpeg") || mime.contains("mp4") || mime.contains("ogg"))
                if (!isVideo && !isAudio) continue

                val size = info.optLong("size", -1L)
                if (size > 250L * 1024L * 1024L) continue

                val thumb = info.optString("thumburl").takeIf { it.startsWith("http") }
                    ?: "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/images/ForBiggerBlazes.jpg"
                val extMeta = info.optJSONObject("extmetadata")
                val artistRaw = extMeta?.optJSONObject("Artist")?.optString("value").orEmpty()
                val creator = artistRaw.replace(Regex("<[^>]*>"), "").trim()
                    .take(40)
                    .ifBlank { "Wikimedia Commons" }
                val cleanTitle = titleRaw.substringBeforeLast('.').replace('_', ' ').trim()
                    .ifBlank { "Open Media Stream" }
                val wikiPage = info.optString("descriptionurl").takeIf { it.startsWith("http") }

                val label = if (isAudio) "Audio (${mime.substringAfter('/').uppercase()})" else "Direct Stream (${mime.substringAfter('/').uppercase()})"
                val option = MediaDownloadOption(
                    id = "wiki_$pageKey",
                    label = label,
                    formatTag = mime.uppercase(),
                    url = mediaUrl,
                    mimeType = mime,
                    sizeBytes = size,
                    isAudioOnly = isAudio,
                    qualityRank = if (isAudio) 128 else 720
                )

                items += DiscoverMediaItem(
                    id = "wiki_$pageKey",
                    title = cleanTitle,
                    creator = creator,
                    thumbnailUrl = thumb,
                    durationLabel = if (isAudio) "AUDIO" else "STREAM",
                    viewsLabel = "Open CC",
                    mediaTypeLabel = if (isAudio) mime.substringAfter('/').uppercase() else "HD STREAM",
                    isAudioOnly = isAudio,
                    directMediaUrl = mediaUrl,
                    directOptions = listOf(option),
                    interestTag = if (category == DiscoverCategory.FOR_YOU && interestProfile.topKeywords.isNotEmpty()) {
                        interestProfile.topKeywords.first()
                    } else null,
                    sourcePageUrl = wikiPage
                )
            }
            items
        }
    }

    private fun fetchArchiveItems(
        category: DiscoverCategory,
        searchQuery: String,
        interestProfile: InterestProfile,
        page: Int
    ): List<DiscoverMediaItem> {
        val liveQuery = buildArchiveQuery(category, searchQuery, interestProfile)
        val encodedQ = URLEncoder.encode(liveQuery, "UTF-8")
        val apiUrl =
            "https://archive.org/advancedsearch.php?q=$encodedQ" +
                "&fl[]=identifier,title,creator,downloads,mediatype,access-restricted-item" +
                "&sort[]=downloads+desc&rows=12&page=$page&output=json"

        val req = Request.Builder()
            .url(apiUrl)
            .header("User-Agent", DownloadProber.DESKTOP_UA)
            .build()

        return client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use emptyList()
            val bodyStr = resp.body?.string().orEmpty()
            val docs = JSONObject(bodyStr)
                .optJSONObject("response")
                ?.optJSONArray("docs") ?: return@use emptyList()

            buildList {
                for (i in 0 until docs.length()) {
                    val obj = docs.optJSONObject(i) ?: continue
                    if (obj.optString("access-restricted-item").equals("true", ignoreCase = true)) {
                        continue
                    }
                    val identifier = obj.optString("identifier").trim()
                    if (identifier.isBlank()) continue
                    val title = extractStringField(obj, "title", identifier)
                    val creator = extractStringField(obj, "creator", "Internet Archive")
                    val downloads = obj.optLong("downloads", 0L)
                    val mediaType = obj.optString("mediatype", "movies")
                    val isAudio = mediaType.equals("audio", ignoreCase = true)
                    val matchedTag = interestProfile.topKeywords.firstOrNull { kw ->
                        title.contains(kw, ignoreCase = true)
                    }

                    add(
                        DiscoverMediaItem(
                            id = "ia_$identifier",
                            title = title,
                            creator = creator,
                            thumbnailUrl = "https://archive.org/services/img/$identifier",
                            durationLabel = if (isAudio) "AUDIO" else "MULTI-RES",
                            viewsLabel = formatCompactCount(downloads),
                            mediaTypeLabel = if (isAudio) "MP3 / M4A" else "MP4 HD/SD",
                            isAudioOnly = isAudio,
                            archiveIdentifier = identifier,
                            interestTag = matchedTag ?: if (category == DiscoverCategory.FOR_YOU && interestProfile.topKeywords.isNotEmpty()) {
                                interestProfile.topKeywords.first()
                            } else null,
                            sourcePageUrl = "https://archive.org/details/$identifier"
                        )
                    )
                }
            }
        }
    }

    suspend fun resolveDownloadOptions(item: DiscoverMediaItem): List<MediaDownloadOption> =
        withContext(Dispatchers.IO) {
            optionsCache[item.id]?.let { return@withContext it }

            if (item.directOptions.isNotEmpty()) {
                val resolved = item.directOptions.map { opt ->
                    if (opt.sizeBytes > 0L) opt else {
                        val probedSize = runCatching { prober.probe(opt.url).totalBytes }.getOrDefault(-1L)
                        opt.copy(sizeBytes = probedSize)
                    }
                }
                optionsCache[item.id] = resolved
                return@withContext resolved
            }

            if (!item.directMediaUrl.isNullOrBlank()) {
                val probed = runCatching { prober.probe(item.directMediaUrl) }.getOrNull()
                val mime = probed?.mimeType ?: if (item.isAudioOnly) "audio/mpeg" else "video/mp4"
                val size = probed?.totalBytes ?: -1L
                val single = listOf(
                    MediaDownloadOption(
                        id = "${item.id}_primary",
                        label = if (item.isAudioOnly) "Original Audio" else "720p HD Video (MP4)",
                        formatTag = item.mediaTypeLabel,
                        url = item.directMediaUrl,
                        mimeType = mime,
                        sizeBytes = size,
                        isAudioOnly = item.isAudioOnly,
                        qualityRank = 720
                    )
                )
                optionsCache[item.id] = single
                return@withContext single
            }

            if (item.youtubeVideoId != null) {
                val ytStreams = runCatching {
                    youtubeExtractor.extractPublicStreams("https://www.youtube.com/watch?v=${item.youtubeVideoId}")
                }.getOrNull()
                if (ytStreams != null && ytStreams.variants.isNotEmpty()) {
                    val mapped = ytStreams.variants.map { v ->
                        MediaDownloadOption(
                            id = v.id,
                            label = v.label,
                            formatTag = v.formatTag,
                            url = v.videoUrl,
                            mimeType = v.mimeType,
                            sizeBytes = v.sizeBytes,
                            isAudioOnly = v.isAudioOnly,
                            qualityRank = if (v.isAudioOnly) 20 else v.height.coerceAtLeast(360),
                            audioUrl = v.audioUrl,
                            streamKind = v.streamKind,
                            headers = v.headers
                        )
                    }
                    optionsCache[item.id] = mapped
                    return@withContext mapped
                }

                val queryTerms = item.title
                    .replace(Regex("\\([^)]*\\)|\\[[^\\]]*\\]"), " ")
                    .replace(Regex("[^A-Za-z0-9\\s]"), " ")
                    .trim()
                    .split(Regex("\\s+"))
                    .filter { it.length >= 3 }
                    .take(4)
                    .joinToString(" ")
                val openMatches = if (queryTerms.isNotBlank()) {
                    val foundItems = (runCatching {
                        fetchArchiveItems(DiscoverCategory.FOR_YOU, queryTerms, InterestProfile(), 1)
                    }.getOrDefault(emptyList()) + runCatching {
                        fetchWikimediaItems(DiscoverCategory.FOR_YOU, queryTerms, InterestProfile(), 1)
                    }.getOrDefault(emptyList())).take(2)
                    foundItems.flatMap { match ->
                        runCatching {
                            resolveDownloadOptions(match).take(3).map { opt ->
                                opt.copy(
                                    label = "${opt.label} • ${match.title.take(24)}",
                                    formatTag = "OPEN MATCH • ${opt.formatTag}"
                                )
                            }
                        }.getOrDefault(emptyList())
                    }
                } else emptyList()

                if (openMatches.isNotEmpty()) {
                    optionsCache[item.id] = openMatches
                    return@withContext openMatches
                }
                throw IllegalStateException("This video returned only ciphered/protected streams. Tap Watch Free (No Sign-In) or browse open-access MP4/MP3 feeds.")
            }

            val id = item.archiveIdentifier
                ?: throw IllegalStateException("No media options found for ${item.title}")

            val metaUrl = "https://archive.org/metadata/$id"
            val req = Request.Builder()
                .url(metaUrl)
                .header("User-Agent", DownloadProber.DESKTOP_UA)
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Metadata lookup failed (HTTP ${resp.code})")
                }
                val json = JSONObject(resp.body?.string().orEmpty())
                val metadataObj = json.optJSONObject("metadata")
                val isDark = json.optBoolean("is_dark", false) ||
                    metadataObj?.optString("access-restricted-item").equals("true", ignoreCase = true) ||
                    metadataObj?.optString("curation")?.contains("dark", ignoreCase = true) == true
                if (isDark) {
                    throw IllegalStateException("This Archive item is marked restricted or unavailable.")
                }
                val files = json.optJSONArray("files")
                    ?: throw IllegalStateException("No downloadable files found.")

                val options = mutableListOf<MediaDownloadOption>()
                for (i in 0 until files.length()) {
                    val f = files.optJSONObject(i) ?: continue
                    if (f.optString("private").equals("true", ignoreCase = true)) continue
                    val name = f.optString("name").trim()
                    if (name.isBlank()) continue
                    val lower = name.lowercase()
                    val size = f.optString("size").toLongOrNull() ?: f.optLong("size", -1L)
                    val format = f.optString("format").trim()
                    val height = f.optString("height").toIntOrNull() ?: inferHeightFromName(lower)

                    val isVideo = lower.endsWith(".mp4") || lower.endsWith(".webm") || lower.endsWith(".mkv")
                    val isAudio = lower.endsWith(".mp3") || lower.endsWith(".m4a") || lower.endsWith(".ogg") || lower.endsWith(".flac")
                    if (!isVideo && !isAudio) continue
                    if (lower.endsWith(".png") || lower.endsWith(".jpg")) continue

                    val encodedFile = name.split('/').joinToString("/") { part ->
                        URLEncoder.encode(part, "UTF-8").replace("+", "%20")
                    }
                    val url = "https://archive.org/download/$id/$encodedFile"

                    val (label, rank) = when {
                        isVideo -> {
                            val resText = when {
                                height >= 1080 -> "1080p Full HD"
                                height >= 720 -> "720p HD"
                                height >= 480 -> "480p SD"
                                height >= 360 -> "360p Compact"
                                format.contains("512Kb", true) -> "360p Fast Stream"
                                else -> "Standard Video"
                            }
                            val ext = lower.substringAfterLast('.').uppercase()
                            val h264Bonus = if (format.contains("h.264", true) || lower.endsWith(".mp4")) 25 else 0
                            "$resText ($ext)" to ((height.takeIf { it > 0 } ?: 480) + h264Bonus)
                        }
                        else -> {
                            val ext = lower.substringAfterLast('.').uppercase()
                            val bitrate = f.optString("bitrate").takeIf { it.isNotBlank() }?.let { " • ${it}kbps" }.orEmpty()
                            "Audio Only ($ext$bitrate)" to if (lower.endsWith(".mp3") || lower.endsWith(".m4a")) 20 else 10
                        }
                    }

                    val mime = when {
                        lower.endsWith(".mp4") -> "video/mp4"
                        lower.endsWith(".webm") -> "video/webm"
                        lower.endsWith(".mkv") -> "video/x-matroska"
                        lower.endsWith(".mp3") -> "audio/mpeg"
                        lower.endsWith(".m4a") -> "audio/mp4"
                        lower.endsWith(".ogg") -> "audio/ogg"
                        lower.endsWith(".flac") -> "audio/flac"
                        else -> "application/octet-stream"
                    }

                    options += MediaDownloadOption(
                        id = "${id}_$i",
                        label = label,
                        formatTag = format.ifBlank { mime },
                        url = url,
                        mimeType = mime,
                        sizeBytes = size,
                        isAudioOnly = isAudio,
                        qualityRank = rank
                    )
                }

                if (options.isEmpty()) {
                    throw IllegalStateException("No MP4/WebM or MP3/M4A files available for this item.")
                }

                val sorted = options
                    .distinctBy { it.label to it.sizeBytes }
                    .sortedByDescending { it.qualityRank }
                    .take(10)
                optionsCache[item.id] = sorted
                sorted
            }
        }

    suspend fun resolveBestPlaybackMedia(item: DiscoverMediaItem): ResolvedPlaybackMedia =
        withContext(Dispatchers.IO) {
            playbackCache[item.id]?.let { return@withContext it }

            if (item.youtubeVideoId != null) {
                val ytStreams = runCatching {
                    youtubeExtractor.extractPublicStreams("https://www.youtube.com/watch?v=${item.youtubeVideoId}")
                }.getOrNull()
                if (ytStreams != null && ytStreams.variants.isNotEmpty()) {
                    val mappedOptions = ytStreams.variants.map { v ->
                        MediaDownloadOption(
                            id = v.id,
                            label = v.label,
                            formatTag = v.formatTag,
                            url = v.videoUrl,
                            mimeType = v.mimeType,
                            sizeBytes = v.sizeBytes,
                            isAudioOnly = v.isAudioOnly,
                            qualityRank = if (v.isAudioOnly) 20 else v.height.coerceAtLeast(360),
                            audioUrl = v.audioUrl,
                            streamKind = v.streamKind,
                            headers = v.headers
                        )
                    }
                    optionsCache[item.id] = mappedOptions
                    val orderedYt = if (item.isAudioOnly) {
                        mappedOptions.sortedByDescending { if (it.isAudioOnly) it.qualityRank else 0 }
                    } else {
                        val directPreferred = mappedOptions.filter { !it.isAudioOnly && it.qualityRank <= 1080 }
                        (directPreferred + mappedOptions.filterNot { it in directPreferred }).ifEmpty { mappedOptions }
                    }
                    val chosen = orderedYt.first()
                    val ytResult = ResolvedPlaybackMedia(
                        title = ytStreams.title.ifBlank { item.title },
                        subtitle = "${ytStreams.author.ifBlank { item.creator }} • ${chosen.label}",
                        url = chosen.url,
                        mimeType = chosen.mimeType,
                        isAudioOnly = chosen.isAudioOnly,
                        qualityOptions = orderedYt,
                        headers = chosen.headers,
                        thumbnailUrl = ytStreams.thumbnailUrl ?: item.thumbnailUrl,
                        sourcePageUrl = item.sourcePageUrl ?: "https://m.youtube.com/watch?v=${item.youtubeVideoId}"
                    )
                    playbackCache[item.id] = ytResult
                    return@withContext ytResult
                }
                throw IllegalStateException("Opening in No-Sign-In YouTube Player")
            }

            val options = resolveDownloadOptions(item)
            val ordered = if (item.isAudioOnly) {
                options.sortedByDescending { if (it.isAudioOnly) it.qualityRank else 0 }
            } else {
                // Prioritize playable H.264/MP4 <= 720p & reasonable file sizes for smooth previewing
                val fastMp4 = options.filter {
                    !it.isAudioOnly && it.mimeType == "video/mp4" && it.qualityRank <= 750 &&
                        (it.sizeBytes <= 0L || it.sizeBytes <= 450L * 1024L * 1024L)
                }
                val otherVideo = options.filter { !it.isAudioOnly && it !in fastMp4 && it.mimeType != "video/x-matroska" }
                val audio = options.filter { it.isAudioOnly }
                (fastMp4 + otherVideo + audio).ifEmpty { options }
            }

            val playbackHeaders = when {
                item.archiveIdentifier != null -> mapOf(
                    "Referer" to "https://archive.org/details/${item.archiveIdentifier}",
                    "Origin" to "https://archive.org"
                )
                item.sourcePageUrl?.contains("wikimedia.org") == true -> mapOf(
                    "User-Agent" to WIKIMEDIA_UA
                )
                else -> emptyMap()
            }

            // Probe top candidates in parallel for fast responsiveness
            val resolvedOptions = coroutineScope {
                ordered.take(5).map { opt ->
                    async {
                        val effectiveHdrs = opt.headers.ifEmpty { playbackHeaders }
                        val finalUrl = resolveReachableUrl(opt.url, effectiveHdrs)
                        finalUrl?.let { opt.copy(url = it, headers = effectiveHdrs) }
                    }
                }.awaitAll().filterNotNull()
            }

            if (resolvedOptions.isEmpty() && item.archiveIdentifier != null) {
                throw IllegalStateException("Host blocked direct stream (HTTP 403). Open in Built-in Browser to watch & sniff.")
            }

            val candidates = if (resolvedOptions.isNotEmpty()) resolvedOptions else ordered
            val chosen = candidates.first()

            val result = ResolvedPlaybackMedia(
                title = item.title,
                subtitle = "${item.creator} • ${chosen.label}",
                url = chosen.url,
                mimeType = chosen.mimeType,
                isAudioOnly = chosen.isAudioOnly,
                qualityOptions = candidates,
                headers = chosen.headers.ifEmpty { playbackHeaders },
                thumbnailUrl = item.thumbnailUrl,
                sourcePageUrl = item.sourcePageUrl
            )
            playbackCache[item.id] = result
            result
        }

    private fun resolveReachableUrl(
        url: String,
        headers: Map<String, String> = emptyMap()
    ): String? {
        return runCatching {
            val rangeBuilder = Request.Builder()
                .url(url)
                .get()
                .header("Range", "bytes=0-63")
                .header("User-Agent", headers["User-Agent"] ?: DownloadProber.DESKTOP_UA)
                .header("Accept", "*/*")
            headers.forEach { (k, v) ->
                if (k.isNotBlank() && v.isNotBlank() && !k.equals("User-Agent", true)) {
                    rangeBuilder.header(k, v)
                }
            }

            client.newCall(rangeBuilder.build()).execute().use { resp ->
                if (resp.code in 200..299 || resp.code == 206) {
                    return@use resp.request.url.toString()
                }
                if (resp.code == 403 || resp.code == 404 || resp.code == 410) {
                    return@use null
                }
                val plainBuilder = Request.Builder()
                    .url(url)
                    .get()
                    .header("User-Agent", headers["User-Agent"] ?: DownloadProber.DESKTOP_UA)
                    .header("Accept", "*/*")
                headers.forEach { (k, v) ->
                    if (k.isNotBlank() && v.isNotBlank() && !k.equals("User-Agent", true)) {
                        plainBuilder.header(k, v)
                    }
                }
                client.newCall(plainBuilder.build()).execute().use { r2 ->
                    if (r2.code in 200..299) r2.request.url.toString() else null
                }
            }
        }.getOrNull()
    }

    private fun buildArchiveQuery(
        category: DiscoverCategory,
        searchQuery: String,
        interestProfile: InterestProfile
    ): String {
        val playableFilter = "format:(MPEG4 OR \"h.264\" OR MP3 OR \"VBR MP3\") AND NOT access-restricted-item:true"
        if (searchQuery.isNotBlank()) {
            val clean = searchQuery.trim().replace("\"", "")
            val mediaFilter = if (category == DiscoverCategory.MUSIC || category == DiscoverCategory.AUDIO) {
                "mediatype:(audio)"
            } else {
                "mediatype:(movies OR audio)"
            }
            return "($clean) AND $mediaFilter AND $playableFilter"
        }

        if (category == DiscoverCategory.FOR_YOU && interestProfile.topKeywords.isNotEmpty()) {
            val terms = interestProfile.topKeywords.take(3).joinToString(" OR ")
            val typeClause = if (interestProfile.prefersAudio) {
                "mediatype:(audio OR movies)"
            } else {
                "mediatype:(movies OR audio)"
            }
            return "($terms) AND $typeClause AND $playableFilter"
        }

        return category.archiveQuery
    }

    private fun extractStringField(obj: JSONObject, key: String, fallback: String): String {
        val raw = obj.opt(key) ?: return fallback
        return when (raw) {
            is JSONArray -> (0 until raw.length())
                .mapNotNull { raw.optString(it).takeIf(String::isNotBlank) }
                .firstOrNull() ?: fallback
            is String -> raw.ifBlank { fallback }
            else -> raw.toString().ifBlank { fallback }
        }
    }

    private fun inferHeightFromName(lowerName: String): Int = when {
        lowerName.contains("2160") || lowerName.contains("4k") -> 2160
        lowerName.contains("1080") -> 1080
        lowerName.contains("720") -> 720
        lowerName.contains("480") -> 480
        lowerName.contains("360") -> 360
        lowerName.contains("512kb") -> 360
        else -> 0
    }

    private fun formatCompactCount(count: Long): String {
        return when {
            count >= 1_000_000 -> String.format("%.1fM Plays", count / 1_000_000.0)
            count >= 1_000 -> String.format("%.1fK Plays", count / 1_000.0)
            count > 0 -> "$count Plays"
            else -> "Open Access"
        }
    }

    private fun curatedItemsFor(
        category: DiscoverCategory,
        query: String,
        interestProfile: InterestProfile
    ): List<DiscoverMediaItem> {
        val all = listOf(
            DiscoverMediaItem(
                id = "curated_bbb",
                title = "Big Buck Bunny — Open Movie (Multi-Quality)",
                creator = "Blender Foundation",
                thumbnailUrl = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/images/BigBuckBunny.jpg",
                durationLabel = "09:56",
                viewsLabel = "1.2M Plays",
                mediaTypeLabel = "720p / 360p",
                isAudioOnly = false,
                directMediaUrl = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4",
                directOptions = listOf(
                    MediaDownloadOption(
                        id = "bbb_720",
                        label = "720p HD Video (MP4)",
                        formatTag = "H.264 + AAC",
                        url = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4",
                        mimeType = "video/mp4",
                        sizeBytes = 158_008_374L,
                        isAudioOnly = false,
                        qualityRank = 720
                    ),
                    MediaDownloadOption(
                        id = "bbb_360",
                        label = "Fast Stream Clip (MP4)",
                        formatTag = "H.264 Open CDN",
                        url = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/ForBiggerBlazes.mp4",
                        mimeType = "video/mp4",
                        sizeBytes = 2_498_564L,
                        isAudioOnly = false,
                        qualityRank = 360
                    )
                ),
                interestTag = "animation"
            ),
            DiscoverMediaItem(
                id = "curated_sintel",
                title = "Sintel — Fantasy Short Film (HD)",
                creator = "Blender Open Movie",
                thumbnailUrl = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/images/Sintel.jpg",
                durationLabel = "14:48",
                viewsLabel = "890K Plays",
                mediaTypeLabel = "MP4 • HD",
                isAudioOnly = false,
                directMediaUrl = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/Sintel.mp4",
                interestTag = "film"
            ),
            DiscoverMediaItem(
                id = "curated_tears",
                title = "Tears of Steel — Sci-Fi Open Film",
                creator = "Mango Open Movie",
                thumbnailUrl = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/images/TearsOfSteel.jpg",
                durationLabel = "12:14",
                viewsLabel = "640K Plays",
                mediaTypeLabel = "MP4 • HD",
                isAudioOnly = false,
                directMediaUrl = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/TearsOfSteel.mp4",
                interestTag = "science"
            ),
            DiscoverMediaItem(
                id = "curated_elephants",
                title = "Elephants Dream — Open Animated Short",
                creator = "Orange Open Movie",
                thumbnailUrl = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/images/ElephantsDream.jpg",
                durationLabel = "10:53",
                viewsLabel = "720K Plays",
                mediaTypeLabel = "MP4 • HD",
                isAudioOnly = false,
                directMediaUrl = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/ElephantsDream.mp4",
                interestTag = "animation"
            ),
            DiscoverMediaItem(
                id = "curated_blazes",
                title = "For Bigger Blazes — Fast 4K/HD Sample Clip",
                creator = "Open Media Showcase",
                thumbnailUrl = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/images/ForBiggerBlazes.jpg",
                durationLabel = "00:15",
                viewsLabel = "510K Plays",
                mediaTypeLabel = "MP4 • HD",
                isAudioOnly = false,
                directMediaUrl = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/ForBiggerBlazes.mp4",
                interestTag = "clip"
            ),
            DiscoverMediaItem(
                id = "curated_fun",
                title = "For Bigger Fun — Action Highlights Clip",
                creator = "Open Media Showcase",
                thumbnailUrl = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/images/ForBiggerFun.jpg",
                durationLabel = "01:00",
                viewsLabel = "390K Plays",
                mediaTypeLabel = "MP4 • HD",
                isAudioOnly = false,
                directMediaUrl = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/ForBiggerFun.mp4",
                interestTag = "clip"
            ),
            DiscoverMediaItem(
                id = "curated_music_1",
                title = "Jazz In Paris — Open Acoustic Song",
                creator = "Open Media Audio",
                thumbnailUrl = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/images/ForBiggerJoy.jpg",
                durationLabel = "01:43",
                viewsLabel = "Open Song",
                mediaTypeLabel = "MP3 • 128k",
                isAudioOnly = true,
                directMediaUrl = "https://storage.googleapis.com/exoplayer-test-media-0/Jazz_In_Paris.mp3",
                directOptions = listOf(
                    MediaDownloadOption(
                        id = "song_jazz_mp3",
                        label = "High Quality Audio (MP3)",
                        formatTag = "MP3 Stereo • Open CDN",
                        url = "https://storage.googleapis.com/exoplayer-test-media-0/Jazz_In_Paris.mp3",
                        mimeType = "audio/mpeg",
                        sizeBytes = -1L,
                        isAudioOnly = true,
                        qualityRank = 128
                    ),
                    MediaDownloadOption(
                        id = "song_play_mp3",
                        label = "Compact Instrumental (MP3)",
                        formatTag = "MP3 Stream • Open CDN",
                        url = "https://storage.googleapis.com/exoplayer-test-media-0/play.mp3",
                        mimeType = "audio/mpeg",
                        sizeBytes = -1L,
                        isAudioOnly = true,
                        qualityRank = 96
                    )
                ),
                interestTag = "music"
            ),
            DiscoverMediaItem(
                id = "curated_music_2",
                title = "Electronic Synth Song & Beat Track",
                creator = "Open Media Netlabel",
                thumbnailUrl = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/images/ForBiggerEscapes.jpg",
                durationLabel = "01:02",
                viewsLabel = "Open Song",
                mediaTypeLabel = "MP3 • Audio",
                isAudioOnly = true,
                directMediaUrl = "https://storage.googleapis.com/exoplayer-test-media-0/play.mp3",
                interestTag = "music"
            ),
            DiscoverMediaItem(
                id = "curated_music_3",
                title = "For Bigger Escapes — HD Music & Action Clip",
                creator = "Open Media Video",
                thumbnailUrl = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/images/ForBiggerEscapes.jpg",
                durationLabel = "00:15",
                viewsLabel = "420K Plays",
                mediaTypeLabel = "MP4 • HD",
                isAudioOnly = false,
                directMediaUrl = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/ForBiggerEscapes.mp4",
                interestTag = "music"
            )
        )

        val filteredByCategory = when (category) {
            DiscoverCategory.MUSIC, DiscoverCategory.AUDIO -> all.filter { it.isAudioOnly }
            DiscoverCategory.MOVIES, DiscoverCategory.CLIPS -> all.filter { !it.isAudioOnly }
            DiscoverCategory.FOR_YOU -> {
                if (interestProfile.topKeywords.isEmpty()) {
                    all
                } else {
                    val matched = all.filter { item ->
                        interestProfile.topKeywords.any { kw ->
                            item.title.contains(kw, ignoreCase = true) ||
                                item.interestTag?.contains(kw, ignoreCase = true) == true
                        }
                    }
                    if (matched.isNotEmpty()) matched else if (interestProfile.prefersAudio) {
                        all.filter { it.isAudioOnly } + all.filter { !it.isAudioOnly }
                    } else all
                }
            }
            DiscoverCategory.FEATURED, DiscoverCategory.YOUTUBE -> all
        }

        return if (query.isBlank()) filteredByCategory else {
            filteredByCategory.filter {
                it.title.contains(query, ignoreCase = true) ||
                    it.creator.contains(query, ignoreCase = true)
            }
        }
    }

    companion object {
        const val WIKIMEDIA_UA =
            "GNDownloadManager/1.0 (https://commons.wikimedia.org; Android Media3)"
    }
}
