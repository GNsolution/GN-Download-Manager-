package com.example.browser

import android.content.Context
import org.json.JSONObject

data class DetectorPlatformRule(
    val id: String,
    val hosts: List<String>,
    val streamPatterns: List<Regex>,
    val preferChromiumBridgeOn403: Boolean,
    val supportsQueryRangeParam: Boolean,
    val stripCookiesOnSignedCdn: Boolean
)

/**
 * Loads the bundled HTML, CSS, JS, and JSON video-detector assets from assets/detector/.
 * Pure-Kotlin parsing helper also remains safe to invoke in local unit tests without Android Context.
 */
object DetectorAssetLoader {
    private const val RULES_PATH = "detector/rules.json"
    private const val OVERLAY_HTML_PATH = "detector/overlay.html"
    private const val OVERLAY_CSS_PATH = "detector/overlay.css"
    private const val SNIFFER_JS_PATH = "detector/sniffer.js"
    private const val CHUNK_BRIDGE_JS_PATH = "detector/chunk_bridge.js"

    @Volatile
    private var cachedRulesJson: String? = null
    @Volatile
    private var cachedOverlayHtml: String? = null
    @Volatile
    private var cachedOverlayCss: String? = null
    @Volatile
    private var cachedSnifferJs: String? = null
    @Volatile
    private var cachedChunkBridgeJs: String? = null
    @Volatile
    private var cachedPlatformRules: List<DetectorPlatformRule>? = null

    fun loadRulesJson(context: Context): String {
        cachedRulesJson?.let { return it }
        return readAssetText(context, RULES_PATH).also {
            if (it.isNotBlank()) cachedRulesJson = it
        }
    }

    fun loadPlatformRules(context: Context): List<DetectorPlatformRule> {
        cachedPlatformRules?.let { return it }
        val raw = loadRulesJson(context)
        if (raw.isBlank()) return emptyList()
        return parseRulesJson(raw).also {
            if (it.isNotEmpty()) cachedPlatformRules = it
        }
    }

    fun loadChunkBridgeScript(context: Context): String {
        cachedChunkBridgeJs?.let { return it }
        return readAssetText(context, CHUNK_BRIDGE_JS_PATH).also {
            if (it.isNotBlank()) cachedChunkBridgeJs = it
        }
    }

    fun buildDetectorInjectionScript(context: Context, showOverlay: Boolean): String {
        val rulesJson = loadRulesJson(context).ifBlank { "{}" }
        val overlayCss = cachedOverlayCss ?: readAssetText(context, OVERLAY_CSS_PATH).also {
            if (it.isNotBlank()) cachedOverlayCss = it
        }
        val overlayHtml = cachedOverlayHtml ?: readAssetText(context, OVERLAY_HTML_PATH).also {
            if (it.isNotBlank()) cachedOverlayHtml = it
        }
        val snifferJs = cachedSnifferJs ?: readAssetText(context, SNIFFER_JS_PATH).also {
            if (it.isNotBlank()) cachedSnifferJs = it
        }

        if (snifferJs.isBlank()) {
            return SnifferUrlMatcher.INJECT_SNIFFER_SCRIPT
        }

        return buildString {
            append("window.__gnShowOverlay = ").append(showOverlay).append(";\n")
            append("window.__gnDetectorRules = ").append(rulesJson).append(";\n")
            if (showOverlay) {
                append("window.__gnOverlayCss = ").append(JSONObject.quote(overlayCss)).append(";\n")
                append("window.__gnOverlayHtml = ").append(JSONObject.quote(overlayHtml)).append(";\n")
            }
            append(snifferJs)
        }
    }

    fun parseRulesJson(rawJson: String): List<DetectorPlatformRule> {
        return runCatching {
            val root = JSONObject(rawJson)
            val arr = root.optJSONArray("platforms") ?: return emptyList()
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id").trim()
                    if (id.isBlank()) continue
                    val hostsArr = obj.optJSONArray("hosts")
                    val hosts = buildList {
                        if (hostsArr != null) {
                            for (h in 0 until hostsArr.length()) {
                                hostsArr.optString(h).trim().takeIf { it.isNotBlank() }?.let(::add)
                            }
                        }
                    }
                    val patArr = obj.optJSONArray("streamPatterns")
                    val patterns = buildList {
                        if (patArr != null) {
                            for (p in 0 until patArr.length()) {
                                patArr.optString(p).trim().takeIf { it.isNotBlank() }?.let { rawPat ->
                                    runCatching { Regex(rawPat, RegexOption.IGNORE_CASE) }.getOrNull()?.let(::add)
                                }
                            }
                        }
                    }
                    add(
                        DetectorPlatformRule(
                            id = id,
                            hosts = hosts,
                            streamPatterns = patterns,
                            preferChromiumBridgeOn403 = obj.optBoolean("preferChromiumBridgeOn403", true),
                            supportsQueryRangeParam = obj.optBoolean("supportsQueryRangeParam", false),
                            stripCookiesOnSignedCdn = obj.optBoolean("stripCookiesOnSignedCdn", false)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun readAssetText(context: Context, assetPath: String): String {
        return runCatching {
            context.assets.open(assetPath).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrDefault("")
    }
}
