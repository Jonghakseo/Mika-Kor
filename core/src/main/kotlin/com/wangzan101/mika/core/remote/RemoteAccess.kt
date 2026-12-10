// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.remote

import com.wangzan101.mika.core.mcp.McpRpc
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.security.MessageDigest

/**
 * The door of the computer connection: every request passes here first and only then goes to the protocol layer. The order is fixed:
 * requests from a browser (with Origin) always get 403; too many auth failures from the same address get 429 first; a wrong access token gets 401. Routing and error serialization are left to the entry adapters.
 * Tokens are compared in constant time; failure counts are kept per request source ([HttpRequest.source]); [clock] is swappable so tests can move time.
 * During a cooldown even the correct token is not let through: letting it through would tell the guesser "this time you got it", and the cooldown could not stop token guessing.
 * Requests forwarded by the gateway are counted separately per caller the gateway saw, so one anonymous caller guessing wrong only cools down itself.
 * [token] is accepted from connections from anywhere; [loopbackToken] (the one for the computer connection over USB) is accepted only from local loopback connections.
 */
class RemoteAccess(
    private val token: () -> String?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxFailures: Int = 5,
    private val windowMs: Long = 60_000,
    private val lockMs: Long = 60_000,
    private val loopbackToken: () -> String? = { null },
) {
    sealed interface Verdict {
        data class Pass(val owner: String) : Verdict
        data class Reject(val status: Int, val message: String, val headers: Map<String, String> = emptyMap()) : Verdict
    }

    private class Failures(var count: Int, var since: Long, var lockedUntil: Long)
    private val failures = HashMap<String, Failures>()

    fun check(req: HttpRequest): Verdict {
        // Browser requests always carry Origin; MCP clients on a computer don't. Web pages should not be able to reach this port (guards against DNS rebinding)
        if (req.header("origin") != null) return Verdict.Reject(403, "Browser requests are not allowed")
        val who = req.source
        val now = clock()
        synchronized(failures) {
            val f = failures[who]
            if (f != null && f.lockedUntil > now) {
                val wait = ((f.lockedUntil - now + 999) / 1000).coerceAtLeast(1)
                return Verdict.Reject(429, "Too many failed attempts", mapOf("Retry-After" to wait.toString()))
            }
        }
        val given = presented(req)
        val loopback = if (req.remote.isLoopbackAddress) loopbackToken() else null
        // Compare both; don't skip a comparison just because the first one matched.
        val networkMatch = given != null && matches(given, token())
        val usbMatch = given != null && matches(given, loopback)
        if (given == null || !(networkMatch || usbMatch)) {
            fail(who, now)
            return Verdict.Reject(401, "Missing or wrong access token", mapOf("WWW-Authenticate" to "Bearer"))
        }
        synchronized(failures) { failures.remove(who) }

        // Ownership goes by the token slot, not the token value: after the token changes, old tasks still belong to this token slot ([RemoteOwnership]).
        return Verdict.Pass(if (networkMatch) RemoteOwnership.NETWORK else RemoteOwnership.USB)
    }

    /** The local listener and remote forwarding share authentication and protocol errors; only after passing does a request enter the task layer. */
    fun handle(req: HttpRequest, next: (HttpRequest) -> HttpResponse): HttpResponse = when (val verdict = check(req)) {
        is Verdict.Reject -> if (req.path == McpRpc.PATH)
            McpRpc.transportError(verdict.status, verdict.message, verdict.headers)
        else RemoteTaskApi.error(verdict.status, "access_denied", verdict.message, verdict.headers)
        is Verdict.Pass -> next(req.ownedBy(verdict.owner))
    }

    private fun presented(req: HttpRequest) = req.header("authorization")?.let { h ->
        if (h.length > 7 && h.substring(0, 7).equals("Bearer ", ignoreCase = true)) h.substring(7).trim() else null
    }

    private fun matches(given: String, expected: String?) = !expected.isNullOrEmpty() && same(given, expected)

    private fun fail(who: String, now: Long) = synchronized(failures) {
        val f = failures.getOrPut(who) { Failures(0, now, 0) }
        if (now - f.since > windowMs) { f.count = 0; f.since = now }
        f.count++
        if (f.count >= maxFailures) { f.lockedUntil = now + lockMs; f.count = 0; f.since = now }
        // When there are too many addresses keep only the recent ones, so the table doesn't grow without limit
        if (failures.size > 256) failures.entries.minByOrNull { it.value.since }?.let { failures.remove(it.key) }
    }

    companion object {
        /** Constant-time comparison: first digest each to the same length, then compare byte by byte, so the time doesn't vary with how many leading characters matched. */
        fun same(a: String, b: String): Boolean {
            val d = MessageDigest.getInstance("SHA-256")
            val x = d.digest(a.toByteArray(Charsets.UTF_8))
            val y = d.digest(b.toByteArray(Charsets.UTF_8))
            return MessageDigest.isEqual(x, y)
        }

        /**
         * Whether to accept connections from this address: local loopback, private local network ranges (10/8, 172.16/12, 192.168/16),
         * the carrier-grade NAT range commonly used by private networks (100.64/10), IPv4 link-local, and IPv6 unique local (fc00::/7) and link-local (fe80::/10).
         * Public addresses (for example over mobile data) are never accepted.
         */
        fun privateAddress(a: InetAddress): Boolean {
            val v4 = when (a) {
                is Inet4Address -> a.address
                is Inet6Address -> a.address.let { b ->
                    // Treat the IPv4-mapped IPv6 form (::ffff:a.b.c.d) as IPv4
                    if ((0 until 10).all { b[it] == 0.toByte() } && b[10] == 0xff.toByte() && b[11] == 0xff.toByte()) b.copyOfRange(12, 16) else null
                }
                else -> null
            }
            if (v4 != null) {
                val o0 = v4[0].toInt() and 0xff
                val o1 = v4[1].toInt() and 0xff
                return o0 == 127 || o0 == 10 || (o0 == 172 && o1 in 16..31) || (o0 == 192 && o1 == 168) ||
                    (o0 == 100 && o1 in 64..127) || (o0 == 169 && o1 == 254)
            }
            if (a.isLoopbackAddress) return true
            val b0 = a.address[0].toInt() and 0xff
            val b1 = a.address[1].toInt() and 0xff
            return (b0 and 0xfe) == 0xfc || (b0 == 0xfe && (b1 and 0xc0) == 0x80)
        }
    }
}
