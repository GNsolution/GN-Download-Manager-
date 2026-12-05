package com.example.download

import android.net.Uri
import android.webkit.MimeTypeMap
import com.example.security.UrlSecurityValidator
import com.example.util.FormatUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

data class UrlProbeResult(
    val finalUrl: String,
    val fileName: String,
    val mimeType: String,
    val totalBytes: Long,
    val supportsRange: Boolean,
    val statusCode: Int,
    val error: String? = null
)

class DownloadProber(
    private val client: OkHttpClient = defaultOkHttpClient()
) {
    suspend fun probe(
        rawUrl: String,
        headers: Map<String, String> = emptyMap()
    ): UrlProbeResult = withContext(Dispatchers.IO) {
        val normalizedUrl = normalizeUrl(rawUrl)
        if (!UrlSecurityValidator.isSafeNetworkTarget(normalizedUrl)) {
            return@withContext UrlProbeResult(
                finalUrl = rawUrl,
                fileName = "invalid_url",
                mimeType = "application/octet-stream",
                totalBytes = -1L,
                supportsRange = false,
                statusCode = 0,
                error = "Only public HTTP and HTTPS URLs are supported."
            )
        }

        // First try HEAD
        val headResult = runCatching {
            val reqBuilder = Request.Builder()
                .url(normalizedUrl)
                .head()
                .header("User-Agent", DESKTOP_UA)
                .header("Accept", "*/*")
            headers.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) reqBuilder.header(k, v) }
            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful && resp.code != 405 && resp.code != 501) {
                    return@use null
                }
                val contentLength = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                val acceptRanges = resp.header("Accept-Ranges").orEmpty()
                val supportsRange = acceptRanges.equals("bytes", ignoreCase = true) && contentLength > 0L
                val mime = resp.header("Content-Type")?.substringBefore(';')?.trim()
                    ?: guessMimeFromUrl(resp.request.url.toString())
                val fileName = resolveFileName(
                    url = resp.request.url.toString(),
                    contentDisposition = resp.header("Content-Disposition"),
                    mimeType = mime
                )
                if (resp.isSuccessful && contentLength > 0L) {
                    UrlProbeResult(
                        finalUrl = resp.request.url.toString(),
                        fileName = fileName,
                        mimeType = mime,
                        totalBytes = contentLength,
                        supportsRange = supportsRange,
                        statusCode = resp.code
                    )
                } else null
            }
        }.getOrNull()

        if (headResult != null) return@withContext headResult

        // Fallback 1: GET with Range: bytes=0-0
        val rangeResult = runCatching {
            val reqBuilder = Request.Builder()
                .url(normalizedUrl)
                .get()
                .header("Range", "bytes=0-0")
                .header("User-Agent", DESKTOP_UA)
                .header("Accept", "*/*")
            headers.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) reqBuilder.header(k, v) }
            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful && resp.code != 206) {
                    return@use null to resp.code
                }

                val isPartial = resp.code == 206
                val contentRange = resp.header("Content-Range")
                val totalFromRange = parseTotalFromContentRange(contentRange)
                val totalBytes = when {
                    totalFromRange > 0L -> totalFromRange
                    !isPartial -> resp.header("Content-Length")?.toLongOrNull() ?: -1L
                    else -> -1L
                }
                val acceptRanges = resp.header("Accept-Ranges").orEmpty()
                val supportsRange = (isPartial || acceptRanges.equals("bytes", ignoreCase = true)) && totalBytes > 0L
                val mime = resp.header("Content-Type")?.substringBefore(';')?.trim()
                    ?: guessMimeFromUrl(resp.request.url.toString())
                val fileName = resolveFileName(
                    url = resp.request.url.toString(),
                    contentDisposition = resp.header("Content-Disposition"),
                    mimeType = mime
                )
                UrlProbeResult(
                    finalUrl = resp.request.url.toString(),
                    fileName = fileName,
                    mimeType = mime,
                    totalBytes = totalBytes,
                    supportsRange = supportsRange,
                    statusCode = resp.code
                ) to resp.code
            }
        }.getOrNull()

        if (rangeResult?.first != null) return@withContext rangeResult.first!!

        // Fallback 2: Plain GET without Range (some CDNs reject Range: bytes=0-0 with 403/416/400)
        return@withContext runCatching {
            val reqBuilder = Request.Builder()
                .url(normalizedUrl)
                .get()
                .header("User-Agent", DESKTOP_UA)
                .header("Accept", "*/*")
            headers.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) reqBuilder.header(k, v) }
            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@use UrlProbeResult(
                        finalUrl = resp.request.url.toString(),
                        fileName = resolveFileName(resp.request.url.toString(), null, "application/octet-stream"),
                        mimeType = "application/octet-stream",
                        totalBytes = -1L,
                        supportsRange = false,
                        statusCode = resp.code,
                        error = "Server responded with HTTP ${resp.code}"
                    )
                }
                val totalBytes = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                val acceptRanges = resp.header("Accept-Ranges").orEmpty()
                val supportsRange = acceptRanges.equals("bytes", ignoreCase = true) && totalBytes > 0L
                val mime = resp.header("Content-Type")?.substringBefore(';')?.trim()
                    ?: guessMimeFromUrl(resp.request.url.toString())
                val fileName = resolveFileName(
                    url = resp.request.url.toString(),
                    contentDisposition = resp.header("Content-Disposition"),
                    mimeType = mime
                )
                UrlProbeResult(
                    finalUrl = resp.request.url.toString(),
                    fileName = fileName,
                    mimeType = mime,
                    totalBytes = totalBytes,
                    supportsRange = supportsRange,
                    statusCode = resp.code
                )
            }
        }.getOrElse { err ->
            UrlProbeResult(
                finalUrl = normalizedUrl,
                fileName = resolveFileName(normalizedUrl, null, "application/octet-stream"),
                mimeType = "application/octet-stream",
                totalBytes = -1L,
                supportsRange = false,
                statusCode = rangeResult?.second ?: 0,
                error = err.message ?: "Network probe failed"
            )
        }
    }

    private fun parseTotalFromContentRange(header: String?): Long {
        if (header.isNullOrBlank()) return -1L
        val slashIndex = header.lastIndexOf('/')
        if (slashIndex == -1 || slashIndex == header.lastIndex) return -1L
        val totalPart = header.substring(slashIndex + 1).trim()
        return if (totalPart == "*") -1L else totalPart.toLongOrNull() ?: -1L
    }

    private fun resolveFileName(
        url: String,
        contentDisposition: String?,
        mimeType: String
    ): String {
        if (!contentDisposition.isNullOrBlank()) {
            val utf8Match = Regex("filename\\*=UTF-8''([^;]+)", RegexOption.IGNORE_CASE)
                .find(contentDisposition)?.groupValues?.getOrNull(1)
            if (!utf8Match.isNullOrBlank()) {
                return FormatUtils.sanitizeFileName(URLDecoder.decode(utf8Match, "UTF-8"))
            }
            val plainMatch = Regex("filename=\"?([^\";]+)\"?", RegexOption.IGNORE_CASE)
                .find(contentDisposition)?.groupValues?.getOrNull(1)
            if (!plainMatch.isNullOrBlank()) {
                return FormatUtils.sanitizeFileName(plainMatch)
            }
        }

        val lastSegment = Uri.parse(url).lastPathSegment
        if (!lastSegment.isNullOrBlank() && lastSegment.contains('.')) {
            return FormatUtils.sanitizeFileName(lastSegment)
        }
        val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType) ?: "bin"
        val base = lastSegment?.takeIf { it.isNotBlank() } ?: "gn_file_${System.currentTimeMillis()}"
        return FormatUtils.sanitizeFileName("$base.$ext")
    }

    private fun guessMimeFromUrl(url: String): String {
        val ext = MimeTypeMap.getFileExtensionFromUrl(url)?.lowercase().orEmpty()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: "application/octet-stream"
    }

    private fun normalizeUrl(input: String): String {
        val trimmed = input.trim()
        return if (trimmed.contains("://")) trimmed else "https://$trimmed"
    }

    companion object {
        const val DESKTOP_UA =
            "Mozilla/5.0 (Linux; Android 15; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

        const val CHROME_DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        private val sharedCookieJar by lazy { com.example.network.WebViewCookieJar() }

        private val sharedClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .dns(UrlSecurityValidator.safeDns())
                .cookieJar(sharedCookieJar)
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(45, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .addInterceptor { chain ->
                    val orig = chain.request()
                    val firstReq = orig.newBuilder()
                        .apply {
                            if (orig.header("User-Agent").isNullOrBlank()) {
                                header("User-Agent", DESKTOP_UA)
                            }
                            if (orig.header("Accept").isNullOrBlank()) {
                                header("Accept", "*/*")
                            }
                            if (orig.header("Accept-Language").isNullOrBlank()) {
                                header("Accept-Language", "en-US,en;q=0.9")
                            }
                        }
                        .build()

                    val response = chain.proceed(firstReq)
                    if (response.code != 403 && response.code != 401) {
                        return@addInterceptor response
                    }

                    response.close()
                    val originBase = "${orig.url.scheme}://${orig.url.host}"
                    val currentUa = firstReq.header("User-Agent").orEmpty()
                    val altUa = if (currentUa == CHROME_DESKTOP_UA) DESKTOP_UA else CHROME_DESKTOP_UA

                    val retryBuilder = firstReq.newBuilder()
                        .header("User-Agent", altUa)
                        .removeHeader("Icy-MetaData")

                    if (firstReq.header("Referer").isNullOrBlank()) {
                        retryBuilder.header("Referer", "$originBase/")
                        retryBuilder.header("Origin", originBase)
                    } else if (orig.url.host.endsWith("archive.org")) {
                        retryBuilder.header("Referer", "https://archive.org/")
                    }

                    val retryResp = chain.proceed(retryBuilder.build())
                    if (retryResp.code != 403 && retryResp.code != 401) {
                        return@addInterceptor retryResp
                    }

                    // Final retry without Referer/Origin in case hotlink rule forbids cross-origin header
                    if (orig.header("Referer") != null || firstReq.header("Referer") != null) {
                        retryResp.close()
                        val bareReq = firstReq.newBuilder()
                            .header("User-Agent", CHROME_DESKTOP_UA)
                            .removeHeader("Referer")
                            .removeHeader("Origin")
                            .removeHeader("Icy-MetaData")
                            .build()
                        return@addInterceptor chain.proceed(bareReq)
                    }

                    retryResp
                }
                .build()
        }

        fun defaultOkHttpClient(): OkHttpClient = sharedClient
    }
}
