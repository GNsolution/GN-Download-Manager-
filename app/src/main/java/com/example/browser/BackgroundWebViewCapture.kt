package com.example.browser

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.example.download.DownloadProber
import com.example.security.UrlSecurityValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.Collections
import kotlin.coroutines.resume

/**
 * Runs an isolated offscreen Android WebView pass in guest mode to capture live unencrypted
 * stream URLs (HLS, DASH, progressive MP4, or adaptive videoplayback pairs) when direct HTTP
 * requests are blocked by bot checks or client-rendered JavaScript hydration.
 */
class BackgroundWebViewCapture(
    private val context: Context
) {

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun captureStreams(
        targetUrl: String,
        timeoutMs: Long = 14_000L
    ): CapturedPageResult? {
        val cleanTarget = targetUrl.trim()
        val isSafe = withContext(Dispatchers.IO) {
            UrlSecurityValidator.isSafeNetworkTarget(cleanTarget)
        }
        if (!isSafe) return null

        val lowerTarget = cleanTarget.lowercase()
        val isYouTube = lowerTarget.contains("youtube.com") || lowerTarget.contains("youtu.be")
        if (isYouTube) {
            val safariResult = captureSinglePass(
                cleanTarget = cleanTarget,
                customUserAgent = SnifferUrlMatcher.SAFARI_IOS_UA,
                timeoutMs = timeoutMs / 2L
            )
            if (safariResult != null && safariResult.streams.isNotEmpty()) {
                return safariResult
            }
            return captureSinglePass(
                cleanTarget = cleanTarget,
                customUserAgent = null,
                timeoutMs = timeoutMs - (timeoutMs / 2L)
            )
        }

        return captureSinglePass(
            cleanTarget = cleanTarget,
            customUserAgent = null,
            timeoutMs = timeoutMs
        )
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun captureSinglePass(
        cleanTarget: String,
        customUserAgent: String?,
        timeoutMs: Long
    ): CapturedPageResult? {
        return withTimeoutOrNull(timeoutMs) {
            withContext(Dispatchers.Main.immediate) {
                suspendCancellableCoroutine { cont ->
                    var webView: WebView? = null
                    var settled = false
                    var settleRunnable: Runnable? = null
                    val handler = Handler(Looper.getMainLooper())

                    val streams = Collections.synchronizedList(mutableListOf<DetectedStream>())
                    val seenKeys = Collections.synchronizedSet(HashSet<String>())
                    var latestTitle = ""
                    var latestUrl = cleanTarget
                    var latestThumb: String? = null
                    var hasBlob = false

                    fun cleanup() {
                        settleRunnable?.let { handler.removeCallbacks(it) }
                        settleRunnable = null
                        runCatching {
                            webView?.stopLoading()
                            webView?.removeJavascriptInterface("GnMediaBridge")
                            webView?.destroy()
                        }
                        webView = null
                    }

                    fun finishNow() {
                        if (settled) return
                        settled = true
                        val snapshot = synchronized(streams) { streams.toList() }
                        val ua = runCatching { webView?.settings?.userAgentString }.getOrNull()
                            ?.takeIf { !it.isNullOrBlank() } ?: customUserAgent ?: DownloadProber.DESKTOP_UA
                        val cookie = runCatching { CookieManager.getInstance().getCookie(latestUrl) }.getOrNull()
                        val baseHeaders = buildMap {
                            put("User-Agent", ua)
                            put("Referer", latestUrl)
                            if (!cookie.isNullOrBlank()) put("Cookie", cookie)
                        }
                        cleanup()
                        if (cont.isActive) {
                            cont.resume(
                                CapturedPageResult(
                                    pageTitle = latestTitle,
                                    pageUrl = latestUrl,
                                    thumbnailUrl = latestThumb,
                                    streams = snapshot,
                                    hasBlobPlayer = hasBlob,
                                    baseHeaders = baseHeaders
                                )
                            )
                        }
                    }

                    fun evaluateReadinessAndScheduleSettle() {
                        if (settled) return
                        val snapshot = synchronized(streams) { streams.toList() }
                        if (snapshot.isEmpty()) return

                        val hasManifest = snapshot.any {
                            val l = it.mediaUrl.lowercase()
                            l.contains(".m3u8") || l.contains(".mpd") ||
                                it.mimeType.contains("mpegurl", true) || it.mimeType.contains("dash", true)
                        }
                        val hasProgressive = snapshot.any {
                            !SnifferUrlMatcher.isAdaptiveYouTubeVideo(it.mediaUrl) &&
                                !SnifferUrlMatcher.isAdaptiveAudioTrack(it.mediaUrl, it.mimeType)
                        }
                        val hasAdaptiveVideo = snapshot.any {
                            it.mimeType.startsWith("video/") || SnifferUrlMatcher.isAdaptiveYouTubeVideo(it.mediaUrl)
                        }
                        val hasAdaptiveAudio = snapshot.any {
                            SnifferUrlMatcher.isAdaptiveAudioTrack(it.mediaUrl, it.mimeType)
                        }

                        if (hasManifest || hasProgressive || (hasAdaptiveVideo && hasAdaptiveAudio)) {
                            if (settleRunnable == null) {
                                val r = Runnable { finishNow() }
                                settleRunnable = r
                                handler.postDelayed(r, 850L)
                            }
                        }
                    }

                    fun addCapturedStream(stream: DetectedStream) {
                        val key = SnifferUrlMatcher.canonicalMediaKey(stream.mediaUrl)
                        if (seenKeys.add(key)) {
                            streams.add(stream)
                            evaluateReadinessAndScheduleSettle()
                        }
                    }

                    cont.invokeOnCancellation {
                        handler.post {
                            settled = true
                            cleanup()
                        }
                    }

                    val created = runCatching {
                        val wv = WebView(context.applicationContext)
                        webView = wv
                        wv.layout(0, 0, 360, 640)
                        val webUa = customUserAgent ?: runCatching { WebSettings.getDefaultUserAgent(context) }
                            .getOrNull()?.takeIf { it.isNotBlank() } ?: DownloadProber.DESKTOP_UA

                        wv.settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            allowFileAccess = false
                            allowContentAccess = false
                            @Suppress("DEPRECATION")
                            allowFileAccessFromFileURLs = false
                            @Suppress("DEPRECATION")
                            allowUniversalAccessFromFileURLs = false
                            setGeolocationEnabled(false)
                            mediaPlaybackRequiresUserGesture = false
                            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                            useWideViewPort = true
                            loadWithOverviewMode = true
                            userAgentString = webUa
                        }
                        runCatching {
                            CookieManager.getInstance().setAcceptCookie(true)
                            CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
                        }

                        wv.addJavascriptInterface(
                            GnMediaJsBridge(
                                currentPageUrlProvider = { latestUrl },
                                currentPageTitleProvider = { latestTitle },
                                onMediaDetected = { stream ->
                                    handler.post { addCapturedStream(stream) }
                                },
                                onBlobPlayerDetected = {
                                    hasBlob = true
                                },
                                defaultHeadersProvider = {
                                    val cookie = runCatching { CookieManager.getInstance().getCookie(latestUrl) }.getOrNull()
                                    buildMap {
                                        put("User-Agent", webUa)
                                        if (!cookie.isNullOrBlank()) put("Cookie", cookie)
                                    }
                                }
                            ),
                            "GnMediaBridge"
                        )

                        wv.webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): Boolean {
                                val u = request?.url?.toString().orEmpty()
                                val lower = u.lowercase()
                                if (!UrlSecurityValidator.isSafeExternalHttpUrlSyntaxOnly(u)) return true
                                if (lower.contains("accounts.google.com")) return true
                                return false
                            }

                            override fun onPageStarted(
                                view: WebView?,
                                url: String?,
                                favicon: android.graphics.Bitmap?
                            ) {
                                if (!url.isNullOrBlank()) latestUrl = url
                                val detectorJs = DetectorAssetLoader.buildDetectorInjectionScript(context, showOverlay = false)
                                view?.evaluateJavascript(detectorJs, null)
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                if (!url.isNullOrBlank()) latestUrl = url
                                view?.title?.takeIf { it.isNotBlank() }?.let { latestTitle = it }
                                val detectorJs = DetectorAssetLoader.buildDetectorInjectionScript(context, showOverlay = false)
                                view?.evaluateJavascript(detectorJs, null)
                                view?.evaluateJavascript(SnifferUrlMatcher.BACKGROUND_AUTOPLAY_NUDGE_SCRIPT, null)
                                view?.evaluateJavascript(
                                    """
                                    (function(){
                                        var ogT = document.querySelector('meta[property="og:title"]');
                                        var ogI = document.querySelector('meta[property="og:image"]');
                                        return JSON.stringify({
                                            title: (ogT && ogT.content) || document.title || '',
                                            thumb: (ogI && ogI.content) || ''
                                        });
                                    })();
                                    """.trimIndent()
                                ) { raw ->
                                    runCatching {
                                        val unquoted = JSONObject("{\"v\":$raw}").optString("v")
                                        if (unquoted.startsWith("{")) {
                                            val meta = JSONObject(unquoted)
                                            meta.optString("title").trim().takeIf { it.isNotBlank() }?.let { latestTitle = it }
                                            meta.optString("thumb").trim().takeIf { it.startsWith("http") }?.let { latestThumb = it }
                                        }
                                    }
                                }
                                listOf(500L, 1400L, 3000L).forEach { delayMs ->
                                    handler.postDelayed({
                                        if (!settled) {
                                            view?.evaluateJavascript(detectorJs, null)
                                            view?.evaluateJavascript(SnifferUrlMatcher.BACKGROUND_AUTOPLAY_NUDGE_SCRIPT, null)
                                        }
                                    }, delayMs)
                                }
                            }

                            override fun shouldInterceptRequest(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): WebResourceResponse? {
                                val reqUrl = request?.url?.toString().orEmpty()
                                if (SnifferUrlMatcher.shouldIgnoreInterceptedRequest(request?.method, reqUrl)) {
                                    return super.shouldInterceptRequest(view, request)
                                }
                                val reqHeaders = request?.requestHeaders.orEmpty()
                                if (SnifferUrlMatcher.isMediaCandidate(reqUrl) ||
                                    SnifferUrlMatcher.isOpaqueRangeMediaProbeCandidate(reqUrl, reqHeaders)
                                ) {
                                    val mime = SnifferUrlMatcher.guessMime(reqUrl)
                                    val cookie = runCatching {
                                        CookieManager.getInstance().getCookie(reqUrl)
                                            ?: CookieManager.getInstance().getCookie(latestUrl)
                                    }.getOrNull()
                                    val capturedHeaders = buildMap {
                                        put("User-Agent", reqHeaders["User-Agent"]?.takeIf { it.isNotBlank() } ?: webUa)
                                        reqHeaders.forEach { (k, v) ->
                                            if (k.equals("Referer", true) ||
                                                k.equals("Origin", true) ||
                                                k.equals("Authorization", true)
                                            ) {
                                                if (v.isNotBlank()) put(k, v)
                                            }
                                        }
                                        if (!cookie.isNullOrBlank()) put("Cookie", cookie)
                                    }
                                    val stream = DetectedStream(
                                        mediaUrl = reqUrl,
                                        pageUrl = latestUrl,
                                        pageTitle = latestTitle,
                                        mimeType = mime,
                                        qualityLabel = SnifferUrlMatcher.inferQualityLabel(reqUrl, mime),
                                        requestHeaders = capturedHeaders
                                    )
                                    handler.post { addCapturedStream(stream) }
                                }
                                return super.shouldInterceptRequest(view, request)
                            }

                            override fun onRenderProcessGone(
                                view: WebView?,
                                detail: RenderProcessGoneDetail?
                            ): Boolean {
                                handler.post { finishNow() }
                                return true
                            }
                        }

                        wv.loadUrl(cleanTarget)
                    }

                    if (created.isFailure) {
                        settled = true
                        cleanup()
                        if (cont.isActive) cont.resume(null)
                    }
                }
            }
        }
    }
}
