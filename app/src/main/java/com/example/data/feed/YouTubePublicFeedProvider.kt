package com.example.data.feed

import com.example.download.DownloadProber
import com.example.security.UrlSecurityValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.StringReader
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.xml.parsers.DocumentBuilderFactory

private data class PublicYouTubeChannel(
    val channelId: String,
    val label: String,
    val topicTag: String,
    val isMusic: Boolean = false
)

class YouTubePublicFeedProvider(
    private val client: OkHttpClient = DownloadProber.defaultOkHttpClient()
) {
    private val feedClient: OkHttpClient = client.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS)
        .build()
    private val channelCache = ConcurrentHashMap<String, Pair<Long, List<DiscoverMediaItem>>>()
    private val refreshSeed = AtomicInteger(((System.currentTimeMillis() / 1000L) % 97L).toInt().coerceAtLeast(0))

    fun instantFallbackRecommendations(
        category: DiscoverCategory,
        searchQuery: String = "",
        interestProfile: InterestProfile = InterestProfile(),
        limit: Int = 12
    ): List<DiscoverMediaItem> {
        val pool = fallbackRecommendations()
        return filterAndRankItems(
            pool = pool,
            trimmedQuery = searchQuery.trim(),
            interestProfile = interestProfile,
            limit = limit
        )
    }

    suspend fun fetchRecommendations(
        category: DiscoverCategory,
        searchQuery: String,
        interestProfile: InterestProfile,
        limit: Int = 12,
        forceRefresh: Boolean = false
    ): List<DiscoverMediaItem> = withContext(Dispatchers.IO) {
        val trimmedQuery = searchQuery.trim()
        val rotationSeq = if (forceRefresh) refreshSeed.incrementAndGet() else refreshSeed.get()
        val selectedChannels = selectChannels(category, trimmedQuery, interestProfile, rotationSeq)

        val (liveSearchResults, channelResults) = withTimeoutOrNull(9_500L) {
            coroutineScope {
                val searchDeferred = async {
                    if (trimmedQuery.isNotBlank()) {
                        runCatching { searchYouTubePublic(trimmedQuery, limit) }.getOrDefault(emptyList())
                    } else emptyList()
                }
                val channelsDeferred = async {
                    val perChannel = selectedChannels.map { channel ->
                        async {
                            runCatching { fetchChannelFeed(channel, forceRefresh = forceRefresh) }
                                .getOrDefault(emptyList())
                        }
                    }.awaitAll()
                    interleaveChannelLists(perChannel, rotationSeq)
                }
                searchDeferred.await() to channelsDeferred.await()
            }
        } ?: (emptyList<DiscoverMediaItem>() to emptyList())

        if (trimmedQuery.isNotBlank() && liveSearchResults.isNotEmpty()) {
            val tokens = trimmedQuery.lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
            val channelMatches = channelResults.filter { item ->
                tokens.any { tok ->
                    item.title.contains(tok, ignoreCase = true) ||
                        item.creator.contains(tok, ignoreCase = true)
                }
            }
            return@withContext (liveSearchResults + channelMatches)
                .distinctBy { it.youtubeVideoId ?: it.id }
                .take(limit)
        }

        val pool = if (channelResults.isNotEmpty()) channelResults else rotateList(fallbackRecommendations(), rotationSeq)
        filterAndRankItems(
            pool = pool,
            trimmedQuery = trimmedQuery,
            interestProfile = interestProfile,
            limit = limit
        )
    }

    private fun interleaveChannelLists(
        lists: List<List<DiscoverMediaItem>>,
        rotationSeq: Int
    ): List<DiscoverMediaItem> {
        val valid = lists.filter { it.isNotEmpty() }
        if (valid.isEmpty()) return emptyList()
        val rotatedLists = valid.mapIndexed { idx, items ->
            val shift = if (items.size > 1 && rotationSeq > 0) (rotationSeq + idx) % minOf(items.size, 3) else 0
            rotateList(items, shift)
        }
        val maxSize = rotatedLists.maxOf { it.size }
        return buildList {
            for (i in 0 until maxSize) {
                for (chList in rotatedLists) {
                    if (i < chList.size) add(chList[i])
                }
            }
        }
    }

    private fun <T> rotateList(list: List<T>, offset: Int): List<T> {
        if (list.size <= 1) return list
        val norm = ((offset % list.size) + list.size) % list.size
        if (norm == 0) return list
        return list.drop(norm) + list.take(norm)
    }

    private fun filterAndRankItems(
        pool: List<DiscoverMediaItem>,
        trimmedQuery: String,
        interestProfile: InterestProfile,
        limit: Int
    ): List<DiscoverMediaItem> {
        val filtered = if (trimmedQuery.isNotBlank()) {
            val tokens = trimmedQuery.lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
            val matched = pool.filter { item ->
                tokens.any { tok ->
                    item.title.contains(tok, ignoreCase = true) ||
                        item.creator.contains(tok, ignoreCase = true) ||
                        item.interestTag?.contains(tok, ignoreCase = true) == true
                }
            }
            matched.ifEmpty { pool }
        } else if (interestProfile.topKeywords.isNotEmpty()) {
            pool.sortedByDescending { item ->
                interestProfile.topKeywords.count { kw ->
                    item.title.contains(kw, ignoreCase = true) ||
                        item.creator.contains(kw, ignoreCase = true) ||
                        item.interestTag?.contains(kw, ignoreCase = true) == true
                }
            }
        } else {
            pool
        }

        return filtered.distinctBy { it.youtubeVideoId ?: it.id }.take(limit)
    }

    private fun searchYouTubePublic(query: String, limit: Int): List<DiscoverMediaItem> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val searchUrl = "https://www.youtube.com/results?search_query=$encoded&hl=en&gl=US"
        if (!UrlSecurityValidator.isSafeNetworkTarget(searchUrl)) return emptyList()

        val req = Request.Builder()
            .url(searchUrl)
            .header("User-Agent", DownloadProber.CHROME_DESKTOP_UA)
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Accept", "text/html,application/xhtml+xml")
            .build()

        val html = feedClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            resp.body?.string().orEmpty()
        }
        if (html.isBlank()) return emptyList()
        return parseSearchHtml(html, limit)
    }

    private fun selectChannels(
        category: DiscoverCategory,
        searchQuery: String,
        interestProfile: InterestProfile,
        rotationSeq: Int = 0
    ): List<PublicYouTubeChannel> {
        val q = (searchQuery + " " + interestProfile.topKeywords.joinToString(" ")).lowercase()
        val rotatedAll = rotateList(PUBLIC_CHANNELS, rotationSeq)
        return when {
            category == DiscoverCategory.MUSIC || category == DiscoverCategory.AUDIO ||
                q.contains("music") || q.contains("song") || q.contains("audio") || q.contains("mix") ->
                rotatedAll.filter { it.isMusic } + rotatedAll.filterNot { it.isMusic }.take(2)
            category == DiscoverCategory.MOVIES || category == DiscoverCategory.CLIPS ||
                q.contains("movie") || q.contains("film") || q.contains("animation") ->
                rotatedAll.filter { it.topicTag == "movies" || it.topicTag == "science" || it.topicTag == "education" }.take(4)
            category == DiscoverCategory.YOUTUBE ->
                rotatedAll.take(6)
            else ->
                rotatedAll.take(5)
        }
    }

    private fun fetchChannelFeed(
        channel: PublicYouTubeChannel,
        forceRefresh: Boolean = false
    ): List<DiscoverMediaItem> {
        val now = System.currentTimeMillis()
        if (!forceRefresh) {
            channelCache[channel.channelId]?.let { (ts, items) ->
                if (now - ts < CACHE_TTL_MS && items.isNotEmpty()) return items
            }
        }

        val feedUrl = "https://www.youtube.com/feeds/videos.xml?channel_id=${channel.channelId}"
        val req = Request.Builder()
            .url(feedUrl)
            .header("User-Agent", DownloadProber.CHROME_DESKTOP_UA)
            .header("Accept", "application/atom+xml, application/xml, text/xml")
            .build()

        val xml = feedClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            resp.body?.string().orEmpty()
        }
        if (xml.isBlank()) return emptyList()

        val parsed = parseAtomFeedXml(xml, channel.topicTag, channel.isMusic)
        if (parsed.isNotEmpty()) {
            channelCache[channel.channelId] = now to parsed
        }
        return parsed
    }

    companion object {
        private const val CACHE_TTL_MS = 10 * 60 * 1000L

        private val PUBLIC_CHANNELS = listOf(
            PublicYouTubeChannel("UCSMOQeBJ2RAnuFungnQOxLg", "Blender Foundation", "movies"),
            PublicYouTubeChannel("UCLA_DiR1FfKNvjuUpBHmylQ", "NASA", "science"),
            PublicYouTubeChannel("UC_aEa8K-EOJ3D6gOs7HcyNg", "NoCopyrightSounds", "music", isMusic = true),
            PublicYouTubeChannel("UCsXVk37bltHxD1rDPwtNM8Q", "Kurzgesagt", "science"),
            PublicYouTubeChannel("UCsooa4yRKGN_zEE8iknghZA", "TED-Ed", "education"),
            PublicYouTubeChannel("UC8butISFwT-Wl7EV0hUK0BQ", "freeCodeCamp", "tech"),
            PublicYouTubeChannel("UCOxqgCwgOqC2lMqC5PYz_Dg", "Chillhop Music", "music", isMusic = true)
        )

        fun parseSearchHtml(html: String, limit: Int = 16): List<DiscoverMediaItem> {
            val json = YouTubePublicStreamExtractor.extractBalancedJsonAfterMarker(html, "ytInitialData")
                ?: return emptyList()
            return runCatching {
                val root = JSONObject(json)
                val primarySections = root
                    .optJSONObject("contents")
                    ?.optJSONObject("twoColumnSearchResultsRenderer")
                    ?.optJSONObject("primaryContents")
                    ?.optJSONObject("sectionListRenderer")
                    ?.optJSONArray("contents")
                    ?: return@runCatching emptyList()

                val items = mutableListOf<DiscoverMediaItem>()
                for (s in 0 until primarySections.length()) {
                    val itemSection = primarySections.optJSONObject(s)
                        ?.optJSONObject("itemSectionRenderer")
                        ?.optJSONArray("contents") ?: continue

                    for (i in 0 until itemSection.length()) {
                        if (items.size >= limit) break
                        val renderer = itemSection.optJSONObject(i)?.optJSONObject("videoRenderer")
                            ?: continue
                        val videoId = renderer.optString("videoId").trim()
                        if (!Regex("^[A-Za-z0-9_-]{11}$").matches(videoId)) continue

                        val title = extractRunsOrSimpleText(renderer.optJSONObject("title")).orEmpty()
                        if (title.isBlank()) continue

                        val creator = extractRunsOrSimpleText(renderer.optJSONObject("ownerText"))
                            ?: extractRunsOrSimpleText(renderer.optJSONObject("longBylineText"))
                            ?: "YouTube"
                        val duration = extractRunsOrSimpleText(renderer.optJSONObject("lengthText"))
                            ?.ifBlank { null } ?: "NO SIGN-IN"
                        val views = extractRunsOrSimpleText(renderer.optJSONObject("shortViewCountText"))
                            ?: extractRunsOrSimpleText(renderer.optJSONObject("viewCountText"))
                            ?: "Public Video"

                        val thumbs = renderer.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
                        val rawThumb = if (thumbs != null && thumbs.length() > 0) {
                            thumbs.optJSONObject(thumbs.length() - 1)?.optString("url")?.trim()
                        } else null
                        val thumb = rawThumb?.let { u ->
                            if (u.startsWith("//")) "https:$u" else u
                        }?.takeIf { it.startsWith("http") }

                        items += DiscoverMediaItem(
                            id = "yt_$videoId",
                            title = title,
                            creator = creator,
                            thumbnailUrl = thumb ?: "https://i.ytimg.com/vi/$videoId/mqdefault.jpg",
                            durationLabel = duration,
                            viewsLabel = views,
                            mediaTypeLabel = "YOUTUBE",
                            isAudioOnly = false,
                            youtubeVideoId = videoId,
                            interestTag = "search",
                            sourcePageUrl = "https://m.youtube.com/watch?v=$videoId"
                        )
                    }
                    if (items.size >= limit) break
                }
                items.distinctBy { it.youtubeVideoId }
            }.getOrDefault(emptyList())
        }

        private fun extractRunsOrSimpleText(obj: JSONObject?): String? {
            if (obj == null) return null
            val simple = obj.optString("simpleText").trim()
            if (simple.isNotEmpty()) return simple
            val runs = obj.optJSONArray("runs") ?: return null
            return buildString {
                for (i in 0 until runs.length()) {
                    append(runs.optJSONObject(i)?.optString("text").orEmpty())
                }
            }.trim().ifBlank { null }
        }

        fun parseAtomFeedXml(
            xml: String,
            topicTag: String = "youtube",
            isMusic: Boolean = false
        ): List<DiscoverMediaItem> {
            return runCatching {
                val factory = DocumentBuilderFactory.newInstance().apply {
                    isNamespaceAware = false
                    isExpandEntityReferences = false
                    isXIncludeAware = false
                    runCatching { setFeature(javax.xml.XMLConstants.FEATURE_SECURE_PROCESSING, true) }
                    runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
                    runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
                    runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
                    runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
                }
                val doc = factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
                val entries = doc.getElementsByTagName("entry")
                buildList {
                    for (i in 0 until minOf(entries.length, 6)) {
                        val entry = entries.item(i) as? Element ?: continue
                        val videoId = entry.firstTagText("yt:videoId")
                            ?: entry.firstTagText("id")?.substringAfterLast(':')?.takeIf { it.length >= 6 }
                            ?: continue
                        val title = entry.firstTagText("title")?.trim().orEmpty()
                        if (title.isBlank()) continue
                        val creator = entry.getElementsByTagName("author")
                            .let { authNodes ->
                                (authNodes.item(0) as? Element)?.firstTagText("name")
                            }?.trim()?.ifBlank { null } ?: "YouTube"

                        val thumb = entry.getElementsByTagName("media:thumbnail")
                            .let { nodes -> (nodes.item(0) as? Element)?.getAttribute("url") }
                            ?.trim()
                            ?.let { u -> if (u.startsWith("//")) "https:$u" else u }
                            ?.takeIf { it.startsWith("http") }
                            ?.replace("/hqdefault.jpg", "/mqdefault.jpg")
                            ?: "https://i.ytimg.com/vi/$videoId/mqdefault.jpg"

                        val viewsCount = entry.getElementsByTagName("media:statistics")
                            .let { nodes -> (nodes.item(0) as? Element)?.getAttribute("views")?.toLongOrNull() }
                            ?: 0L
                        val viewsLabel = formatViews(viewsCount)

                        add(
                            DiscoverMediaItem(
                                id = "yt_$videoId",
                                title = title,
                                creator = creator,
                                thumbnailUrl = thumb,
                                durationLabel = "NO SIGN-IN",
                                viewsLabel = viewsLabel,
                                mediaTypeLabel = if (isMusic) "YT MUSIC" else "YOUTUBE",
                                isAudioOnly = false,
                                youtubeVideoId = videoId,
                                interestTag = topicTag,
                                sourcePageUrl = "https://m.youtube.com/watch?v=$videoId"
                            )
                        )
                    }
                }
            }.getOrDefault(emptyList())
        }

        private fun Element.firstTagText(tagName: String): String? {
            val nodes = getElementsByTagName(tagName)
            if (nodes.length == 0) return null
            return nodes.item(0)?.textContent
        }

        private fun formatViews(views: Long): String = when {
            views >= 1_000_000 -> String.format("%.1fM Views", views / 1_000_000.0)
            views >= 1_000 -> String.format("%.1fK Views", views / 1_000.0)
            views > 0 -> "$views Views"
            else -> "Recommended"
        }

        private fun fallbackRecommendations(): List<DiscoverMediaItem> = listOf(
            DiscoverMediaItem(
                id = "yt_aqz-KE-bpKQ",
                title = "Big Buck Bunny 60fps 4K — Blender Open Movie",
                creator = "Blender Foundation",
                thumbnailUrl = "https://i.ytimg.com/vi/aqz-KE-bpKQ/mqdefault.jpg",
                durationLabel = "NO SIGN-IN",
                viewsLabel = "18M Views",
                mediaTypeLabel = "YOUTUBE",
                isAudioOnly = false,
                youtubeVideoId = "aqz-KE-bpKQ",
                interestTag = "movies",
                sourcePageUrl = "https://m.youtube.com/watch?v=aqz-KE-bpKQ"
            ),
            DiscoverMediaItem(
                id = "yt_YE7VzlLtp-4",
                title = "Big Buck Bunny Official Open Short Film",
                creator = "Blender Foundation",
                thumbnailUrl = "https://i.ytimg.com/vi/YE7VzlLtp-4/mqdefault.jpg",
                durationLabel = "NO SIGN-IN",
                viewsLabel = "12M Views",
                mediaTypeLabel = "YOUTUBE",
                isAudioOnly = false,
                youtubeVideoId = "YE7VzlLtp-4",
                interestTag = "animation",
                sourcePageUrl = "https://m.youtube.com/watch?v=YE7VzlLtp-4"
            ),
            DiscoverMediaItem(
                id = "yt_eRsGyueVLvQ",
                title = "Sintel — Blender Open Movie Project",
                creator = "Blender Foundation",
                thumbnailUrl = "https://i.ytimg.com/vi/eRsGyueVLvQ/mqdefault.jpg",
                durationLabel = "NO SIGN-IN",
                viewsLabel = "9.4M Views",
                mediaTypeLabel = "YOUTUBE",
                isAudioOnly = false,
                youtubeVideoId = "eRsGyueVLvQ",
                interestTag = "movies",
                sourcePageUrl = "https://m.youtube.com/watch?v=eRsGyueVLvQ"
            ),
            DiscoverMediaItem(
                id = "yt_R6MlUcmOul8",
                title = "Tears of Steel — Blender Sci-Fi Short",
                creator = "Blender Foundation",
                thumbnailUrl = "https://i.ytimg.com/vi/R6MlUcmOul8/mqdefault.jpg",
                durationLabel = "NO SIGN-IN",
                viewsLabel = "4.8M Views",
                mediaTypeLabel = "YOUTUBE",
                isAudioOnly = false,
                youtubeVideoId = "R6MlUcmOul8",
                interestTag = "science",
                sourcePageUrl = "https://m.youtube.com/watch?v=R6MlUcmOul8"
            )
        )
    }
}
