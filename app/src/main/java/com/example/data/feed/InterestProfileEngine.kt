package com.example.data.feed

import com.example.data.db.DownloadTaskWithSegments
import com.example.data.db.SniffedMediaEntity

data class InterestProfile(
    val topKeywords: List<String> = emptyList(),
    val prefersAudio: Boolean = false,
    val summaryLabel: String = "Open Featured"
)

object InterestProfileEngine {
    private val STOP_WORDS = setOf(
        "the", "and", "for", "with", "from", "this", "that", "your", "you",
        "video", "audio", "mp4", "mp3", "m4a", "webm", "mkv", "mov", "aac", "ogg", "flac",
        "hd", "1080p", "720p", "480p", "360p", "4k", "download", "file",
        "stream", "media", "http", "https", "www", "com", "org", "net", "cdn",
        "sample", "official", "full", "new", "best", "watch", "play",
        "youtube", "youtu", "archive", "wikimedia", "dailymotion", "tiktok", "facebook",
        "googlevideo", "expire", "khmp", "token", "signature", "sig", "mime",
        "range", "rbuf", "videoplayback", "embed", "details", "index", "playlist",
        "chunk", "segment", "init", "m3u8", "mpd", "bin", "part", "tmp"
    )

    private val TOPIC_SYNONYMS = mapOf(
        "song" to "music",
        "songs" to "music",
        "track" to "music",
        "album" to "music",
        "remix" to "music",
        "lofi" to "music",
        "guitar" to "music",
        "piano" to "music",
        "dance" to "music",
        "concert" to "concert",
        "movie" to "film",
        "cinema" to "film",
        "trailer" to "film",
        "sci" to "science",
        "space" to "space",
        "nasa" to "space",
        "doc" to "documentary",
        "documentary" to "documentary",
        "podcast" to "podcast",
        "talk" to "podcast",
        "jazz" to "jazz",
        "rock" to "rock",
        "classic" to "classic",
        "nature" to "nature",
        "wildlife" to "nature"
    )

    fun extractProfile(
        tasks: List<DownloadTaskWithSegments>,
        sniffed: List<SniffedMediaEntity>
    ): InterestProfile {
        if (tasks.isEmpty() && sniffed.isEmpty()) {
            return InterestProfile(
                topKeywords = emptyList(),
                prefersAudio = false,
                summaryLabel = "Trending Open Media"
            )
        }

        val scores = linkedMapOf<String, Int>()
        var audioCount = 0
        var videoCount = 0

        tasks.take(15).forEachIndexed { idx, item ->
            val weight = (15 - idx).coerceAtLeast(1)
            val task = item.task
            if (task.mimeType.startsWith("audio/") ||
                task.fileName.endsWith(".mp3", true) ||
                task.fileName.endsWith(".m4a", true)
            ) {
                audioCount++
            } else {
                videoCount++
            }
            addTokens(task.fileName, weight * 2, scores)
            addUrlPathTokens(task.url, weight, scores)
        }

        sniffed.take(15).forEachIndexed { idx, s ->
            val weight = (12 - idx).coerceAtLeast(1)
            if (s.mimeType.startsWith("audio/")) audioCount++ else videoCount++
            addTokens(s.pageTitle, weight * 2, scores)
            addUrlPathTokens(s.mediaUrl, weight, scores)
        }

        val top = scores.entries
            .sortedByDescending { it.value }
            .map { it.key }
            .distinct()
            .take(5)

        val prefersAudio = audioCount > videoCount
        val summary = if (top.isNotEmpty()) {
            "Based on your downloads: ${top.take(3).joinToString(", ")}"
        } else {
            "Based on your recent activity"
        }

        return InterestProfile(
            topKeywords = top,
            prefersAudio = prefersAudio,
            summaryLabel = summary
        )
    }

    private fun addUrlPathTokens(rawUrl: String, weight: Int, scores: MutableMap<String, Int>) {
        // Drop scheme, host, query params (?expire=...&khmp=...), and fragment before tokenizing
        val withoutQuery = rawUrl.substringBefore('?').substringBefore('#')
        val pathPart = withoutQuery
            .substringAfter("://", withoutQuery)
            .substringAfter('/', "")
        if (pathPart.isNotBlank()) {
            addTokens(pathPart, weight, scores)
        }
    }

    private fun addTokens(rawText: String, weight: Int, scores: MutableMap<String, Int>) {
        val tokens = rawText
            .lowercase()
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { tok ->
                tok.length in 3..22 &&
                    tok !in STOP_WORDS &&
                    !tok.all(Char::isDigit) &&
                    tok.any { it in setOf('a', 'e', 'i', 'o', 'u', 'y') }
            }

        tokens.forEach { token ->
            val mapped = TOPIC_SYNONYMS[token] ?: token
            scores[mapped] = (scores[mapped] ?: 0) + weight
            if (mapped != token) {
                scores[token] = (scores[token] ?: 0) + (weight / 2).coerceAtLeast(1)
            }
        }
    }
}
