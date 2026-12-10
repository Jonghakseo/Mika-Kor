// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.web

import com.wangzan101.mika.core.cap.web.KEEP_OPEN_HOURS
import com.wangzan101.mika.core.cap.web.KeptPageClose
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * How a page kept running in the background after its task ended looks from outside: which turn of which conversation it came from ([conversationId], [runId]), the user's own words [goal] of that turn,
 * the page's site, URL and title, the time it was kept and the time it closes automatically (wall clock, milliseconds).
 */
data class KeptPage(
    val id: Long,
    val conversationId: String,
    val runId: String?,
    val goal: String,
    val host: String,
    val url: String?,
    val title: String?,
    val keptAt: Long,
    val closesAt: Long,
)

/** Which task kept the page: conversation, run record ID, the user's own words. */
data class KeptOrigin(val conversationId: String, val runId: String?, val goal: String)

/**
 * Pure logic for kept pages (no WebView): at most one page globally; keeping a new one closes the old one first ([KeptPageClose.Replaced]); [expireIfDue] closes it at [closesAt][KeptPage.closesAt];
 * on close it releases what it holds ([release]) and reports to [onClosed] (written into that turn of the source conversation). [H] is what actually holds the page up (the tab and its display).
 * Remembers the most recently closed page and the reason, so it can still be filled in ([recordFor]) when that turn of the task hasn't been written into the conversation yet. Time comes from the caller, tests use a fake clock. Thread safe.
 */
class KeptPageSlot<H>(
    private val clock: () -> Long,
    private val release: (H) -> Unit,
    private val onClosed: (KeptPage, KeptPageClose) -> Unit = { _, _ -> },
    private val ttlMs: Long = KEEP_OPEN_HOURS * HOUR_MS,
) {
    private val _page = MutableStateFlow<KeptPage?>(null)
    /** The page kept at this moment; null when there is none. */
    val page: StateFlow<KeptPage?> = _page.asStateFlow()

    private var held: H? = null
    private var counter = 0L
    private var lastClosed: Pair<KeptPage, KeptPageClose>? = null

    /** Keeps the page held up by [handle]; if a page is already kept, closes it first. Returns the newly kept page. */
    fun keep(handle: H, origin: KeptOrigin, host: String, url: String?, title: String?): KeptPage {
        close(KeptPageClose.Replaced)
        val now = clock()
        val p = synchronized(this) {
            held = handle
            KeptPage(++counter, origin.conversationId, origin.runId, origin.goal, host, url, title, now, now + ttlMs).also { _page.value = it }
        }
        return p
    }

    /** Closes the kept page; returns false when none is kept. */
    fun close(reason: KeptPageClose): Boolean {
        val (p, h) = synchronized(this) {
            val p = _page.value ?: return false
            val h = held
            held = null
            _page.value = null
            lastClosed = p to reason
            p to h
        }
        h?.let { runCatching { release(it) } }
        onClosed(p, reason)
        return true
    }

    /** Closes the page [id] only if it is still kept (crash or reclaim callbacks can arrive late; don't close a page kept later by mistake). */
    fun closeIf(id: Long, reason: KeptPageClose): Boolean = if (_page.value?.id == id) close(reason) else false

    /** Closes it when its time is up ([KeptPageClose.Expired]); returns true if closed. */
    fun expireIfDue(): Boolean {
        val p = _page.value ?: return false
        return if (clock() >= p.closesAt) closeIf(p.id, KeptPageClose.Expired) else false
    }

    /** How long until it closes automatically (milliseconds, not below 0); null when none is kept. */
    fun remainingMs(): Long? = _page.value?.let { (it.closesAt - clock()).coerceAtLeast(0) }

    @Synchronized
    fun handle(): H? = held

    /**
     * The kept page to record for the turn of run [runId]: (site, reason it closed); the reason is null while still kept, and the whole result is null when that turn kept no page.
     * That turn is only written into the conversation when the task finishes, and the page may have closed in the meantime (crashed, replaced by a newly kept one); this can still provide it.
     */
    @Synchronized
    fun recordFor(runId: String?): Pair<String, String?>? {
        if (runId == null) return null
        _page.value?.takeIf { it.runId == runId }?.let { return it.host to null }
        return lastClosed?.takeIf { it.first.runId == runId }?.let { (p, r) -> p.host to r.wire }
    }

    companion object {
        const val HOUR_MS = 3_600_000L
    }
}
