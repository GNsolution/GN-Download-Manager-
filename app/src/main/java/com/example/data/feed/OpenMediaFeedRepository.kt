package com.example.data.feed

import com.example.download.DownloadProber
import com.example.media.StreamKind
import com.example.util.AppErrorHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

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
    val headers: Map<String, String> = emptyMap(),
    val sourcePageUrl: String? = null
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
    val sourcePageUrl: String? = null,
    val preferWebFallback: Boolean = false
)

class OpenMediaFeedRepository(
    private val client: OkHttpClient = DownloadProber.defaultOkHttpClient(),
    private val prober: DownloadProber = DownloadProber(client)
) {
    private val feedClient: OkHttpClient = client.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS)
        .build()
    private val optionsCache = ConcurrentHashMap<String, List<MediaDownloadOption>>()
    private val playbackCache = ConcurrentHashMap<String, ResolvedPlaybackMedia>()
    private val youtubeProvider = YouTubePublicFeedProvider(feedClient)
    private val youtubeExtractor = YouTubePublicStreamExtractor(client, prober)
    private val openRefreshCounter = AtomicInteger(((System.currentTimeMillis() / 1000L) % 101L).toInt().coerceAtLeast(0))
    var fallbackLinkResolver: (suspend (String) -> ResolvedLinkResult?)? = null

    fun clearItemCache(itemId: String) {
        optionsCache.remove(itemId)
        playbackCache.remove(itemId)
    }

    fun clearTransientCaches() {
        playbackCache.clear()
        optionsCache.clear()
    }

    fun curatedSnapshot(
        category: DiscoverCategory,
        searchQuery: String,
        interestProfile: InterestProfile = InterestProfile()
    ): List<DiscoverMediaItem> {
        return if (category == DiscoverCategory.YOUTUBE) {
            youtubeProvider.instantFallbackRecommendations(
                category = category,
                searchQuery = searchQuery,
                interestProfile = interestProfile,
                limit = 16
            )
        } else {
            curatedItemsFor(category, searchQuery, interestProfile)
        }
    }

    fun youtubeRecommendationsSnapshot(
        category: DiscoverCategory,
        searchQuery: String,
        interestProfile: InterestProfile = InterestProfile(),
        limit: Int = 10
    ): List<DiscoverMediaItem> = youtubeProvider.instantFallbackRecommendations(
        category = category,
        searchQuery = searchQuery,
        interestProfile = interestProfile,
        limit = limit
    )

    suspend fun fetchYouTubeRecommendations(
        category: DiscoverCategory,
        searchQuery: String,
        interestProfile: InterestProfile = InterestProfile(),
        limit: Int = 10,
        forceRefresh: Boolean = false
    ): List<DiscoverMediaItem> = youtubeProvider.fetchRecommendations(
        category = category,
        searchQuery = searchQuery,
        interestProfile = interestProfile,
        limit = limit,
        forceRefresh = forceRefresh
    )

    suspend fun fetchFeed(
        category: DiscoverCategory,
        searchQuery: String,
        interestProfile: InterestProfile = InterestProfile(),
        page: Int = 1,
        forceRefresh: Boolean = false
    ): List<DiscoverMediaItem> = withContext(Dispatchers.IO) {
        val refreshSeq = if (forceRefresh && page == 1) {
            playbackCache.clear()
            openRefreshCounter.incrementAndGet()
        } else {
            openRefreshCounter.get()
        }

        if (category == DiscoverCategory.YOUTUBE) {
            val ytItems = withTimeoutOrNull(9_500L) {
                youtubeProvider.fetchRecommendations(
                    category = category,
                    searchQuery = searchQuery,
                    interestProfile = interestProfile,
                    limit = 16,
                    forceRefresh = forceRefresh
                )
            }.orEmpty()
            return@withContext ytItems.ifEmpty {
                youtubeProvider.instantFallbackRecommendations(
                    category = category,
                    searchQuery = searchQuery,
                    interestProfile = interestProfile,
                    limit = 16
                )
            }
        }

        val curatedRaw = if (page == 1) curatedItemsFor(category, searchQuery, interestProfile) else emptyList()
        val curated = if (curatedRaw.size > 1 && searchQuery.isBlank()) {
            val shift = refreshSeq % curatedRaw.size
            curatedRaw.drop(shift) + curatedRaw.take(shift)
        } else curatedRaw

        val (wikimediaItems, archiveItems) = withTimeoutOrNull(9_000L) {
            coroutineScope {
                val wikiDeferred = async {
                    runCatching { fetchWikimediaItems(category, searchQuery, interestProfile, page, refreshSeq) }
                        .getOrDefault(emptyList())
                }
                val archiveDeferred = async {
                    runCatching { fetchArchiveItems(category, searchQuery, interestProfile, page, refreshSeq) }
                        .getOrDefault(emptyList())
                }
                wikiDeferred.await() to archiveDeferred.await()
            }
        } ?: (emptyList<DiscoverMediaItem>() to emptyList())

        val combined = buildList {
            val hasLiveItems = wikimediaItems.isNotEmpty() || archiveItems.isNotEmpty()
            if (curated.isNotEmpty()) {
                addAll(if (hasLiveItems) curated.take(1) else curated.take(3))
            }
            val maxInterleave = maxOf(wikimediaItems.size, archiveItems.size)
            for (i in 0 until maxInterleave) {
                if (refreshSeq % 2 == 0) {
                    if (i < archiveItems.size) add(archiveItems[i])
                    if (i < wikimediaItems.size) add(wikimediaItems[i])
                } else {
                    if (i < wikimediaItems.size) add(wikimediaItems[i])
                    if (i < archiveItems.size) add(archiveItems[i])
                }
                if (hasLiveItems && i == 2 && curated.size > 1) {
                    add(curated[1])
                }
            }
            val remainingCurated = if (hasLiveItems) curated.drop(2) else curated.drop(3)
            addAll(remainingCurated)
        }
        combined.distinctBy { it.id }
    }

    private fun fetchWikimediaItems(
        category: DiscoverCategory,
        searchQuery: String,
        interestProfile: InterestProfile,
        page: Int,
        refreshSeq: Int = 0
    ): List<DiscoverMediaItem> {
        val isAudioTab = category == DiscoverCategory.MUSIC || category == DiscoverCategory.AUDIO
        val fileTypeToken = if (isAudioTab) "filetype:audio" else "filetype:video"
        val defaultVideoTopics = listOf("earth", "nature", "ocean", "space", "science", "wildlife", "timelapse", "architecture")
        val movieTopics = listOf("film", "cinema", "animation", "documentary")
        val clipTopics = listOf("nature", "waterfall", "aurora", "clouds", "volcano")
        val audioTopics = listOf("music", "piano", "guitar", "orchestra", "ambient")
        val topicTerm = when {
            searchQuery.isNotBlank() -> searchQuery.trim()
            category == DiscoverCategory.FOR_YOU && interestProfile.topKeywords.isNotEmpty() -> {
                val kws = interestProfile.topKeywords
                kws[refreshSeq % kws.size]
            }
            category == DiscoverCategory.MOVIES -> movieTopics[refreshSeq % movieTopics.size]
            category == DiscoverCategory.CLIPS -> clipTopics[refreshSeq % clipTopics.size]
            isAudioTab -> audioTopics[refreshSeq % audioTopics.size]
            else -> defaultVideoTopics[refreshSeq % defaultVideoTopics.size]
        }
        val query = "$topicTerm $fileTypeToken"
        val encodedQ = URLEncoder.encode(query, "UTF-8")
        val offset = if (page == 1 && searchQuery.isBlank()) {
            (refreshSeq % 3) * 5
        } else {
            ((page - 1).coerceAtLeast(0)) * 10
        }
        val apiUrl =
            "https://commons.wikimedia.org/w/api.php?action=query&generator=search" +
                "&gsrnamespace=6&gsrsearch=$encodedQ&gsrlimit=10&gsroffset=$offset" +
                "&prop=imageinfo&iiprop=url|mime|size|extmetadata|thumburl&iiurlwidth=640&format=json"

        val req = Request.Builder()
            .url(apiUrl)
            .header("User-Agent", WIKIMEDIA_UA)
            .header("Accept", "application/json")
            .build()

        return feedClient.newCall(req).execute().use { resp ->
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
                    qualityRank = if (isAudio) 128 else 720,
                    headers = mapOf("User-Agent" to WIKIMEDIA_UA),
                    sourcePageUrl = wikiPage ?: mediaUrl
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
        page: Int,
        refreshSeq: Int = 0
    ): List<DiscoverMediaItem> {
        val liveQuery = buildArchiveQuery(category, searchQuery, interestProfile)
        val encodedQ = URLEncoder.encode(liveQuery, "UTF-8")
        val sortOptions = listOf("downloads+desc", "week+desc", "avg_rating+desc")
        val sortParam = if (searchQuery.isBlank()) sortOptions[refreshSeq % sortOptions.size] else "downloads+desc"
        val effectivePage = if (page == 1 && searchQuery.isBlank()) 1 + (refreshSeq % 3) else page
        val apiUrl =
            "https://archive.org/advancedsearch.php?q=$encodedQ" +
                "&fl[]=identifier,title,creator,downloads,mediatype,access-restricted-item" +
                "&sort[]=$sortParam&rows=12&page=$effectivePage&output=json"

        val req = Request.Builder()
            .url(apiUrl)
            .header("User-Agent", DownloadProber.DESKTOP_UA)
            .build()

        return feedClient.newCall(req).execute().use { resp ->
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
                        qualityRank = 720,
                        sourcePageUrl = item.sourcePageUrl ?: item.directMediaUrl
                    )
                )
                optionsCache[item.id] = single
                return@withContext single
            }

            if (item.youtubeVideoId != null) {
                val ytWatchUrl = item.sourcePageUrl ?: "https://www.youtube.com/watch?v=${item.youtubeVideoId}"
                val unifiedResolved = fallbackLinkResolver?.let { resolver ->
                    runCatching { resolver.invoke(ytWatchUrl) }.getOrNull()
                }
                if (unifiedResolved != null && unifiedResolved.variants.isNotEmpty() && !unifiedResolved.isProtectedBlobSite) {
                    val mapped = unifiedResolved.variants.map { v ->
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
                            headers = v.headers,
                            sourcePageUrl = v.sourcePageUrl ?: ytWatchUrl
                        )
                    }
                    optionsCache[item.id] = mapped
                    return@withContext mapped
                }

                val ytStreams = runCatching {
                    youtubeExtractor.extractPublicStreams(ytWatchUrl)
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
                            headers = v.headers,
                            sourcePageUrl = ytWatchUrl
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
                throw IllegalStateException(
                    unifiedResolved?.noticeMessage
                        ?: "Guest stream could not be captured automatically. Tap Watch Free or IDM Browser to capture on playback."
                )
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

                    val archiveHeaders = mapOf(
                        "Referer" to "https://archive.org/details/$id",
                        "Origin" to "https://archive.org"
                    )
                    options += MediaDownloadOption(
                        id = "${id}_$i",
                        label = label,
                        formatTag = format.ifBlank { mime },
                        url = url,
                        mimeType = mime,
                        sizeBytes = size,
                        isAudioOnly = isAudio,
                        qualityRank = rank,
                        headers = archiveHeaders,
                        sourcePageUrl = "https://archive.org/details/$id"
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
                val ytWatchUrl = item.sourcePageUrl ?: "https://m.youtube.com/watch?v=${item.youtubeVideoId}"
                val unifiedResolved = fallbackLinkResolver?.let { resolver ->
                    runCatching { resolver.invoke(ytWatchUrl) }.getOrNull()
                }
                if (unifiedResolved != null && unifiedResolved.variants.isNotEmpty() && !unifiedResolved.isProtectedBlobSite) {
                    val mappedOptions = unifiedResolved.variants.map { v ->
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
                            headers = v.headers,
                            sourcePageUrl = v.sourcePageUrl ?: ytWatchUrl
                        )
                    }
                    optionsCache[item.id] = mappedOptions
                    val orderedYt = prioritizePlayableYouTubeOptions(mappedOptions, item.isAudioOnly)
                    val verifiedYt = coroutineScope {
                        orderedYt.take(4).map { opt ->
                            async {
                                val reachable = resolveReachableUrl(opt.url, opt.headers)
                                reachable?.let { opt.copy(url = it) }
                            }
                        }.awaitAll().filterNotNull()
                    }
                    val ytResult = if (verifiedYt.isNotEmpty()) {
                        val chosen = verifiedYt.first()
                        val remaining = orderedYt.filter { cand -> verifiedYt.none { it.url == cand.url } }
                        ResolvedPlaybackMedia(
                            title = unifiedResolved.title.ifBlank { item.title },
                            subtitle = "${item.creator} • ${chosen.label}",
                            url = chosen.url,
                            mimeType = chosen.mimeType,
                            isAudioOnly = chosen.isAudioOnly,
                            qualityOptions = verifiedYt + remaining,
                            headers = chosen.headers,
                            thumbnailUrl = unifiedResolved.thumbnailUrl ?: item.thumbnailUrl,
                            sourcePageUrl = ytWatchUrl,
                            preferWebFallback = false
                        )
                    } else {
                        ResolvedPlaybackMedia(
                            title = unifiedResolved.title.ifBlank { item.title },
                            subtitle = "${item.creator} • Browser Stream",
                            url = ytWatchUrl,
                            mimeType = "text/html",
                            isAudioOnly = false,
                            qualityOptions = orderedYt,
                            headers = emptyMap(),
                            thumbnailUrl = unifiedResolved.thumbnailUrl ?: item.thumbnailUrl,
                            sourcePageUrl = ytWatchUrl,
                            preferWebFallback = true
                        )
                    }
                    playbackCache[item.id] = ytResult
                    return@withContext ytResult
                }

                val ytStreams = runCatching {
                    youtubeExtractor.extractPublicStreams(ytWatchUrl)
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
                            headers = v.headers,
                            sourcePageUrl = ytWatchUrl
                        )
                    }
                    optionsCache[item.id] = mappedOptions
                    val orderedYt = prioritizePlayableYouTubeOptions(mappedOptions, item.isAudioOnly)
                    val verifiedYt = coroutineScope {
                        orderedYt.take(4).map { opt ->
                            async {
                                val reachable = resolveReachableUrl(opt.url, opt.headers)
                                reachable?.let { opt.copy(url = it) }
                            }
                        }.awaitAll().filterNotNull()
                    }
                    val ytResult = if (verifiedYt.isNotEmpty()) {
                        val chosen = verifiedYt.first()
                        val remaining = orderedYt.filter { cand -> verifiedYt.none { it.url == cand.url } }
                        ResolvedPlaybackMedia(
                            title = ytStreams.title.ifBlank { item.title },
                            subtitle = "${ytStreams.author.ifBlank { item.creator }} • ${chosen.label}",
                            url = chosen.url,
                            mimeType = chosen.mimeType,
                            isAudioOnly = chosen.isAudioOnly,
                            qualityOptions = verifiedYt + remaining,
                            headers = chosen.headers,
                            thumbnailUrl = ytStreams.thumbnailUrl ?: item.thumbnailUrl,
                            sourcePageUrl = ytWatchUrl,
                            preferWebFallback = false
                        )
                    } else {
                        ResolvedPlaybackMedia(
                            title = ytStreams.title.ifBlank { item.title },
                            subtitle = "${ytStreams.author.ifBlank { item.creator }} • Browser Stream",
                            url = ytWatchUrl,
                            mimeType = "text/html",
                            isAudioOnly = false,
                            qualityOptions = orderedYt,
                            headers = emptyMap(),
                            thumbnailUrl = ytStreams.thumbnailUrl ?: item.thumbnailUrl,
                            sourcePageUrl = ytWatchUrl,
                            preferWebFallback = true
                        )
                    }
                    playbackCache[item.id] = ytResult
                    return@withContext ytResult
                }

                val webFallback = ResolvedPlaybackMedia(
                    title = item.title,
                    subtitle = "${item.creator} • Browser Stream",
                    url = ytWatchUrl,
                    mimeType = "text/html",
                    isAudioOnly = false,
                    qualityOptions = emptyList(),
                    headers = emptyMap(),
                    thumbnailUrl = item.thumbnailUrl,
                    sourcePageUrl = ytWatchUrl,
                    preferWebFallback = true
                )
                playbackCache[item.id] = webFallback
                return@withContext webFallback
            }

            val options = runCatching { resolveDownloadOptions(item) }.getOrElse { emptyList() }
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
                ordered.take(10).map { opt ->
                    async {
                        val effectiveHdrs = opt.headers.ifEmpty { playbackHeaders }
                        val finalUrl = resolveReachableUrl(opt.url, effectiveHdrs)
                        finalUrl?.let { opt.copy(url = it, headers = effectiveHdrs) }
                    }
                }.awaitAll().filterNotNull()
            }

            if (resolvedOptions.isEmpty() && !item.sourcePageUrl.isNullOrBlank()) {
                val resolvedPage = fallbackLinkResolver?.let { resolver ->
                    runCatching { resolver.invoke(item.sourcePageUrl) }.getOrNull()
                }
                if (resolvedPage != null && resolvedPage.variants.isNotEmpty() && !resolvedPage.isProtectedBlobSite) {
                    val fallbackOpts = resolvedPage.variants.map { v ->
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
                            headers = v.headers,
                            sourcePageUrl = item.sourcePageUrl
                        )
                    }
                    val chosen = fallbackOpts.first()
                    val fallbackPlayback = ResolvedPlaybackMedia(
                        title = item.title,
                        subtitle = "${item.creator} • ${chosen.label}",
                        url = chosen.url,
                        mimeType = chosen.mimeType,
                        isAudioOnly = chosen.isAudioOnly,
                        qualityOptions = fallbackOpts,
                        headers = chosen.headers,
                        thumbnailUrl = item.thumbnailUrl,
                        sourcePageUrl = item.sourcePageUrl
                    )
                    playbackCache[item.id] = fallbackPlayback
                    return@withContext fallbackPlayback
                }
            }

            if (resolvedOptions.isEmpty()) {
                val unverifiedFirst = ordered.firstOrNull()
                val fallbackUrl = unverifiedFirst?.url ?: item.directMediaUrl ?: item.sourcePageUrl
                if (!fallbackUrl.isNullOrBlank()) {
                    val useWebDirectly = !item.sourcePageUrl.isNullOrBlank() &&
                        (unverifiedFirst == null || fallbackUrl == item.sourcePageUrl)
                    val webPlayback = ResolvedPlaybackMedia(
                        title = item.title,
                        subtitle = if (useWebDirectly) "${item.creator} • Browser Stream" else "${item.creator} • ${unverifiedFirst?.label ?: "Stream"}",
                        url = fallbackUrl,
                        mimeType = if (useWebDirectly) "text/html" else (unverifiedFirst?.mimeType ?: "video/mp4"),
                        isAudioOnly = if (useWebDirectly) false else (unverifiedFirst?.isAudioOnly ?: item.isAudioOnly),
                        qualityOptions = ordered,
                        headers = unverifiedFirst?.headers?.ifEmpty { playbackHeaders } ?: playbackHeaders,
                        thumbnailUrl = item.thumbnailUrl,
                        sourcePageUrl = item.sourcePageUrl ?: fallbackUrl,
                        preferWebFallback = useWebDirectly
                    )
                    playbackCache[item.id] = webPlayback
                    return@withContext webPlayback
                }
                val err = AppErrorHandler.record(
                    source = "Discover Playback",
                    rawMessage = "Stream host blocked or timed out for ${item.title}"
                )
                throw IllegalStateException("${err.title}. Open in Built-in Browser to watch & sniff.")
            }

            val chosen = resolvedOptions.first()

            val result = ResolvedPlaybackMedia(
                title = item.title,
                subtitle = "${item.creator} • ${chosen.label}",
                url = chosen.url,
                mimeType = chosen.mimeType,
                isAudioOnly = chosen.isAudioOnly,
                qualityOptions = resolvedOptions,
                headers = chosen.headers.ifEmpty { playbackHeaders },
                thumbnailUrl = item.thumbnailUrl,
                sourcePageUrl = item.sourcePageUrl
            )
            playbackCache[item.id] = result
            result
        }

    private fun prioritizePlayableYouTubeOptions(
        mappedOptions: List<MediaDownloadOption>,
        audioOnly: Boolean
    ): List<MediaDownloadOption> {
        if (audioOnly) {
            return mappedOptions.sortedByDescending { if (it.isAudioOnly) it.qualityRank else 0 }
        }
        // Prefer single-stream Progressive or HLS <= 1080p for instant ExoPlayer buffering; keep DASH_MUXED as secondary options
        val singleStream = mappedOptions.filter {
            !it.isAudioOnly && it.audioUrl.isNullOrBlank() &&
                (it.streamKind == StreamKind.PROGRESSIVE || it.streamKind == StreamKind.HLS)
        }.sortedByDescending { it.qualityRank.coerceAtMost(720) }
        val muxed = mappedOptions.filter { !it.isAudioOnly && it !in singleStream && it.qualityRank <= 1080 }
        val others = mappedOptions.filter { it !in singleStream && it !in muxed }
        return (singleStream + muxed + others).ifEmpty { mappedOptions }
    }

    private fun resolveReachableUrl(
        url: String,
        headers: Map<String, String> = emptyMap()
    ): String? {
        return runCatching {
            DownloadProber.executeResilientCall(
                url = url,
                headers = headers,
                rangeHeader = "bytes=0-63",
                includeChunkedFallback = false,
                primaryClient = client
            ).use { resp ->
                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                if ((resp.code in 200..299 || resp.code == 206) && !contentType.contains("text/html")) {
                    return@use resp.request.url.toString()
                }
                null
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
