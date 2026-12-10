// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.net

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Whether an address is on this phone or on the local network. Looks only at the address itself, no DNS resolution.
 * - [isLocal] (strict): this phone (localhost, 127.0.0.0/8, ::1), private ranges (10/8, 172.16/12, 192.168/16, IPv6 fc00::/7),
 *   link-local (169.254/16, fe80::/10) and `.local` names. Used for things like whether plain http is safe.
 * - [bypassesProxy] (broader): addresses still connected directly when a network proxy is in use—besides [isLocal], hostnames without a dot (machine names on the local network),
 *   common local network suffixes (`.lan`, `.home.arpa`, `.internal`) and the carrier-grade NAT shared range 100.64/10 (mesh networking tools often assign devices this range).
 *   A proxy usually can't reach model services running on this phone or the local network, so they are connected directly.
 */
object LocalHosts {
    fun isLocal(host: String): Boolean {
        val h = normalize(host)
        if (h.isEmpty()) return false
        if (h == "localhost" || h.endsWith(".localhost") || h.endsWith(".local")) return true
        ipv4(h)?.let { (a, b) -> return privateIpv4(a, b) }
        if (':' in h) {
            // The full form of ::1 is also local loopback
            if (h == "::1" || h == "0:0:0:0:0:0:0:1") return true
            // ::ffff:a.b.c.d is IPv4-mapped IPv6, judged by the IPv4 part inside; local model services often write it this way
            if (h.startsWith("::ffff:")) {
                val (a, b) = ipv4(h.removePrefix("::ffff:")) ?: return false
                return privateIpv4(a, b)
            }
            val first = h.substringBefore(':').toIntOrNull(16) ?: return false
            return first and 0xfe00 == 0xfc00 || first and 0xffc0 == 0xfe80
        }
        return false
    }

    private fun privateIpv4(a: Int, b: Int) =
        a == 127 || a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 169 && b == 254)

    /**
     * Whether it is this phone, the local network, or the CGNAT range 100.64/10 commonly used by mesh networking tools.
     * VPNs like Tailscale assign devices addresses in this range and traffic is already encrypted at the network layer, so plain http is safe too;
     * so judgments like "is plain http acceptable" treat it as a private address. Recognizes this one range more than [isLocal].
     */
    fun isPrivateOrMesh(host: String): Boolean {
        if (isLocal(host)) return true
        val h = normalize(host)
        if (h.isEmpty()) return false
        ipv4(h)?.let { (a, b) -> return a == 100 && b in 64..127 }
        if (h.startsWith("::ffff:")) {
            val (a, b) = ipv4(h.removePrefix("::ffff:")) ?: return false
            return a == 100 && b in 64..127
        }
        return false
    }

    /** This host is still connected directly when a network proxy is in use. */
    fun bypassesProxy(host: String): Boolean {
        if (isLocal(host)) return true
        val h = normalize(host)
        if (h.isEmpty()) return false
        if (PROXY_SUFFIXES.any { h.endsWith(it) }) return true
        ipv4(h)?.let { (a, b) -> return a == 100 && b in 64..127 }
        if (':' in h) return false
        return '.' !in h
    }

    /** A plain http address not on this phone or the local network: keys and conversations would travel over the internet unencrypted. Unrecognized addresses don't count. */
    fun unencryptedRemote(url: String): Boolean {
        val u = url.trim().toHttpUrlOrNull() ?: return false
        return !u.isHttps && !isLocal(u.host)
    }

    private val PROXY_SUFFIXES = listOf(".lan", ".home.arpa", ".internal")

    /**
     * The browser's direct-connection rules (the same set as [bypassesProxy], written in the format the browser engine accepts); the engine connects local addresses directly anyway,
     * and hostnames without a dot are handled separately by "bypass simple hostnames".
     */
    val BYPASS_RULES: List<String> = listOf(
        "localhost", "*.localhost", "*.local", "*.lan", "*.home.arpa", "*.internal",
        "127.0.0.0/8", "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "100.64.0.0/10",
        "fc00::/7", "fe80::/10",
    )

    /** no_proxy for command-line tools: comma-separated hosts, suffixes and ranges (tools that don't understand ranges still recognize at least the first three). */
    const val NO_PROXY = "localhost,127.0.0.1,::1,127.0.0.0/8,10.0.0.0/8,172.16.0.0/12,192.168.0.0/16,169.254.0.0/16,100.64.0.0/10," +
        "fc00::/7,fe80::/10,.localhost,.local,.lan,.home.arpa,.internal"

    private fun normalize(host: String) = host.trim().trimStart('[').trimEnd(']').trimEnd('.').lowercase()

    /** The first two octets of a dotted-quad IPv4 address; null if it isn't IPv4. */
    private fun ipv4(h: String): Pair<Int, Int>? {
        val parts = h.split('.')
        if (parts.size != 4) return null
        val n = parts.map { p -> p.toIntOrNull()?.takeIf { p.isNotEmpty() && p.all(Char::isDigit) && it in 0..255 } ?: return null }
        return n[0] to n[1]
    }
}
