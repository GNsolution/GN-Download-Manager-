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

class GnMediaJsBridge(
    private val currentPageUrlProvider: () -> String,
    private val currentPageTitleProvider: () -> String,
    private val onMediaDetected: (DetectedStream) -> Unit,
    private val onBlobPlayerDetected: () -> Unit = {}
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

        val resolvedMime = mime?.takeIf { it.isNotBlank() } ?: SnifferUrlMatcher.guessMime(url)
        val resolvedQuality = quality?.takeIf { it.isNotBlank() }
            ?: SnifferUrlMatcher.inferQualityLabel(url, resolvedMime)

        onMediaDetected(
            DetectedStream(
                mediaUrl = url,
                pageUrl = currentPageUrlProvider(),
                pageTitle = currentPageTitleProvider(),
                mimeType = resolvedMime,
                qualityLabel = resolvedQuality
            )
        )
    }

    @JavascriptInterface
    fun reportBlobPlayer() {
        onBlobPlayerDetected()
    }
}

object SnifferUrlMatcher {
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

    fun isMediaCandidate(url: String): Boolean {
        val lower = url.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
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

        return lower.contains("mime=video") ||
            lower.contains("mime=audio") ||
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
     * parameters such as range, rn, rbuf, bytestart, and byteend.
     */
    fun canonicalMediaKey(url: String): String {
        val qIdx = url.indexOf('?')
        if (qIdx == -1) return url
        val base = url.substring(0, qIdx)
        val query = url.substring(qIdx + 1)
        val kept = query.split('&').filter { param ->
            val key = param.substringBefore('=').lowercase()
            key !in EPHEMERAL_CHUNK_PARAMS
        }
        return if (kept.isEmpty()) base else "$base?${kept.joinToString("&")}"
    }

    /**
     * Strips ephemeral chunk parameters (range, rn, rbuf, bytestart, byteend) when converting an
     * intercepted progressive chunk URL into a full-stream download/probe candidate.
     */
    fun stripEphemeralRangeParams(url: String): String {
        val qIdx = url.indexOf('?')
        if (qIdx == -1) return url
        val base = url.substring(0, qIdx)
        val query = url.substring(qIdx + 1)
        val kept = query.split('&').filter { param ->
            val key = param.substringBefore('=').lowercase()
            key !in EPHEMERAL_CHUNK_PARAMS
        }
        return if (kept.isEmpty()) base else "$base?${kept.joinToString("&")}"
    }

    private val EPHEMERAL_CHUNK_PARAMS = setOf("range", "rn", "rbuf", "bytestart", "byteend")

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
        return when {
            mimeType.contains("mpegurl") || lower.contains(".m3u8") -> "HLS Stream"
            mimeType.contains("dash") || lower.contains(".mpd") -> "DASH Stream"
            mimeType.startsWith("audio/") -> "Audio"
            else -> "Direct Media"
        }
    }

    val INJECT_SNIFFER_SCRIPT: String = """
        (function() {
            var seen = window.__gnSeen || (window.__gnSeen = Object.create(null));

            function resolveUrl(u) {
                try { return new URL(u, window.location.href).href; }
                catch (e) { return u; }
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
                if (Object.keys(seen).length > 200) return;
                seen[full] = true;
                window.GnMediaBridge.reportMedia(full, mime || '', quality || '');
            }

            function scanTextForMedia(txt) {
                if (!txt || typeof txt !== 'string' || txt.length > 250000) return;
                var normalized = txt.replace(/\\\//g, '/').replace(/\\u0026/gi, '&').replace(/&amp;/g, '&');
                var re = /https?:\/\/[^"'\s<>\\]+(?:\.(?:mp4|webm|m3u8|mpd|m4a|mp3)(?:\?[^"'\s<>\\]*)?|\?[^"'\s<>\\]*mime(?:_type)?=(?:video|audio)[^"'\s<>\\]*)/gi;
                var m;
                var count = 0;
                while ((m = re.exec(normalized)) !== null && count < 12) {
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

                    var metas = doc.querySelectorAll('meta[property="og:video"], meta[property="og:video:url"], meta[property="og:video:secure_url"], meta[property="og:audio"], meta[name="twitter:player:stream"]');
                    for (var i = 0; i < metas.length && i < 10; i++) {
                        var c = metas[i].getAttribute('content');
                        if (c && (/\.(mp4|webm|m3u8|mpd|m4a|mp3)(\?|$)/i.test(c) || /mime(?:_type)?=(?:video|audio)/i.test(c))) {
                            report(c, '', '');
                        }
                    }

                    var ldScripts = doc.querySelectorAll('script[type="application/ld+json"]');
                    for (var j = 0; j < ldScripts.length && j < 5; j++) {
                        try {
                            var parsed = JSON.parse(ldScripts[j].textContent || '{}');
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
            var resIdx = 0;
            window.__gnScanDom = function() {
                scanPending = false;
                scanDoc(document);
                try {
                    if (window.performance && performance.getEntriesByType) {
                        var entries = performance.getEntriesByType('resource');
                        var limit = Math.min(entries.length, resIdx + 120);
                        for (var i = resIdx; i < limit; i++) {
                            var u = entries[i] && entries[i].name ? entries[i].name : '';
                            if (/\.(mp4|webm|m3u8|mpd|m4a|mp3|aac|ogg)(\?|$)/i.test(u) || /mime(?:_type)?=(?:video|audio)/i.test(u)) {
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
                setTimeout(window.__gnScanDom, 700);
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

            var origOpen = XMLHttpRequest.prototype.open;
            XMLHttpRequest.prototype.open = function(method, url) {
                if (typeof url === 'string' && (/\.(mp4|webm|m3u8|mpd|m4a|mp3|aac|ogg)(\?|$)/i.test(url) || /mime(?:_type)?=(?:video|audio)/i.test(url))) {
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
                    if (u && (/\.(mp4|webm|m3u8|mpd|m4a|mp3|aac|ogg)(\?|$)/i.test(u) || /mime(?:_type)?=(?:video|audio)/i.test(u))) {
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

            var observer = new MutationObserver(scheduleScan);
            observer.observe(document.documentElement || document, { childList: true, subtree: true, attributes: true, attributeFilter: ['src'] });
            window.__gnScanDom();
        })();
    """.trimIndent()
}
