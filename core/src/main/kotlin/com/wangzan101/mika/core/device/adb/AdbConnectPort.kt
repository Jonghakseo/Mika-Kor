// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.device.adb

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** The Wireless debugging port last connected to (App private storage). */
interface PortCache {
    fun load(): Int?
    fun save(port: Int)
}

/**
 * How many candidates each source gave in one search for the connect port (without the ports themselves; for diagnostics).
 * When [scanned] is true, this phone was scanned: [scanOpen] ports were open, [scanAdb] of them looked like adbd; [manual] means this attempt carried the port the user entered.
 */
data class ConnectCandidates(
    val property: Int,
    val mdns: Int,
    val cache: Int,
    val connected: Boolean,
    val scanned: Boolean = false,
    val scanOpen: Int = 0,
    val scanAdb: Int = 0,
    val manual: Boolean = false,
)

/**
 * Finds the connect port of Wireless debugging on this phone and connects. Tries in order and stops at whichever connects: the last connected port, the system property (only if readable), every port found by mDNS,
 * a scan of local ports ([scan], only when everything before failed), the port the user entered on the setup guide ([manual]).
 * mDNS alone isn't enough: adbd registers the service only once when Wireless debugging is turned on, the registration is lost when the mDNS daemon restarts, and some networks block multicast;
 * mDNS may also return stale old ports at the same time, so every port found is tried. A stale cached port is refused quickly, so it goes first.
 * When the user entered a port, don't scan (they were asked to enter one precisely because the scan found nothing); try it directly.
 * A refusal over TLS (UNAUTHORIZED, TLS_FAILED) doesn't necessarily mean the key is wrong: some systems let another service catch the first TLS handshake on the same port,
 * which refuses everyone's certificate, and only the next connection right after reaches adbd. So retry the same port once after [tlsRetryDelayMs], and if that fails move on to the other candidates;
 * only when all have been tried without connecting, and some port refused us this way, report UNAUTHORIZED (re-pairing needed). If a port refused us, still scan local ports (skipping those already tried):
 * the cache, property and mDNS may give an old port where a service still answers but doesn't accept the current key, while adbd has already moved to another port.
 * The scan has a time limit; UNAUTHORIZED is reported only when it finds nothing else.
 */
class AdbConnectPort(
    private val property: () -> Int?,
    private val finder: AdbServiceFinder,
    private val cache: PortCache,
    private val mdnsTimeoutMs: Long = 3_000,
    /** Reports the candidate count of each source once per connection attempt (connected or failed). */
    private val report: (ConnectCandidates) -> Unit = {},
    private val scan: LocalPortScan? = null,
    /** The port the user entered this time; null if none. */
    private val manual: () -> Int? = { null },
    /** Reported once when scanning local ports starts and once when it ends (the UI shows "Looking for the Wireless debugging port on this phone..."). */
    private val scanning: (Boolean) -> Unit = {},
    private val localHost: String = LOCALHOST,
    private val tlsRetryDelayMs: Long = 300,
) {
    /** Tries the candidates in turn with [open] and returns the first connected result; when none connects, throws UNAUTHORIZED if some port refused us, otherwise the last error. */
    suspend fun <T> connect(open: (host: String, port: Int) -> T): T {
        val tried = HashSet<AdbEndpoint>()
        val triedPorts = HashSet<Int>()
        var last: AdbConnectionException? = null
        var rejected: AdbConnectionException? = null
        val manualPort = manual()?.takeIf { it in 1..65535 }
        var scanResult: ScanResult? = null
        fun local(vararg ports: Int?) = ports.filterNotNull().map { AdbEndpoint(localHost, it) }
        val sources: List<suspend () -> List<AdbEndpoint>> = listOf(
            { local(cache.load()) },
            { local(property()) },
            { finder.findPorts(AdbServiceTypes.CONNECT, mdnsTimeoutMs).map { AdbEndpoint(localHost, it) } },
            {
                if (scan == null || manualPort != null) emptyList() else {
                    scanning(true)
                    try {
                        scan.scan(triedPorts).also { scanResult = it }.endpoints
                    } finally {
                        scanning(false)
                    }
                }
            },
            { local(manualPort) },
        )
        val counts = IntArray(sources.size)
        var connected = false
        try {
            for ((i, source) in sources.withIndex()) {
                // A source that can't be read (property blocked, mDNS won't start) counts as empty, not as a failure
                val endpoints = try {
                    source()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    emptyList()
                }
                counts[i] = endpoints.size
                for (ep in endpoints) {
                    if (ep.port !in 1..65535 || !tried.add(ep)) continue
                    triedPorts += ep.port
                    var retried = false
                    while (true) {
                        try {
                            return open(ep.host, ep.port).also { cache.save(ep.port); connected = true }
                        } catch (e: AdbConnectionException) {
                            // An address policy failure doesn't mean this port is temporarily unavailable: don't switch ports and continue, let alone retry automatically later.
                            if (e.reason == AdbConnectionException.Reason.NOT_LOCAL) throw e
                            val tls = e.reason == AdbConnectionException.Reason.UNAUTHORIZED ||
                                e.reason == AdbConnectionException.Reason.TLS_FAILED
                            if (tls && !retried) {
                                retried = true
                                delay(tlsRetryDelayMs)
                                continue
                            }
                            if (e.reason == AdbConnectionException.Reason.UNAUTHORIZED) rejected = e
                            last = e
                            break
                        }
                    }
                }
            }
            throw rejected ?: last ?: AdbConnectionException(AdbConnectionException.Reason.CONNECT_FAILED, "no wireless debugging port found")
        } finally {
            val s = scanResult
            report(
                ConnectCandidates(
                    property = counts[1], mdns = counts[2], cache = counts[0], connected = connected,
                    scanned = s != null, scanOpen = s?.open ?: 0, scanAdb = s?.adb ?: 0, manual = manualPort != null,
                ),
            )
        }
    }

    companion object {
        const val LOCALHOST = "127.0.0.1"
        /** The local port opened by `adb tcpip` (the one the USB start command uses). */
        const val TCPIP_PORT = 5555
    }
}
