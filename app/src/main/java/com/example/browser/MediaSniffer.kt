package com.example.browser

import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import java.net.URI

data class DetectedStream(
    val mediaUrl: String,
    val pageUrl: String,
    val pageTitle: String,
    val mimeType: String,
    val qualityLabel: String,
    val requestHeaders: Map<String, String> = emptyMap(),
    val detectedAt: Long = System.currentTimeMillis()
)

data class CapturedPageResult(
    val pageTitle: String,
    val pageUrl: String,
    val thumbnailUrl: String? = null,
    val streams: List<DetectedStream> = emptyList(),
    val hasBlobPlayer: Boolean = false,
    val baseHeaders: Map<String, String> = emptyMap()
)

class GnMediaJsBridge(
    private val currentPageUrlProvider: () -> String,
    private val currentPageTitleProvider: () -> String,
    private val onMediaDetected: (DetectedStream) -> Unit,
    private val onBlobPlayerDetected: () -> Unit = {},
    private val onOpenPickerRequested: () -> Unit = {},
    private val onPageStateUpdated: (pageUrl: String, pageTitle: String) -> Unit = { _, _ -> },
    private val defaultHeadersProvider: () -> Map<String, String> = { emptyMap() }
) {
    @JavascriptInterface
    fun reportMedia(rawUrl: String?, mime: String?, quality: String?) {
        val url = rawUrl?.trim().orEmpty()
        if (url.isBlank()) return
        if (url.startsWith("blob:")) {
            onBlobPlayerDetected()
            return
        }
        if (url.startsWith("data:")) return
        if (!com.example.security.UrlSecurityValidator.isSafeExternalHttpUrlSyntaxOnly(url)) return
        if (SnifferUrlMatcher.isSabrOrUmpEnvelopeUrl(url)) return
        if (mime != null && SnifferUrlMatcher.isSabrOrUmpMime(mime)) return

        val resolvedMime = mime?.takeIf { it.isNotBlank() } ?: SnifferUrlMatcher.guessMime(url)
        if (SnifferUrlMatcher.isSabrOrUmpMime(resolvedMime)) return
        val resolvedQuality = quality?.takeIf { it.isNotBlank() }
            ?: SnifferUrlMatcher.inferQualityLabel(url, resolvedMime)

        onMediaDetected(
            DetectedStream(
                mediaUrl = url,
                pageUrl = currentPageUrlProvider(),
                pageTitle = currentPageTitleProvider(),
                mimeType = resolvedMime,
                qualityLabel = resolvedQuality,
                requestHeaders = defaultHeadersProvider()
            )
        )
    }

    @JavascriptInterface
    fun reportPageState(pageUrl: String?, pageTitle: String?, canonicalUrl: String?) {
        val preferred = canonicalUrl?.trim()?.takeIf {
            com.example.security.UrlSecurityValidator.isSafeExternalHttpUrlSyntaxOnly(it)
        } ?: pageUrl?.trim()?.takeIf {
            com.example.security.UrlSecurityValidator.isSafeExternalHttpUrlSyntaxOnly(it)
        } ?: return
        val cleanTitle = pageTitle?.trim().orEmpty()
        onPageStateUpdated(preferred, cleanTitle)
    }

    @JavascriptInterface
    fun reportBlobPlayer() {
        onBlobPlayerDetected()
    }

    @JavascriptInterface
    fun requestOpenPicker() {
        onOpenPickerRequested()
    }
}

object SnifferUrlMatcher {
    const val SAFARI_IOS_UA =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 18_3 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.3 Mobile/15E148 Safari/604.1"

    private val MEDIA_EXTENSIONS = setOf(
        "mp4", "m4v", "webm", "mkv", "mov", "3gp",
        "m4a", "aac", "mp3", "ogg", "opus", "flac", "wav",
        "m3u8", "mpd"
    )

    private val NON_MEDIA_EXTENSIONS = setOf(
        "js", "mjs", "css", "png", "jpg", "jpeg", "webp", "gif", "svg",
        "ico", "woff", "woff2", "ttf", "otf", "eot", "vtt", "srt", "map",
        "html", "htm", "php", "xml", "txt"
    )

    private val EPHEMERAL_CHUNK_PARAMS = setOf("range", "rn", "rbuf", "bytestart", "byteend")
    private val RUNTIME_UMP_PARAMS = setOf("ump", "srfvp", "alr")

    private val YT_ITAG_HEIGHT = mapOf(
        18 to 360,
        22 to 720,
        37 to 1080,
        59 to 480,
        78 to 480,
        91 to 144,
        92 to 240,
        93 to 360,
        94 to 480,
        95 to 720,
        96 to 1080,
        133 to 240,
        134 to 360,
        135 to 480,
        136 to 720,
        137 to 1080,
        160 to 144,
        242 to 240,
        243 to 360,
        244 to 480,
        247 to 720,
        248 to 1080,
        266 to 2160,
        271 to 1440,
        278 to 144,
        298 to 720,
        299 to 1080,
        302 to 720,
        303 to 1080,
        308 to 1440,
        313 to 2160,
        315 to 2160,
        394 to 144,
        395 to 240,
        396 to 360,
        397 to 480,
        398 to 720,
        399 to 1080,
        400 to 1440,
        401 to 2160,
        597 to 144,
        598 to 360
    )

    private val YT_AUDIO_ITAGS = setOf(139, 140, 141, 249, 250, 251, 599, 600)

    fun extractItag(url: String): Int? =
        Regex("(?:[?&])itag=(\\d+)", RegexOption.IGNORE_CASE)
            .find(url)?.groupValues?.getOrNull(1)?.toIntOrNull()

    fun isSabrOrUmpMime(mime: String?): Boolean {
        val lower = mime?.lowercase().orEmpty()
        return lower.contains("vnd.yt-ump") ||
            lower.contains("x-protobuf") ||
            lower.contains("text/html") ||
            lower.contains("application/json")
    }

    fun isSabrOrUmpEnvelopeUrl(url: String): Boolean {
        val lower = url.lowercase()
        if (lower.contains("vnd.yt-ump") ||
            lower.contains("vnd%2fyt-ump") ||
            lower.contains("vnd%252fyt-ump")
        ) {
            return true
        }
        if (lower.contains("/sabr") ||
            lower.contains("?sabr=1") ||
            lower.contains("&sabr=1") ||
            lower.contains("sabr_enable=")
        ) {
            return true
        }
        if (lower.contains("mime=text/") ||
            lower.contains("mime%3dtext%2f") ||
            lower.contains("mime=application/json") ||
            lower.contains("mime=application/x-protobuf")
        ) {
            return true
        }
        val isGoogleVideoOrPlayback = lower.contains("googlevideo.com") || lower.contains("/videoplayback")
        if (isGoogleVideoOrPlayback) {
            if ((lower.contains("mime=application/") || lower.contains("mime%3dapplication%2f")) &&
                !lower.contains("mpegurl") && !lower.contains("dash")
            ) {
                return true
            }
            val hasMediaMime = lower.contains("mime=video") ||
                lower.contains("mime%3dvideo") ||
                lower.contains("mime=audio") ||
                lower.contains("mime%3daudio") ||
                lower.contains("mime_type=video") ||
                lower.contains("mime_type=audio")
            if (extractItag(url) == null && !hasMediaMime) {
                return true
            }
        }
        return false
    }

    fun shouldIgnoreInterceptedRequest(method: String?, url: String): Boolean {
        val normalizedMethod = method?.trim()?.uppercase().orEmpty()
        if (normalizedMethod.isNotBlank() && normalizedMethod != "GET" && normalizedMethod != "HEAD") {
            return true
        }
        if (isSabrOrUmpEnvelopeUrl(url)) {
            return true
        }
        return false
    }

    fun isSignedUmpLockedUrl(url: String): Boolean {
        val lower = url.lowercase()
        if (!lower.contains("ump=1") && !lower.contains("ump=yes")) return false
        val signedParams = extractSignedParamNames(url)
        return "ump" in signedParams
    }

    private fun extractSignedParamNames(url: String): Set<String> {
        val qIdx = url.indexOf('?')
        if (qIdx == -1) return emptySet()
        val rawSparams = url.substring(qIdx + 1)
            .split('&')
            .firstOrNull { it.startsWith("sparams=", ignoreCase = true) }
            ?.substringAfter('=')
            .orEmpty()
        if (rawSparams.isBlank()) return emptySet()
        return rawSparams
            .replace("%2C", ",", ignoreCase = true)
            .split(',')
            .map { it.trim().lowercase() }
            .filter { it.isNotBlank() }
            .toSet()
    }

    fun isAdaptiveYouTubeVideo(url: String): Boolean {
        val lower = url.lowercase()
        if (!lower.contains("googlevideo.com") && !lower.contains("videoplayback")) return false
        val mime = guessMime(url)
        if (!mime.startsWith("video/")) return false
        val itag = extractItag(url)
        // Itags 18, 22, 37, 59, 78, 91-96 are progressive or muxed streams
        if (itag in setOf(18, 22, 37, 59, 78, 91, 92, 93, 94, 95, 96)) return false
        return true
    }

    fun isAdaptiveAudioTrack(url: String, mimeType: String): Boolean {
        if (mimeType.startsWith("audio/")) return true
        val itag = extractItag(url)
        if (itag != null && itag in YT_AUDIO_ITAGS) return true
        val lower = url.lowercase()
        return lower.contains("dash_audio") || lower.contains("mime=audio") || lower.contains("mime%3daudio")
    }

    fun inferHeight(url: String): Int {
        extractItag(url)?.let { itag ->
            YT_ITAG_HEIGHT[itag]?.let { return it }
        }
        val lower = url.lowercase()
        return when {
            lower.contains("2160") || lower.contains("4k") -> 2160
            lower.contains("1440") -> 1440
            lower.contains("1080") -> 1080
            lower.contains("720") -> 720
            lower.contains("480") -> 480
            lower.contains("360") -> 360
            lower.contains("240") -> 240
            else -> 0
        }
    }

    fun isMediaCandidate(url: String): Boolean {
        val lower = url.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
        if (isSabrOrUmpEnvelopeUrl(url)) return false
        val path = runCatching { URI(lower).path.orEmpty() }.getOrDefault(lower)
        val ext = path.substringAfterLast('.', "").substringBefore('?')
        if (ext in NON_MEDIA_EXTENSIONS) return false
        if (ext in MEDIA_EXTENSIONS) return true

        val hasMediaPath = lower.contains(".mp4") ||
            lower.contains(".webm") ||
            lower.contains(".m3u8") ||
            lower.contains(".mpd") ||
            lower.contains(".m4a") ||
            lower.contains(".mp3") ||
            lower.contains(".aac") ||
            lower.contains(".ogg")
        if (hasMediaPath) return true

        val isGoogleVideoPlayback = (lower.contains("googlevideo.com") || path.endsWith("/videoplayback")) &&
            (extractItag(url) != null ||
                lower.contains("mime=video") || lower.contains("mime%3dvideo") ||
                lower.contains("mime=audio") || lower.contains("mime%3daudio"))
        if (isGoogleVideoPlayback) return true

        return lower.contains("mime=video") ||
            lower.contains("mime=audio") ||
            lower.contains("mime%3dvideo") ||
            lower.contains("mime%3daudio") ||
            lower.contains("mime_type=video") ||
            lower.contains("mime_type=audio") ||
            lower.contains("mime=application/vnd.apple.mpegurl") ||
            lower.contains("mime=application%2fvnd.apple.mpegurl") ||
            lower.contains("mime=application/x-mpegurl") ||
            lower.contains("format=mp4") ||
            lower.contains("type=video/") ||
            lower.contains("type=audio/")
    }

    /**
     * Produces a deduplication key for intercepted stream URLs by stripping ephemeral MSE/chunk
     * parameters such as range, rn, rbuf, bytestart, byteend, and unsigned UMP flags.
     */
    fun canonicalMediaKey(url: String): String = stripEphemeralRangeParams(url)

    /**
     * Strips ephemeral chunk parameters (range, rn, rbuf, bytestart, byteend) and runtime-added
     * UMP flags (ump, srfvp, alr when not in sparams) when converting an intercepted chunk URL
     * into a full-stream download/probe candidate.
     */
    fun stripEphemeralRangeParams(url: String): String {
        val qIdx = url.indexOf('?')
        if (qIdx == -1) return url
        val base = url.substring(0, qIdx)
        val query = url.substring(qIdx + 1)
        val signedParams = extractSignedParamNames(url)
        val kept = query.split('&').filter { param ->
            val key = param.substringBefore('=').lowercase()
            if (key in EPHEMERAL_CHUNK_PARAMS) {
                false
            } else if (key in RUNTIME_UMP_PARAMS) {
                key in signedParams
            } else {
                true
            }
        }
        return if (kept.isEmpty()) base else "$base?${kept.joinToString("&")}"
    }

    /**
     * Detects opaque CDN media requests (no file extension in URL) when WebView requests them
     * with an explicit HTTP Range header or video/audio Accept header.
     */
    fun isOpaqueRangeMediaProbeCandidate(
        url: String,
        requestHeaders: Map<String, String>
    ): Boolean {
        val lower = url.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
        if (isSabrOrUmpEnvelopeUrl(url)) return false
        if (lower.contains("googlevideo.com") || lower.contains("/videoplayback")) return false
        if (isMediaCandidate(url)) return false
        val path = runCatching { URI(lower).path.orEmpty() }.getOrDefault(lower)
        val ext = path.substringAfterLast('.', "").substringBefore('?')
        if (ext in NON_MEDIA_EXTENSIONS || ext == "ts" || ext == "m4s") return false

        val hasRange = requestHeaders.any { (k, v) ->
            k.equals("Range", ignoreCase = true) && v.startsWith("bytes=", ignoreCase = true)
        }
        val accept = requestHeaders.entries
            .firstOrNull { it.key.equals("Accept", ignoreCase = true) }
            ?.value?.lowercase().orEmpty()
        val hasMediaAccept = accept.contains("video/") || accept.contains("audio/")
        return hasRange || hasMediaAccept
    }

    fun guessMime(url: String): String {
        val lower = url.lowercase()
        if (lower.contains("mime=audio/mp4") || lower.contains("mime=audio%2fmp4") || lower.contains("mime_type=audio_mp4")) return "audio/mp4"
        if (lower.contains("mime=audio/webm") || lower.contains("mime=audio%2fwebm")) return "audio/webm"
        if (lower.contains("mime=audio/mpeg") || lower.contains("mime=audio%2fmpeg")) return "audio/mpeg"
        if (lower.contains("mime=video/webm") || lower.contains("mime=video%2fwebm")) return "video/webm"
        if (lower.contains("mime=video/mp4") || lower.contains("mime=video%2fmp4") || lower.contains("mime_type=video_mp4")) return "video/mp4"
        extractItag(url)?.let { itag ->
            if (itag in setOf(139, 140, 141, 599)) return "audio/mp4"
            if (itag in setOf(249, 250, 251, 600)) return "audio/webm"
            if (itag in setOf(242, 243, 244, 247, 248, 271, 278, 302, 303, 308, 313, 315)) return "video/webm"
        }
        if (lower.contains(".m3u8") || lower.contains("mpegurl")) return "application/vnd.apple.mpegurl"
        if (lower.contains(".mpd") || lower.contains("dash+xml")) return "application/dash+xml"

        val clean = url.substringBefore('?').substringBefore('#')
        val ext = MimeTypeMap.getFileExtensionFromUrl(clean)?.lowercase().orEmpty()
        return when (ext) {
            "m3u8" -> "application/vnd.apple.mpegurl"
            "mpd" -> "application/dash+xml"
            "m4a" -> "audio/mp4"
            "webm" -> "video/webm"
            "mp4", "m4v" -> "video/mp4"
            "mp3" -> "audio/mpeg"
            "ogg", "opus" -> "audio/ogg"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "video/mp4"
        }
    }

    fun inferQualityLabel(url: String, mimeType: String): String {
        val lower = url.lowercase()
        val resMatch = Regex("(2160p|1440p|1080p|720p|480p|360p|4k|hd)", RegexOption.IGNORE_CASE)
            .find(lower)?.value?.uppercase()
        if (resMatch != null) return resMatch
        val itagHeight = extractItag(url)?.let { YT_ITAG_HEIGHT[it] }
        if (itagHeight != null) return "${itagHeight}P"
        return when {
            mimeType.contains("mpegurl") || lower.contains(".m3u8") -> "HLS Stream"
            mimeType.contains("dash") || lower.contains(".mpd") -> "DASH Stream"
            isAdaptiveAudioTrack(url, mimeType) -> "Audio"
            else -> "Direct Media"
        }
    }

    val INJECT_SNIFFER_SCRIPT: String = """
        (function() {
            var seen = window.__gnSeen || (window.__gnSeen = Object.create(null));
            var resIdx = 0;

            window.__gnResetSniffer = function() {
                window.__gnSeen = Object.create(null);
                seen = window.__gnSeen;
                resIdx = 0;
            };

            function resolveUrl(u) {
                try { return new URL(u, window.location.href).href; }
                catch (e) { return u; }
            }

            function isMediaLikeUrl(u) {
                if (!u || typeof u !== 'string') return false;
                var l = u.toLowerCase();
                if (/\.(mp4|webm|m3u8|mpd|m4a|mp3|aac|ogg)(\?|$)/i.test(l)) return true;
                if (/mime(?:_type)?=(?:video|audio)/i.test(l)) return true;
                if ((l.indexOf('googlevideo.com') >= 0 || l.indexOf('/videoplayback') >= 0) && /[?&]itag=\d+/i.test(l)) return true;
                return false;
            }

            function report(url, mime, quality) {
                if (!url || !window.GnMediaBridge) return;
                if (typeof url !== 'string') return;
                var trimmed = url.trim();
                if (!trimmed) return;
                if (trimmed.indexOf('blob:') === 0) {
                    if (!seen.__blobReported) {
                        seen.__blobReported = true;
                        window.GnMediaBridge.reportBlobPlayer();
                    }
                    return;
                }
                var full = resolveUrl(trimmed);
                if (!full || seen[full]) return;
                if (Object.keys(seen).length > 350) return;
                seen[full] = true;
                window.GnMediaBridge.reportMedia(full, mime || '', quality || '');
            }

            function scanYouTubePlayerObject(obj, depth) {
                try {
                    if (!obj || typeof obj !== 'object' || (depth || 0) > 3) return;
                    var d = (depth || 0) + 1;
                    var sd = obj.streamingData
                        || (obj.playerResponse && obj.playerResponse.streamingData)
                        || (obj.playerConfig && obj.playerConfig.streamingData)
                        || (obj.response && obj.response.streamingData)
                        || (obj.args && obj.args.raw_player_response && obj.args.raw_player_response.streamingData);
                    if (!sd && obj.args && typeof obj.args.player_response === 'string') {
                        try { scanYouTubePlayerObject(JSON.parse(obj.args.player_response), d); } catch (e) {}
                    }
                    if (!sd && obj.playerResponse && typeof obj.playerResponse === 'string') {
                        try { scanYouTubePlayerObject(JSON.parse(obj.playerResponse), d); } catch (e) {}
                    }
                    if (!sd) return;
                    if (sd.hlsManifestUrl && typeof sd.hlsManifestUrl === 'string') {
                        report(sd.hlsManifestUrl, 'application/vnd.apple.mpegurl', 'HLS Stream');
                    }
                    if (sd.dashManifestUrl && typeof sd.dashManifestUrl === 'string') {
                        report(sd.dashManifestUrl, 'application/dash+xml', 'DASH Stream');
                    }
                    var lists = [sd.formats, sd.adaptiveFormats];
                    for (var l = 0; l < lists.length; l++) {
                        var arr = lists[l];
                        if (!Array.isArray(arr)) continue;
                        for (var i = 0; i < arr.length; i++) {
                            var f = arr[i];
                            if (!f || f.signatureCipher || f.cipher || f.drmFamilies) continue;
                            if (f.url && typeof f.url === 'string') {
                                var baseMime = (f.mimeType || '').split(';')[0].trim();
                                var q = f.qualityLabel || (f.height ? (f.height + 'p') : '');
                                report(f.url, baseMime, q);
                            }
                        }
                    }
                } catch (e) {}
            }

            function scanTextForMedia(txt) {
                if (!txt || typeof txt !== 'string' || txt.length > 1500000) return;
                if (txt.indexOf('streamingData') >= 0 || txt.indexOf('hlsManifestUrl') >= 0) {
                    try { scanYouTubePlayerObject(JSON.parse(txt), 0); } catch (e) {}
                }
                var normalized = txt.replace(/\\\//g, '/').replace(/\\u0026/gi, '&').replace(/\\u002F/gi, '/').replace(/\\u003D/gi, '=').replace(/&amp;/g, '&');
                var re = /https?:\/\/[^"'\s<>\\]+(?:\.(?:mp4|webm|m3u8|mpd|m4a|mp3)(?:\?[^"'\s<>\\]*)?|\?[^"'\s<>\\]*(?:mime(?:_type)?=(?:video|audio)|videoplayback[^"'\s<>\\]*itag=\d+)[^"'\s<>\\]*)/gi;
                var m;
                var count = 0;
                while ((m = re.exec(normalized)) !== null && count < 24) {
                    report(m[0], '', '');
                    count++;
                }
            }

            function scanRoot(root) {
                if (!root || !root.querySelectorAll) return;
                try {
                    var mediaEls = root.querySelectorAll('video, audio');
                    for (var i = 0; i < mediaEls.length && i < 20; i++) {
                        var el = mediaEls[i];
                        var q = (el.videoWidth && el.videoHeight) ? (el.videoWidth + 'x' + el.videoHeight) : '';
                        if (el.currentSrc) report(el.currentSrc, el.type || '', q);
                        if (el.src) report(el.src, el.type || '', q);
                        var attrs = ['data-src', 'data-video-src', 'data-url', 'data-hd-src', 'data-sd-src'];
                        for (var a = 0; a < attrs.length; a++) {
                            var v = el.getAttribute(attrs[a]);
                            if (v) report(v, el.type || '', q);
                        }
                    }

                    var sourceEls = root.querySelectorAll('source');
                    for (var s = 0; s < sourceEls.length && s < 25; s++) {
                        var srcEl = sourceEls[s];
                        if (srcEl.src) report(srcEl.src, srcEl.type || '', '');
                        var ds = srcEl.getAttribute('data-src');
                        if (ds) report(ds, srcEl.type || '', '');
                    }
                } catch (e) {}
            }

            function dismissSignInModals(doc) {
                try {
                    var blockers = doc.querySelectorAll('ytd-consent-bump-v2-lightbox, ytm-consent-bump-v2-renderer, ytm-mealbar-promo-renderer, tp-yt-iron-overlay-backdrop, #consent-bump, .upsell-dialog-lightbox');
                    for (var i = 0; i < blockers.length && i < 10; i++) {
                        var el = blockers[i];
                        if (el.getAttribute('data-gn-hidden') !== '1') {
                            el.setAttribute('data-gn-hidden', '1');
                            el.style.setProperty('display', 'none', 'important');
                            el.style.setProperty('pointer-events', 'none', 'important');
                        }
                    }
                    var dialogs = doc.querySelectorAll('[role="dialog"], [aria-modal="true"]');
                    for (var d = 0; d < dialogs.length && d < 8; d++) {
                        var dlg = dialogs[d];
                        if (dlg.getAttribute('data-gn-checked') === '1') continue;
                        dlg.setAttribute('data-gn-checked', '1');
                        var txt = (dlg.textContent || '').toLowerCase();
                        if ((txt.indexOf('sign in') >= 0 || txt.indexOf('log in') >= 0 || txt.indexOf('before you continue') >= 0) && txt.length < 600) {
                            dlg.style.setProperty('display', 'none', 'important');
                            dlg.style.setProperty('pointer-events', 'none', 'important');
                        }
                    }
                } catch (e) {}
            }

            function scanDoc(doc) {
                if (!doc) return;
                try {
                    dismissSignInModals(doc);
                    scanRoot(doc);
                    if (window.ytInitialPlayerResponse) {
                        scanYouTubePlayerObject(window.ytInitialPlayerResponse, 0);
                    }
                    if (window.ytplayer && window.ytplayer.config) {
                        scanYouTubePlayerObject(window.ytplayer.config, 0);
                    }
                    try {
                        var mp = doc.getElementById('movie_player');
                        if (mp && typeof mp.getPlayerResponse === 'function') {
                            scanYouTubePlayerObject(mp.getPlayerResponse(), 0);
                        }
                        var ytm = doc.querySelector('ytm-player');
                        if (ytm && ytm.playerResponse) {
                            scanYouTubePlayerObject(ytm.playerResponse, 0);
                        }
                    } catch (e) {}

                    var metas = doc.querySelectorAll('meta[property="og:video"], meta[property="og:video:url"], meta[property="og:video:secure_url"], meta[property="og:audio"], meta[name="twitter:player:stream"]');
                    for (var i = 0; i < metas.length && i < 10; i++) {
                        var c = metas[i].getAttribute('content');
                        if (isMediaLikeUrl(c)) report(c, '', '');
                    }

                    var ldScripts = doc.querySelectorAll('script[type="application/ld+json"], script#__UNIVERSAL_DATA_FOR_REHYDRATION__, script#SIGI_STATE, script#__NEXT_DATA__');
                    for (var j = 0; j < ldScripts.length && j < 8; j++) {
                        var scriptText = ldScripts[j].textContent || '';
                        if (scriptText.length > 0 && scriptText.length < 1500000) {
                            scanTextForMedia(scriptText);
                        }
                        try {
                            var parsed = JSON.parse(scriptText || '{}');
                            var arr = Array.isArray(parsed) ? parsed : [parsed];
                            arr.forEach(function(obj) {
                                if (obj && obj.contentUrl) report(obj.contentUrl, obj.encodingFormat || '', '');
                            });
                        } catch (e) {}
                    }

                    var anchors = doc.querySelectorAll('a[href]');
                    for (var k = 0; k < anchors.length && k < 80; k++) {
                        var h = anchors[k].href || '';
                        if (/\.(mp4|webm|m3u8|mpd|m4a|mp3|ogg)(\?|$)/i.test(h)) {
                            report(h, '', '');
                        }
                    }
                } catch (e) {}
            }

            var scanPending = false;
            window.__gnScanDom = function() {
                scanPending = false;
                scanDoc(document);
                try {
                    if (window.performance && performance.getEntriesByType) {
                        var entries = performance.getEntriesByType('resource');
                        var limit = Math.min(entries.length, resIdx + 200);
                        for (var i = resIdx; i < limit; i++) {
                            var u = entries[i] && entries[i].name ? entries[i].name : '';
                            if (isMediaLikeUrl(u)) {
                                report(u, '', '');
                            }
                        }
                        resIdx = limit;
                    }
                } catch (e) {}
            };

            function scheduleScan() {
                if (scanPending) return;
                scanPending = true;
                setTimeout(window.__gnScanDom, 550);
            }

            if (window.__gnSnifferInstalled) {
                scheduleScan();
                return;
            }
            window.__gnSnifferInstalled = true;

            try {
                var srcDesc = Object.getOwnPropertyDescriptor(HTMLMediaElement.prototype, 'src');
                if (srcDesc && srcDesc.set) {
                    Object.defineProperty(HTMLMediaElement.prototype, 'src', {
                        configurable: true,
                        enumerable: srcDesc.enumerable,
                        get: function() { return srcDesc.get.call(this); },
                        set: function(val) {
                            if (typeof val === 'string') report(val, this.type || '', '');
                            return srcDesc.set.call(this, val);
                        }
                    });
                }
            } catch (e) {}

            try {
                if (window.Response && Response.prototype) {
                    var origJson = Response.prototype.json;
                    if (origJson) {
                        Response.prototype.json = function() {
                            return origJson.apply(this, arguments).then(function(data) {
                                try {
                                    if (data && typeof data === 'object') {
                                        scanYouTubePlayerObject(data, 0);
                                        if (data.hlsManifestUrl || data.dashManifestUrl || data.video_versions || data.playable_url || data.playbackUrl) {
                                            scanTextForMedia(JSON.stringify(data));
                                        }
                                    }
                                } catch (e) {}
                                return data;
                            });
                        };
                    }
                    var origText = Response.prototype.text;
                    if (origText) {
                        Response.prototype.text = function() {
                            return origText.apply(this, arguments).then(function(txt) {
                                try {
                                    if (txt && (txt.indexOf('streamingData') >= 0 || txt.indexOf('hlsManifestUrl') >= 0 || txt.indexOf('.m3u8') >= 0 || txt.indexOf('.mp4') >= 0)) {
                                        scanTextForMedia(txt);
                                    }
                                } catch (e) {}
                                return txt;
                            });
                        };
                    }
                }
            } catch (e) {}

            var origOpen = XMLHttpRequest.prototype.open;
            XMLHttpRequest.prototype.open = function(method, url) {
                if (typeof url === 'string' && isMediaLikeUrl(url)) {
                    report(url, '', '');
                }
                this.addEventListener('load', function() {
                    try {
                        var ct = (this.getResponseHeader('content-type') || '').toLowerCase();
                        if (ct.indexOf('json') >= 0 || ct.indexOf('mpegurl') >= 0 || ct.indexOf('dash') >= 0) {
                            scanTextForMedia(this.responseText);
                        }
                    } catch (e) {}
                });
                return origOpen.apply(this, arguments);
            };

            if (window.fetch) {
                var origFetch = window.fetch;
                window.fetch = function(input) {
                    var u = (typeof input === 'string') ? input : (input && input.url ? input.url : '');
                    if (u && isMediaLikeUrl(u)) {
                        report(u, '', '');
                    }
                    return origFetch.apply(this, arguments).then(function(resp) {
                        try {
                            var ct = (resp.headers && resp.headers.get('content-type') || '').toLowerCase();
                            if (ct.indexOf('json') >= 0 || ct.indexOf('mpegurl') >= 0 || ct.indexOf('dash') >= 0) {
                                resp.clone().text().then(scanTextForMedia).catch(function(){});
                            }
                        } catch (e) {}
                        return resp;
                    });
                };
            }

            document.addEventListener('play', scheduleScan, true);
            document.addEventListener('loadedmetadata', scheduleScan, true);
            window.addEventListener('yt-navigate-finish', scheduleScan, true);
            window.addEventListener('yt-page-data-updated', scheduleScan, true);

            if (window.history) {
                var origPush = history.pushState;
                history.pushState = function() {
                    var r = origPush.apply(this, arguments);
                    scheduleScan();
                    return r;
                };
                var origReplace = history.replaceState;
                history.replaceState = function() {
                    var r = origReplace.apply(this, arguments);
                    scheduleScan();
                    return r;
                };
            }
            window.addEventListener('popstate', scheduleScan);
            window.addEventListener('hashchange', scheduleScan);

            try {
                var observeTarget = document.documentElement || document;
                if (observeTarget) {
                    var observer = new MutationObserver(scheduleScan);
                    observer.observe(observeTarget, { childList: true, subtree: true, attributes: true, attributeFilter: ['src'] });
                }
            } catch (e) {}
            window.__gnScanDom();
        })();
    """.trimIndent()

    val BACKGROUND_AUTOPLAY_NUDGE_SCRIPT: String = """
        (function() {
            try {
                var vids = document.querySelectorAll('video');
                for (var i = 0; i < vids.length; i++) {
                    var v = vids[i];
                    v.muted = true;
                    v.setAttribute('playsinline', 'true');
                    if (v.paused) {
                        var p = v.play();
                        if (p && p.catch) p.catch(function(){});
                    }
                }
                var playBtns = document.querySelectorAll('button.ytp-large-play-button, button[aria-label="Play"], .ytm-player-overlay-play-button, [data-testid="play-button"]');
                for (var j = 0; j < playBtns.length && j < 3; j++) {
                    try { playBtns[j].click(); } catch (e) {}
                }
                if (window.__gnScanDom) window.__gnScanDom();
            } catch (e) {}
        })();
    """.trimIndent()

    val PLAY_TO_CAPTURE_SCRIPT: String = """
        (function() {
            try {
                var vids = document.querySelectorAll('video');
                for (var i = 0; i < vids.length; i++) {
                    var v = vids[i];
                    v.setAttribute('playsinline', 'true');
                    if (v.paused) {
                        var p = v.play();
                        if (p && p.catch) {
                            p.catch(function() {
                                try {
                                    v.muted = true;
                                    v.play();
                                } catch (err) {}
                            });
                        }
                    }
                }
                var playBtns = document.querySelectorAll('button.ytp-large-play-button, button[aria-label="Play"], .ytm-player-overlay-play-button, [data-testid="play-button"]');
                for (var j = 0; j < playBtns.length && j < 3; j++) {
                    try { playBtns[j].click(); } catch (e) {}
                }
                if (window.__gnScanDom) window.__gnScanDom();
                setTimeout(function() {
                    if (window.__gnScanDom) window.__gnScanDom();
                }, 900);
            } catch (e) {}
        })();
    """.trimIndent()
}
