package com.example.download

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.example.browser.DetectorAssetLoader
import com.example.browser.SnifferUrlMatcher
import com.example.nativeengine.MediaMagicType
import com.example.nativeengine.NativeTransferBridge
import com.example.security.UrlSecurityValidator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

/**
 * Executes chunked, windowed streaming fetches inside a live or lightweight reusable offscreen
 * Chromium WebView session via assets/detector/chunk_bridge.js and writes decoded bytes directly
 * to disk at exact byte offsets using the C++ JNI engine.
 */
class ChromiumStreamBridge(
    private val context: Context
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val activeTransfers = ConcurrentHashMap<String, TransferSession>()
    private val activeTextRequests = ConcurrentHashMap<String, CompletableDeferred<String>>()
    private val offscreenMutex = Mutex()

    @Volatile
    private var liveWebViewRef: WeakReference<WebView>? = null

    @Volatile
    private var livePageUrl: String = ""

    private var cachedBridgeWebView: WebView? = null
    private var cachedBridgeOrigin: String = ""
    private var cachedBridgeUa: String = ""

    private data class TransferSession(
        val id: String,
        val destFile: File,
        val baseWrittenBeforeWindow: Long,
        val windowBytesWritten: AtomicLong = AtomicLong(0L),
        val lastActivityAtMs: AtomicLong = AtomicLong(System.currentTimeMillis()),
        val expectedTotal: AtomicLong = AtomicLong(-1L),
        val verifiedFirstChunk: AtomicBoolean = AtomicBoolean(false),
        val onProgress: (deltaBytes: Long, totalWritten: Long, expectedTotal: Long) -> Unit,
        val deferred: CompletableDeferred<Long>
    )

    val jsInterface: Any = object {
        @JavascriptInterface
        fun onTransferChunk(
            transferId: String?,
            offset: Long,
            base64Data: String?,
            expectedTotalBytes: Long
        ): Boolean {
            val id = transferId ?: return false
            val session = activeTransfers[id] ?: return false
            session.lastActivityAtMs.set(System.currentTimeMillis())
            if (expectedTotalBytes > 0L) {
                session.expectedTotal.set(expectedTotalBytes)
            }
            if (base64Data.isNullOrEmpty()) return true

            val written = NativeTransferBridge.decodeBase64AndWrite(
                file = session.destFile,
                offset = offset.coerceAtLeast(0L),
                base64Chunk = base64Data
            )
            if (written < 0L) {
                session.deferred.completeExceptionally(IOException("C++ JNI chunk write failed ($written)"))
                return false
            }
            if (offset == 0L && session.verifiedFirstChunk.compareAndSet(false, true)) {
                val magic = NativeTransferBridge.inspectFileMagic(session.destFile)
                if (magic == MediaMagicType.HTML) {
                    session.destFile.delete()
                    session.deferred.completeExceptionally(
                        IOException("Chromium fetch received text/html instead of media stream")
                    )
                    return false
                }
            }
            val windowTotal = session.windowBytesWritten.addAndGet(written)
            val cumulativeWritten = session.baseWrittenBeforeWindow + windowTotal
            session.onProgress(written, cumulativeWritten, session.expectedTotal.get())
            return true
        }

        @JavascriptInterface
        fun onTransferComplete(transferId: String?, totalBytesReported: Long) {
            val session = transferId?.let { activeTransfers.remove(it) } ?: return
            val windowTotal = session.windowBytesWritten.get()
            val endOffset = (session.baseWrittenBeforeWindow + windowTotal).coerceAtLeast(totalBytesReported)
            session.deferred.complete(endOffset)
        }

        @JavascriptInterface
        fun onTransferError(transferId: String?, statusCode: Int, message: String?) {
            val session = transferId?.let { activeTransfers.remove(it) } ?: return
            val errMsg = message?.takeIf { it.isNotBlank() } ?: "Chromium transfer error"
            if (statusCode in setOf(401, 403, 410)) {
                session.deferred.completeExceptionally(HttpStreamExpiredException(statusCode, errMsg))
            } else {
                session.deferred.completeExceptionally(IOException("HTTP $statusCode: $errMsg"))
            }
        }

        @JavascriptInterface
        fun onTextResult(requestId: String?, statusCode: Int, body: String?, error: String?) {
            val def = requestId?.let { activeTextRequests.remove(it) } ?: return
            if (statusCode in 200..299 && body != null) {
                def.complete(body)
            } else {
                val errMsg = error?.takeIf { it.isNotBlank() } ?: "HTTP $statusCode"
                if (statusCode in setOf(401, 403, 410)) {
                    def.completeExceptionally(HttpStreamExpiredException(statusCode, errMsg))
                } else {
                    def.completeExceptionally(IOException(errMsg))
                }
            }
        }
    }

    fun attachLiveWebView(webView: WebView, pageUrl: String) {
        liveWebViewRef = WeakReference(webView)
        if (pageUrl.isNotBlank()) {
            livePageUrl = pageUrl
        }
    }

    fun updateLivePageUrl(pageUrl: String) {
        if (pageUrl.isNotBlank()) {
            livePageUrl = pageUrl
        }
    }

    fun detachLiveWebView(webView: WebView) {
        if (liveWebViewRef?.get() === webView) {
            liveWebViewRef = null
        }
    }

    /**
     * Streams a URL into [destFile] via Chromium's `fetch()` + `ReadableStream` in windowed chunks
     * when open-ended, writing decoded bytes straight to disk with [NativeTransferBridge.decodeBase64AndWrite].
     * Prefers the live WebView session when origin matches; otherwise uses a serialized, lightweight
     * reusable offscreen Chromium WebView primed on a tiny same-origin endpoint (`robots.txt`).
     */
    suspend fun downloadUrlToFile(
        url: String,
        sourcePageUrl: String?,
        destFile: File,
        headers: Map<String, String> = emptyMap(),
        offsetStart: Long = 0L,
        offsetEnd: Long = -1L,
        expectedTotalBytes: Long = -1L,
        preferQueryRange: Boolean = url.contains("googlevideo.com", ignoreCase = true),
        requireMinMediaBytes: Boolean = false,
        onProgress: (deltaBytes: Long, totalWritten: Long, expectedTotal: Long) -> Unit = { _, _, _ -> }
    ): Long {
        if (!UrlSecurityValidator.isSafeNetworkTarget(url)) {
            throw IOException("Blocked unsafe transfer URL")
        }
        if (SnifferUrlMatcher.isSabrOrUmpEnvelopeUrl(url)) {
            throw IOException("Blocked non-media UMP/SABR control stream")
        }
        destFile.parentFile?.mkdirs()

        val resolvedExpected = expectedTotalBytes.takeIf { it > 0L } ?: extractClenFromUrl(url)

        val liveWv = findMatchingLiveWebView(url, sourcePageUrl)
        if (liveWv != null) {
            val liveAttempt = runCatching {
                executeWindowedTransfer(
                    webView = liveWv,
                    url = url,
                    destFile = destFile,
                    offsetStart = offsetStart,
                    offsetEnd = offsetEnd,
                    expectedTotalBytes = resolvedExpected,
                    preferQueryRange = preferQueryRange,
                    useCredentials = true,
                    onProgress = onProgress
                )
            }
            if (liveAttempt.isSuccess) {
                val len = liveAttempt.getOrThrow()
                if (requireMinMediaBytes && len < DownloadProber.MIN_VALID_MEDIA_BYTES) {
                    destFile.delete()
                    throw IOException("Downloaded stream too small ($len B) — likely blocked control response")
                }
                return len
            }
            val err = liveAttempt.exceptionOrNull()
            if (err is CancellationException) throw err
        }

        val primeTarget = resolveLightweightOriginPrimeUrl(url, sourcePageUrl)
        val userAgent = headers.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value
            ?: if (url.contains("googlevideo.com", true)) SnifferUrlMatcher.SAFARI_IOS_UA else DownloadProber.CHROME_DESKTOP_UA

        val total = withReusableOffscreenWebView(primeUrl = primeTarget, customUa = userAgent) { wv ->
            executeWindowedTransfer(
                webView = wv,
                url = url,
                destFile = destFile,
                offsetStart = offsetStart,
                offsetEnd = offsetEnd,
                expectedTotalBytes = resolvedExpected,
                preferQueryRange = preferQueryRange,
                useCredentials = true,
                onProgress = onProgress
            )
        }
        if (requireMinMediaBytes && total < DownloadProber.MIN_VALID_MEDIA_BYTES) {
            destFile.delete()
            throw IOException("Downloaded stream too small ($total B) — likely blocked control response")
        }
        return total
    }

    suspend fun fetchTextViaChromium(
        url: String,
        sourcePageUrl: String?,
        headers: Map<String, String> = emptyMap()
    ): String {
        if (!UrlSecurityValidator.isSafeNetworkTarget(url)) {
            throw IOException("Blocked unsafe text URL")
        }
        val liveWv = findMatchingLiveWebView(url, sourcePageUrl)
        if (liveWv != null) {
            val res = runCatching { executeFetchTextInsideWebView(liveWv, url) }
            if (res.isSuccess) return res.getOrThrow()
        }
        val primeTarget = resolveLightweightOriginPrimeUrl(url, sourcePageUrl)
        val userAgent = headers.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value
            ?: DownloadProber.CHROME_DESKTOP_UA
        return withReusableOffscreenWebView(primeUrl = primeTarget, customUa = userAgent) { wv ->
            executeFetchTextInsideWebView(wv, url)
        }
    }

    private suspend fun executeWindowedTransfer(
        webView: WebView,
        url: String,
        destFile: File,
        offsetStart: Long,
        offsetEnd: Long,
        expectedTotalBytes: Long,
        preferQueryRange: Boolean,
        useCredentials: Boolean,
        onProgress: (deltaBytes: Long, totalWritten: Long, expectedTotal: Long) -> Unit
    ): Long {
        val startByte = offsetStart.coerceAtLeast(0L)
        if (offsetEnd >= startByte) {
            return executeSingleWindowInsideWebView(
                webView = webView,
                url = url,
                destFile = destFile,
                windowStart = startByte,
                windowEnd = offsetEnd,
                expectedTotalBytes = expectedTotalBytes,
                preferQueryRange = preferQueryRange,
                useCredentials = useCredentials,
                onProgress = onProgress
            ).endOffset
        }

        // Split open-ended streams into 6 MB windows to bypass CDN (~10MB) rate throttles
        // and keep per-chunk timeouts resilient regardless of total video size.
        var cursor = startByte
        var knownTotal = expectedTotalBytes
        val maxWindow = WINDOW_BYTES

        while (true) {
            val windowEnd = if (knownTotal > 0L) {
                minOf(cursor + maxWindow - 1L, knownTotal - 1L)
            } else {
                cursor + maxWindow - 1L
            }
            if (knownTotal > 0L && cursor >= knownTotal) {
                break
            }

            val windowResult = executeSingleWindowInsideWebView(
                webView = webView,
                url = url,
                destFile = destFile,
                windowStart = cursor,
                windowEnd = windowEnd,
                expectedTotalBytes = knownTotal,
                preferQueryRange = preferQueryRange,
                useCredentials = useCredentials,
                onProgress = onProgress
            )
            if (windowResult.knownTotalBytes > 0L) {
                knownTotal = windowResult.knownTotalBytes
            }
            val bytesThisWindow = (windowResult.endOffset - cursor).coerceAtLeast(0L)
            cursor = windowResult.endOffset

            if (bytesThisWindow == 0L) {
                break
            }
            if (knownTotal > 0L && cursor >= knownTotal) {
                break
            }
            // If server ignored range and delivered fewer bytes than requested window, EOF reached.
            val requestedWindowSize = (windowEnd - (windowResult.endOffset - bytesThisWindow) + 1L)
            if (bytesThisWindow < requestedWindowSize) {
                break
            }
            // If server ignored range completely and sent more than requested window, assume full stream complete.
            if (bytesThisWindow > requestedWindowSize + 1024L * 1024L) {
                break
            }
        }
        return cursor.coerceAtLeast(destFile.length())
    }

    private data class WindowOutcome(
        val endOffset: Long,
        val knownTotalBytes: Long
    )

    private suspend fun executeSingleWindowInsideWebView(
        webView: WebView,
        url: String,
        destFile: File,
        windowStart: Long,
        windowEnd: Long,
        expectedTotalBytes: Long,
        preferQueryRange: Boolean,
        useCredentials: Boolean,
        onProgress: (deltaBytes: Long, totalWritten: Long, expectedTotal: Long) -> Unit
    ): WindowOutcome {
        val transferId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<Long>()
        val session = TransferSession(
            id = transferId,
            destFile = destFile,
            baseWrittenBeforeWindow = windowStart,
            expectedTotal = AtomicLong(expectedTotalBytes),
            onProgress = onProgress,
            deferred = deferred
        )
        activeTransfers[transferId] = session

        val bridgeScript = DetectorAssetLoader.loadChunkBridgeScript(context)
        val optsJson = JSONObject().apply {
            put("transferId", transferId)
            put("url", url)
            put("offsetStart", windowStart)
            put("offsetEnd", windowEnd)
            put("expectedTotalBytes", expectedTotalBytes)
            put("useQueryRange", preferQueryRange)
            put("useCredentials", useCredentials)
            put("flushBytes", 262_144)
        }.toString()

        withContext(Dispatchers.Main.immediate) {
            webView.evaluateJavascript("$bridgeScript\nwindow.__gnStreamTransfer($optsJson);", null)
        }

        // Activity-based watchdog: succeeds for large files as long as chunks arrive within 45s
        return try {
            while (!deferred.isCompleted) {
                delay(1_000L)
                val idleMs = System.currentTimeMillis() - session.lastActivityAtMs.get()
                if (idleMs > WINDOW_INACTIVITY_TIMEOUT_MS && !deferred.isCompleted) {
                    throw IOException("Chromium stream bridge stalled (${idleMs / 1000L}s inactivity)")
                }
            }
            val endOffset = deferred.await()
            WindowOutcome(
                endOffset = endOffset,
                knownTotalBytes = session.expectedTotal.get()
            )
        } catch (t: Throwable) {
            activeTransfers.remove(transferId)
            mainHandler.post {
                runCatching {
                    webView.evaluateJavascript(
                        "if(window.__gnAbortTransfer)window.__gnAbortTransfer(${JSONObject.quote(transferId)});",
                        null
                    )
                }
            }
            throw t
        }
    }

    private suspend fun executeFetchTextInsideWebView(webView: WebView, url: String): String {
        val reqId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<String>()
        activeTextRequests[reqId] = deferred
        val bridgeScript = DetectorAssetLoader.loadChunkBridgeScript(context)

        withContext(Dispatchers.Main.immediate) {
            webView.evaluateJavascript(
                "$bridgeScript\nwindow.__gnFetchTextViaChromium(${JSONObject.quote(reqId)}, ${JSONObject.quote(url)}, true);",
                null
            )
        }

        return try {
            withTimeoutOrNull(20_000L) {
                deferred.await()
            } ?: throw IOException("Chromium text fetch timed out")
        } finally {
            activeTextRequests.remove(reqId)
        }
    }

    private fun findMatchingLiveWebView(mediaUrl: String, sourcePageUrl: String?): WebView? {
        val wv = liveWebViewRef?.get() ?: return null
        val liveHost = runCatching { Uri.parse(livePageUrl).host?.lowercase().orEmpty() }.getOrDefault("")
        if (liveHost.isBlank()) return null

        val sourceHost = sourcePageUrl?.let {
            runCatching { Uri.parse(it).host?.lowercase().orEmpty() }.getOrDefault("")
        }.orEmpty()
        val mediaHost = runCatching { Uri.parse(mediaUrl).host?.lowercase().orEmpty() }.getOrDefault("")

        if (mediaHost.contains("googlevideo.com") && liveHost.contains("youtube.com")) {
            return wv
        }
        if (sourceHost.isNotBlank() && (liveHost == sourceHost || liveHost.endsWith(sourceHost) || sourceHost.endsWith(liveHost))) {
            return wv
        }
        return if (mediaHost.isNotBlank() && (liveHost == mediaHost || liveHost.endsWith(mediaHost))) wv else null
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun <T> withReusableOffscreenWebView(
        primeUrl: String,
        customUa: String,
        block: suspend (WebView) -> T
    ): T = offscreenMutex.withLock {
        val targetOrigin = originKey(primeUrl)
        val existing = cachedBridgeWebView
        val wv = if (existing != null && cachedBridgeOrigin == targetOrigin && cachedBridgeUa == customUa) {
            existing
        } else {
            withContext(Dispatchers.Main.immediate) {
                cachedBridgeWebView?.let { old ->
                    runCatching {
                        old.stopLoading()
                        old.removeJavascriptInterface("GnChunkBridge")
                        old.destroy()
                    }
                }
                cachedBridgeWebView = null

                suspendCancellableCoroutine<WebView> { cont ->
                    val webView = WebView(context.applicationContext)
                    webView.layout(0, 0, 320, 480)
                    webView.settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        allowFileAccess = false
                        allowContentAccess = false
                        loadsImagesAutomatically = false
                        blockNetworkImage = true
                        mediaPlaybackRequiresUserGesture = true
                        mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                        userAgentString = customUa
                    }
                    runCatching {
                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
                    }
                    webView.addJavascriptInterface(jsInterface, "GnChunkBridge")

                    val settled = AtomicBoolean(false)
                    val finish = {
                        if (settled.compareAndSet(false, true) && cont.isActive) {
                            cont.resume(webView)
                        }
                    }

                    webView.webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): Boolean {
                            val u = request?.url?.toString().orEmpty()
                            return !UrlSecurityValidator.isSafeExternalHttpUrlSyntaxOnly(u)
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            finish()
                        }

                        override fun onRenderProcessGone(
                            view: WebView?,
                            detail: RenderProcessGoneDetail?
                        ): Boolean {
                            cachedBridgeWebView = null
                            finish()
                            return true
                        }
                    }

                    mainHandler.postDelayed({ finish() }, 2_500L)
                    cont.invokeOnCancellation {
                        mainHandler.post {
                            runCatching {
                                webView.stopLoading()
                                webView.removeJavascriptInterface("GnChunkBridge")
                                webView.destroy()
                            }
                            if (cachedBridgeWebView === webView) {
                                cachedBridgeWebView = null
                            }
                        }
                    }
                    webView.loadUrl(primeUrl)
                }.also { created ->
                    cachedBridgeWebView = created
                    cachedBridgeOrigin = targetOrigin
                    cachedBridgeUa = customUa
                }
            }
        }

        block(wv)
    }

    private fun originKey(url: String): String {
        val parsed = runCatching { Uri.parse(url) }.getOrNull() ?: return url
        return "${parsed.scheme.orEmpty()}://${parsed.host.orEmpty()}"
    }

    companion object {
        const val WINDOW_BYTES = 6L * 1024L * 1024L
        private const val WINDOW_INACTIVITY_TIMEOUT_MS = 45_000L

        fun extractClenFromUrl(url: String): Long {
            val match = Regex("(?:[?&])clen=(\\d+)", RegexOption.IGNORE_CASE).find(url)
            return match?.groupValues?.getOrNull(1)?.toLongOrNull()?.takeIf { it > 0L } ?: -1L
        }

        /**
         * Resolves a minimal same-origin document URL (such as `robots.txt`) for Chromium origin
         * priming so protected CDN fetches inherit cookies and origin headers without loading
         * heavy video player pages or ads.
         */
        fun resolveLightweightOriginPrimeUrl(mediaUrl: String, sourcePageUrl: String?): String {
            val lowerMedia = mediaUrl.lowercase()
            val parsedSource = sourcePageUrl
                ?.takeIf { UrlSecurityValidator.isSafeExternalHttpUrlSyntaxOnly(it) }
                ?.let { runCatching { Uri.parse(it) }.getOrNull() }

            if (lowerMedia.contains("googlevideo.com") ||
                parsedSource?.host?.contains("youtube.com", ignoreCase = true) == true ||
                parsedSource?.host?.contains("youtu.be", ignoreCase = true) == true
            ) {
                val ytHost = parsedSource?.host?.takeIf { it.contains("youtube.com", ignoreCase = true) }
                    ?: "www.youtube.com"
                return "https://$ytHost/robots.txt"
            }

            if (parsedSource != null && !parsedSource.host.isNullOrBlank()) {
                val scheme = parsedSource.scheme ?: "https"
                return "$scheme://${parsedSource.host}/robots.txt"
            }

            val parsedMedia = runCatching { Uri.parse(mediaUrl) }.getOrNull()
            val scheme = parsedMedia?.scheme ?: "https"
            val host = parsedMedia?.host
            return if (!host.isNullOrBlank()) "$scheme://$host/robots.txt" else mediaUrl
        }
    }
}
