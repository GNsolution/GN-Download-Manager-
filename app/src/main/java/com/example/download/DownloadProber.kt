package com.example.download

import android.net.Uri
import android.webkit.MimeTypeMap
import com.example.security.UrlSecurityValidator
import com.example.util.FormatUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

data class UrlProbeResult(
    val finalUrl: String,
    val fileName: String,
    val mimeType: String,
    val totalBytes: Long,
    val supportsRange: Boolean,
    val statusCode: Int,
    val error: String? = null,
    val effectiveHeaders: Map<String, String> = emptyMap()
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

        if (com.example.browser.SnifferUrlMatcher.isSabrOrUmpEnvelopeUrl(normalizedUrl)) {
            return@withContext UrlProbeResult(
                finalUrl = normalizedUrl,
                fileName = "invalid_stream",
                mimeType = "application/vnd.yt-ump",
                totalBytes = -1L,
                supportsRange = false,
                statusCode = 422,
                error = "Rejected YouTube SABR/UMP control stream"
            )
        }

        val initialSafeHeaders = sanitizeCdnHeaders(normalizedUrl, headers, stripCookies = false)
        val expectPlaylist = normalizedUrl.contains(".m3u8", true) || normalizedUrl.contains(".mpd", true)

        // First try HEAD
        val headResult = runCatching {
            val req = buildProbeRequest(normalizedUrl, initialSafeHeaders, isHead = true, rangeHeader = null)
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful && resp.code != 405 && resp.code != 501) {
                    return@use null
                }
                val contentLength = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                val acceptRanges = resp.header("Accept-Ranges").orEmpty()
                val supportsRange = acceptRanges.equals("bytes", ignoreCase = true) && contentLength > 0L
                val mime = resp.header("Content-Type")?.substringBefore(';')?.trim()
                    ?: guessMimeFromUrl(resp.request.url.toString())
                if (isNonMediaContentType(mime, expectPlaylist)) {
                    return@use null
                }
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
                        statusCode = resp.code,
                        effectiveHeaders = initialSafeHeaders
                    )
                } else null
            }
        }.getOrNull()

        if (headResult != null) return@withContext headResult

        // Fallback 1: GET with Range: bytes=0-0
        val rangeResult = runCatching {
            val req = buildProbeRequest(normalizedUrl, initialSafeHeaders, isHead = false, rangeHeader = "bytes=0-0")
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful && resp.code != 206) {
                    return@use null to resp.code
                }
                parseSuccessProbeResponse(resp, initialSafeHeaders) to resp.code
            }
        }.getOrNull()

        if (rangeResult?.first != null) return@withContext rangeResult.first!!

        // Fallback 2: Plain GET without Range (some CDNs reject Range: bytes=0-0 with 403/416/400)
        val plainResult = runCatching {
            val req = buildProbeRequest(normalizedUrl, initialSafeHeaders, isHead = false, rangeHeader = null)
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@use UrlProbeResult(
                        finalUrl = resp.request.url.toString(),
                        fileName = resolveFileName(resp.request.url.toString(), null, "application/octet-stream"),
                        mimeType = "application/octet-stream",
                        totalBytes = -1L,
                        supportsRange = false,
                        statusCode = resp.code,
                        error = "Server responded with HTTP ${resp.code}",
                        effectiveHeaders = initialSafeHeaders
                    )
                }
                parseSuccessProbeResponse(resp, initialSafeHeaders)
            }
        }.getOrElse { err ->
            UrlProbeResult(
                finalUrl = normalizedUrl,
                fileName = resolveFileName(normalizedUrl, null, "application/octet-stream"),
                mimeType = "application/octet-stream",
                totalBytes = -1L,
                supportsRange = false,
                statusCode = rangeResult?.second ?: 0,
                error = err.message ?: "Network probe failed",
                effectiveHeaders = initialSafeHeaders
            )
        }

        if (plainResult.error == null) return@withContext plainResult

        // Fallback 3: IPv4-first + bare/no-cookie retries for IPv4-bound (&ip=) or strict CDNs
        val bareNoCookieHeaders = sanitizeCdnHeaders(normalizedUrl, headers, stripCookies = true)
            .ifEmpty { mapOf("User-Agent" to (headers["User-Agent"] ?: DESKTOP_UA)) }

        val fallbackStrategies = listOf(
            rawIpv4CookieClient to initialSafeHeaders,
            rawNoCookieIpv4Client to bareNoCookieHeaders,
            rawNoCookieIpv4Client to mapOf("User-Agent" to CHROME_DESKTOP_UA)
        )

        for ((fallbackClient, hdrs) in fallbackStrategies) {
            val hit = runCatching {
                val req = buildProbeRequest(normalizedUrl, hdrs, isHead = false, rangeHeader = "bytes=0-0")
                fallbackClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful || resp.code == 206) {
                        return@use parseSuccessProbeResponse(resp, hdrs)
                    }
                    null
                }
            }.getOrNull()
            if (hit != null) return@withContext hit
        }

        return@withContext plainResult
    }

    private fun buildProbeRequest(
        url: String,
        headers: Map<String, String>,
        isHead: Boolean,
        rangeHeader: String?
    ): Request {
        val ua = headers.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value
            ?.takeIf { it.isNotBlank() } ?: DESKTOP_UA
        val rb = Request.Builder()
            .url(url)
            .header("User-Agent", ua)
            .header("Accept", "*/*")
        if (isHead) rb.head() else rb.get()
        if (!rangeHeader.isNullOrBlank()) rb.header("Range", rangeHeader)
        headers.forEach { (k, v) ->
            if (k.isNotBlank() && v.isNotBlank() &&
                !k.equals("User-Agent", true) &&
                !k.equals("Range", true)
            ) {
                rb.header(k, v)
            }
        }
        return rb.build()
    }

    private fun parseSuccessProbeResponse(
        resp: Response,
        effectiveHeaders: Map<String, String>
    ): UrlProbeResult {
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
        val finalUrl = resp.request.url.toString()
        val expectPlaylist = finalUrl.contains(".m3u8", true) || finalUrl.contains(".mpd", true)
        if (isNonMediaContentType(mime, expectPlaylist)) {
            return UrlProbeResult(
                finalUrl = finalUrl,
                fileName = resolveFileName(finalUrl, resp.header("Content-Disposition"), mime),
                mimeType = mime,
                totalBytes = -1L,
                supportsRange = false,
                statusCode = 422,
                error = "Server returned non-media content ($mime)",
                effectiveHeaders = effectiveHeaders
            )
        }
        val fileName = resolveFileName(
            url = finalUrl,
            contentDisposition = resp.header("Content-Disposition"),
            mimeType = mime
        )
        return UrlProbeResult(
            finalUrl = finalUrl,
            fileName = fileName,
            mimeType = mime,
            totalBytes = totalBytes,
            supportsRange = supportsRange,
            statusCode = resp.code,
            effectiveHeaders = effectiveHeaders
        )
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
        const val MIN_VALID_MEDIA_BYTES = 1024L

        const val DESKTOP_UA =
            "Mozilla/5.0 (Linux; Android 15; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

        const val CHROME_DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        const val SAFARI_IOS_UA =
            "Mozilla/5.0 (iPhone; CPU iPhone OS 18_3 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.3 Mobile/15E148 Safari/604.1"

        fun isNonMediaContentType(contentType: String?, expectPlaylist: Boolean = false): Boolean {
            val lower = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
            if (lower.isBlank()) return false
            if (lower.contains("vnd.yt-ump") ||
                lower.contains("x-protobuf") ||
                lower.contains("grpc")
            ) {
                return true
            }
            if (lower.contains("text/html") ||
                lower.contains("application/xhtml") ||
                lower.contains("application/json")
            ) {
                return true
            }
            if (!expectPlaylist && lower.startsWith("text/")) {
                return true
            }
            return false
        }

        private val sharedCookieJar by lazy { com.example.network.WebViewCookieJar() }

        // Clean base clients WITHOUT retry interceptors (prevents interceptor recursion)
        private val rawCookieClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .dns(UrlSecurityValidator.safeDns())
                .cookieJar(sharedCookieJar)
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(45, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()
        }

        private val rawIpv4CookieClient: OkHttpClient by lazy {
            rawCookieClient.newBuilder()
                .dns(UrlSecurityValidator.safeDns(preferIpv4 = true))
                .build()
        }

        private val rawNoCookieIpv4Client: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .dns(UrlSecurityValidator.safeDns(preferIpv4 = true))
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(45, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()
        }

        private val sharedClient: OkHttpClient by lazy {
            rawCookieClient.newBuilder()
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

                    val hostLower = orig.url.host.lowercase()
                    val isSignedCdn = isSignedCdnUrl(orig.url.toString())
                    if (isSignedCdn || hostLower.endsWith("googlevideo.com")) {
                        if (firstReq.header("Referer") != null ||
                            firstReq.header("Origin") != null ||
                            firstReq.header("Cookie") != null
                        ) {
                            response.close()
                            val bareCdnReq = firstReq.newBuilder()
                                .removeHeader("Referer")
                                .removeHeader("Origin")
                                .removeHeader("Cookie")
                                .removeHeader("Icy-MetaData")
                                .build()
                            return@addInterceptor chain.proceed(bareCdnReq)
                        }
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
                    } else if (hostLower.endsWith("archive.org")) {
                        retryBuilder.header("Referer", "https://archive.org/")
                    }

                    val retryResp = chain.proceed(retryBuilder.build())
                    if (retryResp.code != 403 && retryResp.code != 401) {
                        return@addInterceptor retryResp
                    }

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

        private val playbackClient: OkHttpClient by lazy {
            rawCookieClient.newBuilder()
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

                    val firstAttempt = try {
                        chain.proceed(firstReq)
                    } catch (io: IOException) {
                        // Network/IPv6 failure: attempt clean IPv4 fallback immediately
                        val bareReq = buildBareMediaRequest(firstReq, DESKTOP_UA)
                        return@addInterceptor rawNoCookieIpv4Client.newCall(bareReq).execute()
                    }

                    if (firstAttempt.isSuccessful || firstAttempt.code == 206 || firstAttempt.code == 416) {
                        return@addInterceptor firstAttempt
                    }
                    if (firstAttempt.code != 401 && firstAttempt.code != 403 && firstAttempt.code != 410) {
                        return@addInterceptor firstAttempt
                    }

                    firstAttempt.close()
                    // Fallback 1: IPv4 + bare headers + no cookies (fixes IPv4-bound googlevideo & hotlink rules)
                    val bareIpv4Req = buildBareMediaRequest(firstReq, firstReq.header("User-Agent") ?: DESKTOP_UA)
                    val secondAttempt = runCatching {
                        rawNoCookieIpv4Client.newCall(bareIpv4Req).execute()
                    }.getOrNull()
                    if (secondAttempt != null && (secondAttempt.isSuccessful || secondAttempt.code == 206)) {
                        return@addInterceptor secondAttempt
                    }
                    secondAttempt?.close()

                    // Fallback 2: Same-origin Referer + Desktop UA over IPv4 for Archive / Wikimedia / CDNs
                    val originBase = "${orig.url.scheme}://${orig.url.host}"
                    val altReq = firstReq.newBuilder()
                        .header("User-Agent", CHROME_DESKTOP_UA)
                        .apply {
                            if (!isSignedCdnUrl(orig.url.toString())) {
                                header("Referer", "$originBase/")
                            } else {
                                removeHeader("Referer")
                                removeHeader("Origin")
                                removeHeader("Cookie")
                            }
                        }
                        .removeHeader("Icy-MetaData")
                        .build()
                    rawIpv4CookieClient.newCall(altReq).execute()
                }
                .build()
        }

        private fun buildBareMediaRequest(source: Request, userAgent: String): Request {
            return source.newBuilder()
                .header("User-Agent", userAgent)
                .header("Accept", "*/*")
                .removeHeader("Origin")
                .removeHeader("Referer")
                .removeHeader("Cookie")
                .removeHeader("Icy-MetaData")
                .build()
        }

        fun isSignedCdnUrl(url: String): Boolean {
            val lower = url.lowercase()
            return lower.contains("googlevideo.com") ||
                lower.contains("&ip=") ||
                lower.contains("?ip=") ||
                lower.contains("expire=") ||
                lower.contains("lsig=") ||
                lower.contains("fbcdn.net") ||
                lower.contains("cdninstagram.com") ||
                lower.contains("tiktokcdn.com")
        }

        fun sanitizeCdnHeaders(
            url: String,
            headers: Map<String, String>,
            stripCookies: Boolean = false
        ): Map<String, String> {
            if (headers.isEmpty()) return emptyMap()
            val signedCdn = isSignedCdnUrl(url)
            val isGoogleVideo = url.contains("googlevideo.com", ignoreCase = true)
            return headers.filterKeys { k ->
                if (k.isBlank()) return@filterKeys false
                if (k.equals("Range", true) || k.equals("Icy-MetaData", true)) return@filterKeys false
                if (isGoogleVideo || signedCdn) {
                    if (k.equals("Origin", true) || k.equals("Referer", true)) return@filterKeys false
                    if (stripCookies && k.equals("Cookie", true)) return@filterKeys false
                }
                true
            }
        }

        fun appendOrReplaceQueryRange(url: String, startByte: Long, endByte: Long?): String {
            val qIdx = url.indexOf('?')
            val rangeVal = if (endByte != null && endByte >= startByte) "$startByte-$endByte" else "$startByte-"
            if (qIdx == -1) return "$url?range=$rangeVal"
            val base = url.substring(0, qIdx)
            val params = url.substring(qIdx + 1)
                .split('&')
                .filter { it.isNotBlank() && !it.startsWith("range=", ignoreCase = true) }
            return "$base?${(params + "range=$rangeVal").joinToString("&")}"
        }

        private fun parseRangeHeaderBounds(rangeHeader: String?): Pair<Long, Long?>? {
            if (rangeHeader.isNullOrBlank()) return null
            val match = Regex("bytes\\s*=\\s*(\\d+)-(\\d*)", RegexOption.IGNORE_CASE).find(rangeHeader)
                ?: return null
            val start = match.groupValues.getOrNull(1)?.toLongOrNull() ?: return null
            val end = match.groupValues.getOrNull(2)?.takeIf { it.isNotBlank() }?.toLongOrNull()
            return start to end
        }

        fun executeResilientCall(
            url: String,
            headers: Map<String, String> = emptyMap(),
            rangeHeader: String? = null,
            includeChunkedFallback: Boolean = false,
            primaryClient: OkHttpClient = sharedClient
        ): Response {
            val cleanHeaders = sanitizeCdnHeaders(url, headers, stripCookies = false)
            val bareNoCookieHeaders = sanitizeCdnHeaders(url, headers, stripCookies = true)
            val signedCdn = isSignedCdnUrl(url)
            val isGoogleVideo = url.contains("googlevideo.com", ignoreCase = true) ||
                url.contains("/videoplayback", ignoreCase = true)

            data class CallPlan(
                val client: OkHttpClient,
                val hdrs: Map<String, String>,
                val range: String?,
                val requestUrl: String = url
            )

            val plans = buildList {
                add(CallPlan(primaryClient, cleanHeaders, rangeHeader))
                add(CallPlan(rawIpv4CookieClient, cleanHeaders, rangeHeader))
                add(
                    CallPlan(
                        rawNoCookieIpv4Client,
                        bareNoCookieHeaders + ("User-Agent" to (bareNoCookieHeaders["User-Agent"] ?: DESKTOP_UA)),
                        rangeHeader
                    )
                )
                add(
                    CallPlan(
                        rawNoCookieIpv4Client,
                        bareNoCookieHeaders + ("User-Agent" to CHROME_DESKTOP_UA),
                        rangeHeader
                    )
                )
                if (isGoogleVideo) {
                    val parsedBounds = parseRangeHeaderBounds(rangeHeader)
                    if (parsedBounds != null) {
                        val queryUrl = appendOrReplaceQueryRange(url, parsedBounds.first, parsedBounds.second)
                        add(
                            CallPlan(
                                rawNoCookieIpv4Client,
                                bareNoCookieHeaders + ("User-Agent" to (bareNoCookieHeaders["User-Agent"] ?: DESKTOP_UA)),
                                null,
                                queryUrl
                            )
                        )
                    } else if (includeChunkedFallback) {
                        val queryUrl = appendOrReplaceQueryRange(url, 0L, 8_388_607L)
                        add(
                            CallPlan(
                                rawNoCookieIpv4Client,
                                bareNoCookieHeaders + ("User-Agent" to (bareNoCookieHeaders["User-Agent"] ?: DESKTOP_UA)),
                                null,
                                queryUrl
                            )
                        )
                        add(
                            CallPlan(
                                rawNoCookieIpv4Client,
                                bareNoCookieHeaders + ("User-Agent" to SAFARI_IOS_UA),
                                null,
                                appendOrReplaceQueryRange(url, 0L, 4_194_303L)
                            )
                        )
                    }
                }
                if (!signedCdn) {
                    val hostOrigin = runCatching {
                        val parsed = java.net.URI(url)
                        "${parsed.scheme ?: "https"}://${parsed.host}"
                    }.getOrNull()
                    if (!hostOrigin.isNullOrBlank()) {
                        add(
                            CallPlan(
                                rawIpv4CookieClient,
                                cleanHeaders + mapOf(
                                    "Referer" to "$hostOrigin/",
                                    "Origin" to hostOrigin,
                                    "User-Agent" to SAFARI_IOS_UA
                                ),
                                rangeHeader
                            )
                        )
                    }
                }
                if (includeChunkedFallback && rangeHeader == null) {
                    add(
                        CallPlan(
                            rawNoCookieIpv4Client,
                            bareNoCookieHeaders + ("User-Agent" to DESKTOP_UA),
                            "bytes=0-8388607"
                        )
                    )
                    add(
                        CallPlan(
                            rawNoCookieIpv4Client,
                            bareNoCookieHeaders + ("User-Agent" to SAFARI_IOS_UA),
                            "bytes=0-4194303"
                        )
                    )
                }
            }

            var lastResponse: Response? = null
            var lastException: IOException? = null

            for (plan in plans) {
                val reqBuilder = Request.Builder()
                    .url(plan.requestUrl)
                    .get()
                    .header("User-Agent", plan.hdrs["User-Agent"] ?: DESKTOP_UA)
                    .header("Accept", "*/*")
                plan.hdrs.forEach { (k, v) ->
                    if (k.isNotBlank() && v.isNotBlank() &&
                        !k.equals("User-Agent", true) &&
                        !k.equals("Range", true)
                    ) {
                        reqBuilder.header(k, v)
                    }
                }
                if (!plan.range.isNullOrBlank()) {
                    reqBuilder.header("Range", plan.range)
                }

                try {
                    val resp = plan.client.newCall(reqBuilder.build()).execute()
                    if (resp.isSuccessful || resp.code == 206 || resp.code == 416) {
                        lastResponse?.close()
                        return resp
                    }
                    // Keep attempting fallbacks on 401/403/410 or 400 (range rejection)
                    lastResponse?.close()
                    lastResponse = resp
                    if (resp.code !in setOf(400, 401, 403, 410)) {
                        return resp
                    }
                } catch (io: IOException) {
                    lastException = io
                }
            }

            lastResponse?.let { return it }
            throw lastException ?: IOException("All HTTP transfer attempts failed for $url")
        }

        fun defaultOkHttpClient(): OkHttpClient = sharedClient

        fun ipv4OkHttpClient(): OkHttpClient = rawIpv4CookieClient

        fun noCookieIpv4OkHttpClient(): OkHttpClient = rawNoCookieIpv4Client

        fun playbackOkHttpClient(): OkHttpClient = playbackClient
    }
}
