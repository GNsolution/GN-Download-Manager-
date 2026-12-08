package com.example.security

import okhttp3.Dns
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.UnknownHostException

/**
 * Validates outbound HTTP(S) URLs and resolved network addresses to block local loopback,
 * link-local metadata endpoints, private LAN ranges, and non-HTTP schemes.
 */
object UrlSecurityValidator {

    private val BLOCKED_HOST_EXACT = setOf(
        "localhost",
        "ip6-localhost",
        "ip6-loopback",
        "localhost.localdomain",
        "metadata.google.internal",
        "metadata"
    )

    private val BLOCKED_HOST_SUFFIXES = listOf(
        ".localhost",
        ".local",
        ".internal",
        ".arpa"
    )

    fun isSafeExternalHttpUrlSyntaxOnly(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        if (trimmed.isBlank()) return false
        val lower = trimmed.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false

        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "http" && scheme != "https") return false

        val host = uri.host?.trim()?.lowercase()?.removePrefix("[")?.removeSuffix("]") ?: return false
        if (host.isBlank()) return false

        if (host in BLOCKED_HOST_EXACT) return false
        if (BLOCKED_HOST_SUFFIXES.any { host.endsWith(it) }) return false

        parseIpv4Octets(host)?.let { octets ->
            if (isRestrictedIpv4(octets)) return false
        }

        if (host.contains(':')) {
            val addr = runCatching { InetAddress.getByName(host) }.getOrNull()
            if (addr != null && isRestrictedInetAddress(addr)) return false
            if (host == "::" || host == "::1" || host.startsWith("fe80:") ||
                host.startsWith("fc") || host.startsWith("fd") || host.startsWith("ff")
            ) {
                return false
            }
        }

        return true
    }

    fun isSafeNetworkTarget(rawUrl: String): Boolean {
        if (!isSafeExternalHttpUrlSyntaxOnly(rawUrl)) return false
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
        val host = uri.host?.trim()?.removePrefix("[")?.removeSuffix("]") ?: return false

        val resolved = runCatching { InetAddress.getAllByName(host) }.getOrNull() ?: return true
        return resolved.none { isRestrictedInetAddress(it) }
    }

    fun safeDns(): Dns = safeDns(preferIpv4 = false)

    fun safeDns(preferIpv4: Boolean): Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val cleanHost = hostname.trim().lowercase().removePrefix("[").removeSuffix("]")
            if (cleanHost in BLOCKED_HOST_EXACT || BLOCKED_HOST_SUFFIXES.any { cleanHost.endsWith(it) }) {
                throw UnknownHostException("Restricted internal host blocked")
            }
            val addresses = Dns.SYSTEM.lookup(hostname)
            val filtered = addresses.filterNot { isRestrictedInetAddress(it) }
            if (filtered.isEmpty()) {
                throw UnknownHostException("Restricted private or loopback address blocked")
            }
            return if (preferIpv4) {
                filtered.sortedBy { if (it is Inet4Address) 0 else 1 }
            } else {
                filtered
            }
        }
    }

    fun isRestrictedInetAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress ||
            address.isLoopbackAddress ||
            address.isLinkLocalAddress ||
            address.isSiteLocalAddress ||
            address.isMulticastAddress
        ) {
            return true
        }
        if (address is Inet4Address) {
            val b = address.address
            val octets = intArrayOf(
                b[0].toInt() and 0xFF,
                b[1].toInt() and 0xFF,
                b[2].toInt() and 0xFF,
                b[3].toInt() and 0xFF
            )
            return isRestrictedIpv4(octets)
        }
        if (address is Inet6Address) {
            val bytes = address.address
            val firstByte = bytes[0].toInt() and 0xFF
            // Unique Local Address fc00::/7
            if ((firstByte and 0xFE) == 0xFC) return true
            // IPv4-mapped ::ffff:0:0/96
            val isV4Mapped = (0..9).all { bytes[it].toInt() == 0 } &&
                (bytes[10].toInt() and 0xFF) == 0xFF &&
                (bytes[11].toInt() and 0xFF) == 0xFF
            if (isV4Mapped) {
                val octets = intArrayOf(
                    bytes[12].toInt() and 0xFF,
                    bytes[13].toInt() and 0xFF,
                    bytes[14].toInt() and 0xFF,
                    bytes[15].toInt() and 0xFF
                )
                return isRestrictedIpv4(octets)
            }
        }
        return false
    }

    private fun parseIpv4Octets(host: String): IntArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val out = IntArray(4)
        for (i in 0 until 4) {
            val n = parts[i].toIntOrNull() ?: return null
            if (n !in 0..255) return null
            out[i] = n
        }
        return out
    }

    private fun isRestrictedIpv4(o: IntArray): Boolean {
        val a = o[0]
        val b = o[1]
        return when {
            a == 0 -> true // 0.0.0.0/8
            a == 10 -> true // 10.0.0.0/8
            a == 127 -> true // 127.0.0.0/8 loopback
            a == 169 && b == 254 -> true // 169.254.0.0/16 link-local / cloud metadata
            a == 172 && b in 16..31 -> true // 172.16.0.0/12
            a == 192 && b == 168 -> true // 192.168.0.0/16
            a == 100 && b in 64..127 -> true // 100.64.0.0/10 CGNAT
            a >= 224 -> true // multicast / reserved
            else -> false
        }
    }
}
