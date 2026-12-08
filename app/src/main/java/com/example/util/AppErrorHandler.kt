package com.example.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLException

enum class ErrorCategory {
    STREAM_EXPIRED,
    STREAM_BLOCKED,
    NETWORK_DNS,
    NETWORK_TIMEOUT,
    SSL_ERROR,
    STORAGE_FULL,
    MUXER_CODEC,
    DRM_PROTECTED,
    INVALID_HTML_PAYLOAD,
    PLAYER_PLAYBACK,
    UNKNOWN
}

data class UserFriendlyError(
    val category: ErrorCategory,
    val title: String,
    val message: String,
    val suggestion: String,
    val httpCode: Int? = null,
    val isRecoverable: Boolean = true
) {
    fun toCompactMessage(): String = "$title — $suggestion"
}

data class AppErrorRecord(
    val id: Long,
    val timestampMs: Long,
    val source: String,
    val category: ErrorCategory,
    val title: String,
    val detail: String,
    val suggestion: String,
    val httpCode: Int? = null
)

object AppErrorHandler {
    private const val MAX_HISTORY = 60
    private val idCounter = AtomicLong(1L)
    private val _recentErrors = MutableStateFlow<List<AppErrorRecord>>(emptyList())
    val recentErrors: StateFlow<List<AppErrorRecord>> = _recentErrors.asStateFlow()

    fun classify(
        throwable: Throwable? = null,
        rawMessage: String? = null,
        httpCode: Int? = null
    ): UserFriendlyError {
        val causes = if (throwable != null) {
            generateSequence(throwable) { it.cause }.toList()
        } else emptyList()

        val combinedMsg = buildString {
            if (!rawMessage.isNullOrBlank()) append(rawMessage).append(' ')
            causes.forEach { t ->
                t.message?.takeIf { it.isNotBlank() }?.let { append(it).append(' ') }
            }
        }.trim()
        val lower = combinedMsg.lowercase(Locale.US)

        val detectedHttpCode = httpCode
            ?: extractHttpCodeFromCauses(causes)
            ?: extractHttpCodeFromText(combinedMsg)

        if (lower.contains("drm") || lower.contains("widevine") || lower.contains("sample-aes")) {
            return UserFriendlyError(
                category = ErrorCategory.DRM_PROTECTED,
                title = "DRM-protected stream",
                message = combinedMsg.ifBlank { "Protected DRM stream cannot be downloaded." },
                suggestion = "This media is encrypted by the publisher. Try another stream or open in Browser.",
                httpCode = detectedHttpCode,
                isRecoverable = false
            )
        }

        if (lower.contains("enospc") || lower.contains("no space left") || lower.contains("not enough space")) {
            return UserFriendlyError(
                category = ErrorCategory.STORAGE_FULL,
                title = "Device storage full",
                message = combinedMsg.ifBlank { "Insufficient free storage to write media file." },
                suggestion = "Free up space in device storage or clear completed transfers, then tap Retry.",
                httpCode = detectedHttpCode
            )
        }

        if (lower.contains("text/html") || lower.contains("html page instead") || lower.contains("<!doctype html")) {
            return UserFriendlyError(
                category = ErrorCategory.INVALID_HTML_PAYLOAD,
                title = "Link returned a web page",
                message = combinedMsg.ifBlank { "Server returned an HTML page instead of a media stream." },
                suggestion = "Tap Re-capture to open the page in Browser and play the video briefly.",
                httpCode = detectedHttpCode
            )
        }

        if (detectedHttpCode != null) {
            when (detectedHttpCode) {
                401, 403, 410 -> return UserFriendlyError(
                    category = ErrorCategory.STREAM_EXPIRED,
                    title = "Stream link expired or blocked (HTTP $detectedHttpCode)",
                    message = combinedMsg.ifBlank { "CDN rejected request with HTTP $detectedHttpCode." },
                    suggestion = "Tap Retry to refresh the stream link or Re-capture it in IDM Browser.",
                    httpCode = detectedHttpCode
                )
                404 -> return UserFriendlyError(
                    category = ErrorCategory.STREAM_BLOCKED,
                    title = "Stream not found (HTTP 404)",
                    message = combinedMsg.ifBlank { "Remote media URL returned HTTP 404." },
                    suggestion = "This stream URL was removed or rotated. Try Re-capture in Browser or pick another quality.",
                    httpCode = 404
                )
                429 -> return UserFriendlyError(
                    category = ErrorCategory.NETWORK_TIMEOUT,
                    title = "Host rate limit (HTTP 429)",
                    message = combinedMsg.ifBlank { "Too many requests to media server." },
                    suggestion = "Wait a few seconds, reduce concurrent downloads in Settings, and tap Retry.",
                    httpCode = 429
                )
                in 500..599 -> return UserFriendlyError(
                    category = ErrorCategory.NETWORK_TIMEOUT,
                    title = "Server temporarily unavailable (HTTP $detectedHttpCode)",
                    message = combinedMsg.ifBlank { "Media server returned HTTP $detectedHttpCode." },
                    suggestion = "Tap Retry shortly to resume transfer.",
                    httpCode = detectedHttpCode
                )
                else -> return UserFriendlyError(
                    category = ErrorCategory.STREAM_BLOCKED,
                    title = "Transfer rejected (HTTP $detectedHttpCode)",
                    message = combinedMsg.ifBlank { "Server returned HTTP $detectedHttpCode." },
                    suggestion = "Try another quality option or Re-capture the link in Browser.",
                    httpCode = detectedHttpCode
                )
            }
        }

        if (causes.any { it is UnknownHostException || it is ConnectException } ||
            lower.contains("unknownhost") || lower.contains("failed to connect") ||
            lower.contains("unable to resolve host")
        ) {
            return UserFriendlyError(
                category = ErrorCategory.NETWORK_DNS,
                title = "Cannot reach media server",
                message = combinedMsg.ifBlank { "Network connection or DNS lookup failed." },
                suggestion = "Check your internet or Wi-Fi connection and tap Retry."
            )
        }

        if (causes.any { it is SocketTimeoutException } || lower.contains("timeout") || lower.contains("timed out")) {
            return UserFriendlyError(
                category = ErrorCategory.NETWORK_TIMEOUT,
                title = "Connection timed out",
                message = combinedMsg.ifBlank { "Server took too long to respond." },
                suggestion = "Tap Retry to resume from downloaded bytes."
            )
        }

        if (causes.any { it is SSLException } || lower.contains("ssl") || lower.contains("handshake") || lower.contains("cert")) {
            return UserFriendlyError(
                category = ErrorCategory.SSL_ERROR,
                title = "Secure TLS handshake failed",
                message = combinedMsg.ifBlank { "Could not establish encrypted connection to host." },
                suggestion = "Check device date/time or VPN/proxy settings, then Retry."
            )
        }

        if (lower.contains("mediamuxer") || lower.contains("mediaextractor") || lower.contains("mediacodec") ||
            lower.contains("no playable video track") || lower.contains("no audio track") ||
            lower.contains("mux") || lower.contains("codec")
        ) {
            return UserFriendlyError(
                category = ErrorCategory.MUXER_CODEC,
                title = "Audio/video merge failed",
                message = combinedMsg.ifBlank { "Failed to combine or decode media tracks." },
                suggestion = "Try selecting another quality (MP4 or HLS) or Re-capture in Browser."
            )
        }

        if (causes.any { it::class.java.simpleName.contains("PlaybackException") } ||
            lower.contains("error_code") || lower.contains("playback error")
        ) {
            return UserFriendlyError(
                category = ErrorCategory.PLAYER_PLAYBACK,
                title = "Stream playback failed",
                message = combinedMsg.ifBlank { "Player could not decode or fetch stream." },
                suggestion = "Try switching quality, tapping Retry, or opening in Browser."
            )
        }

        return UserFriendlyError(
            category = ErrorCategory.UNKNOWN,
            title = if (combinedMsg.isNotBlank()) "Transfer or playback issue" else "Unexpected error",
            message = combinedMsg.ifBlank { "An unexpected error occurred." },
            suggestion = "Tap Retry or Re-capture the stream in Browser."
        )
    }

    fun record(
        source: String,
        throwable: Throwable? = null,
        rawMessage: String? = null,
        httpCode: Int? = null
    ): UserFriendlyError {
        val classified = classify(throwable, rawMessage, httpCode)
        val detail = listOfNotNull(
            rawMessage?.takeIf { it.isNotBlank() },
            throwable?.message?.takeIf { it.isNotBlank() && it != rawMessage }
        ).joinToString(" | ").ifBlank { classified.message }

        val now = System.currentTimeMillis()
        synchronized(this) {
            val current = _recentErrors.value
            val latest = current.firstOrNull()
            if (latest != null &&
                latest.source == source &&
                latest.title == classified.title &&
                latest.detail == detail &&
                (now - latest.timestampMs) < 1500L
            ) {
                return classified
            }
            val entry = AppErrorRecord(
                id = idCounter.getAndIncrement(),
                timestampMs = now,
                source = source,
                category = classified.category,
                title = classified.title,
                detail = detail.take(240),
                suggestion = classified.suggestion,
                httpCode = classified.httpCode
            )
            _recentErrors.value = (listOf(entry) + current).take(MAX_HISTORY)
        }
        return classified
    }

    fun clearHistory() {
        synchronized(this) {
            _recentErrors.value = emptyList()
        }
    }

    fun formatDiagnosticsText(): String {
        val records = _recentErrors.value
        if (records.isEmpty()) return "No errors recorded in this session."
        val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
        return records.joinToString("\n\n") { rec ->
            val timeStr = fmt.format(Date(rec.timestampMs))
            "[$timeStr] [${rec.source}] ${rec.title}\nDetail: ${rec.detail}\nAction: ${rec.suggestion}"
        }
    }

    fun createCoroutineExceptionHandler(source: String): CoroutineExceptionHandler {
        return CoroutineExceptionHandler { _, throwable ->
            if (throwable !is CancellationException) {
                record(source = source, throwable = throwable)
            }
        }
    }

    private fun extractHttpCodeFromCauses(causes: List<Throwable>): Int? {
        for (c in causes) {
            // Check statusCode / responseCode fields on custom or Media3 HttpDataSource exceptions
            val codeFromProp = runCatching {
                val cls = c::class.java
                val field = cls.declaredFields.firstOrNull {
                    it.name == "statusCode" || it.name == "responseCode"
                }
                if (field != null) {
                    field.isAccessible = true
                    field.getInt(c)
                } else null
            }.getOrNull()
            if (codeFromProp != null && codeFromProp in 400..599) return codeFromProp
        }
        return null
    }

    private fun extractHttpCodeFromText(text: String): Int? {
        if (text.isBlank()) return null
        val match = Regex("(?:HTTP|status|response(?:\\s+code)?)\\s*[:=]?\\s*([45]\\d{2})", RegexOption.IGNORE_CASE)
            .find(text)
            ?: Regex("\\b(401|403|404|410|416|429|500|502|503|504)\\b").find(text)
        return match?.groupValues?.getOrNull(1)?.toIntOrNull()
    }
}
