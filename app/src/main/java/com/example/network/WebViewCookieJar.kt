package com.example.network

import android.webkit.CookieManager
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import java.util.concurrent.ConcurrentHashMap

/**
 * Bridges WebView [CookieManager] cookies with OkHttp's redirect-preserving in-memory cookie store
 * so both ExoPlayer streams and multi-segment downloads retain session cookies across redirects.
 */
class WebViewCookieJar : CookieJar {
    private val memoryStore = ConcurrentHashMap<String, MutableList<Cookie>>()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        val host = url.host.lowercase()
        val list = memoryStore.getOrPut(host) { mutableListOf() }
        synchronized(list) {
            cookies.forEach { incoming ->
                list.removeAll { it.name == incoming.name && it.domain == incoming.domain && it.path == incoming.path }
                if (incoming.expiresAt > System.currentTimeMillis()) {
                    list.add(incoming)
                }
            }
        }

        val cm = runCatching { CookieManager.getInstance() }.getOrNull() ?: return
        val urlStr = url.toString()
        cookies.forEach { cookie ->
            runCatching { cm.setCookie(urlStr, cookie.toString()) }
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        val result = LinkedHashMap<String, Cookie>()

        // 1. Load matching cookies from in-memory redirect jar
        memoryStore.values.forEach { bucket ->
            synchronized(bucket) {
                bucket.removeAll { it.expiresAt <= now }
                bucket.forEach { cookie ->
                    if (cookie.matches(url)) {
                        result["${cookie.name}@${cookie.domain}${cookie.path}"] = cookie
                    }
                }
            }
        }

        // 2. Merge cookies stored by embedded WebView CookieManager
        val rawHeader = runCatching {
            CookieManager.getInstance()?.getCookie(url.toString())
        }.getOrNull()

        if (!rawHeader.isNullOrBlank()) {
            rawHeader.split(';').forEach { pair ->
                val trimmed = pair.trim()
                val eqIdx = trimmed.indexOf('=')
                if (eqIdx > 0) {
                    val name = trimmed.substring(0, eqIdx).trim()
                    val value = trimmed.substring(eqIdx + 1).trim()
                    if (name.isNotBlank()) {
                        val parsed = Cookie.Builder()
                            .name(name)
                            .value(value)
                            .domain(url.host)
                            .path("/")
                            .build()
                        val key = "${parsed.name}@${parsed.domain}${parsed.path}"
                        result.putIfAbsent(key, parsed)
                    }
                }
            }
        }

        return result.values.toList()
    }
}
