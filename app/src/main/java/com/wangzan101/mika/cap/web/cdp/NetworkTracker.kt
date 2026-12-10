// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.web.cdp

import android.util.Log
import com.wangzan101.mika.core.cap.web.cdp.CdpSession
import com.wangzan101.mika.core.cap.web.CapturedResponse
import com.wangzan101.mika.core.cap.web.NetworkLedger
import com.wangzan101.mika.cap.web.WebTab
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.WeakHashMap

/**
 * Network record of one tab: Network is enabled only on first use (automatic wait after an action, web_capture),
 * and this tab session's `Network.*` events are subscribed and fed to [NetworkLedger]. It stops when the session drops or the tab closes, and is rebuilt on the new session at next use.
 * Only one session's events come in, so there is no need to filter by tab again; requests of child sessions (non-empty sessionId) are recorded per session.
 */
class NetworkTracker private constructor(
    private val session: CdpSession,
    private val clock: () -> Long,
) {
    private val ledger = NetworkLedger()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val bodyLock = Mutex()
    @Volatile var enabled = false
        private set

    // Subscribe before sending Network.enable: the event stream does not replay
    private suspend fun start(): Boolean {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            session.events.collect { e ->
                if (e.method.startsWith(NETWORK)) synchronized(ledger) { ledger.onEvent(e.method, e.params, clock(), e.sessionId) }
            }
        }
        scope.launch { session.closed.first { it }; close() }
        enabled = try {
            // Also cap the bodies the renderer keeps for getResponseBody: per item the same as the ledger's limit (larger ones are not fetched anyway);
            // the total is twice the ledger's, since small resources like images and scripts also take this buffer; leave some room so API responses are not pushed out
            session.send(
                "Network.enable",
                buildJsonObject {
                    put("maxResourceBufferSize", ledger.maxBodyBytes)
                    put("maxTotalBufferSize", ledger.maxTotalBodyBytes * 2)
                },
                timeoutMs = CALL_TIMEOUT_MS,
            )
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Network.enable failed: ${e.message}")
            false
        }
        if (!enabled) scope.cancel()
        return enabled
    }

    val alive: Boolean get() = enabled && !session.closed.value

    fun markAction() = synchronized(ledger) { ledger.markAction() }

    fun idle(): Boolean = synchronized(ledger) { ledger.isIdle(clock()) }

    /** Requests sent by this action are still in flight (or just finished); a dropped session counts as not busy. */
    fun actionBusy(): Boolean = alive && synchronized(ledger) { ledger.actionBusy(clock()) }

    /** Wait until the network is idle (no requests in flight and quiet for [NetworkLedger.quietMs]), at most [capMs]; returns false if still not idle when time is up. */
    suspend fun awaitIdle(capMs: Long): Boolean {
        val deadline = clock() + capMs
        while (true) {
            if (!alive) return true
            if (idle()) return true
            if (clock() >= deadline) return false
            delay(POLL_MS)
        }
    }

    fun list(urlContains: String?, method: String?, sinceLastAction: Boolean): List<CapturedResponse> =
        synchronized(ledger) { ledger.list(urlContains, method, sinceLastAction) }

    /** Get a response; if it should have a body not yet fetched, fetch it with `Network.getResponseBody` (without a body if that fails). */
    suspend fun get(id: String): CapturedResponse? = bodyLock.withLock {
        val fetch = synchronized(ledger) { ledger.bodyToFetch(id) }
        if (fetch != null && alive) {
            try {
                val r = session.send(
                    "Network.getResponseBody",
                    buildJsonObject { put("requestId", fetch.requestId) },
                    fetch.sessionId,
                    CALL_TIMEOUT_MS,
                )
                val body = (r["body"] as? JsonPrimitive)?.content
                val b64 = (r["base64Encoded"] as? JsonPrimitive)?.boolean == true
                if (body != null) synchronized(ledger) { ledger.putBody(id, body, b64) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The page has dropped this response (common after navigation) or the call timed out: return as usual, without the body
                Log.i(TAG, "getResponseBody $id failed: ${e.message}")
            }
        }
        synchronized(ledger) { ledger.get(id) }
    }

    fun close() {
        if (!scope.isActive) return
        val s = session
        if (enabled && !s.closed.value) {
            CoroutineScope(Dispatchers.IO).launch { runCatching { s.send("Network.disable", timeoutMs = CALL_TIMEOUT_MS) } }
        }
        enabled = false
        scope.cancel()
    }

    companion object {
        private const val TAG = "MikaNetTrack"
        private const val NETWORK = "Network."
        private const val POLL_MS = 100L
        private const val CALL_TIMEOUT_MS = 3_000L

        private val trackers = WeakHashMap<WebTab, NetworkTracker>()
        private val creating = Mutex()

        /**
         * This tab's network record, enabling Network on first call. null without a DevTools session or if enabling fails (the caller takes the old path).
         * Rebuilt on the current session when the session changed (reconnect) or the tab is closed.
         */
        suspend fun of(tab: WebTab, clock: () -> Long): NetworkTracker? {
            if (tab.destroyed || tab.crashed) {
                release(tab)
                return null
            }
            val session = tab.devtools.session(tab) ?: return null
            return creating.withLock {
                synchronized(trackers) { trackers[tab] }?.takeIf { it.session === session && it.alive }?.let { return@withLock it }
                synchronized(trackers) { trackers.remove(tab) }?.close()
                val t = NetworkTracker(session, clock)
                if (!t.start()) return@withLock null
                synchronized(trackers) { trackers[tab] = t }
                t
            }
        }

        /** The tab is closed: stop its record. */
        fun release(tab: WebTab) {
            synchronized(trackers) { trackers.remove(tab) }?.close()
        }
    }
}
