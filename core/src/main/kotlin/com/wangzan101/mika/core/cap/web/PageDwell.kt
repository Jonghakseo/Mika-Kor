// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.web

import com.wangzan101.mika.core.net.UrlHost
import com.wangzan101.mika.core.run.waitOrSteer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import com.wangzan101.mika.core.screen.uistate.DwellInterrupted
import com.wangzan101.mika.core.screen.uistate.IdleScroll
import com.wangzan101.mika.core.screen.uistate.PageLimitReached
import com.wangzan101.mika.core.screen.uistate.PlacePace

/**
 * Dwells per [PagePacing] within one task: a new page is recognized from the page address ([seen]), and the page pulling in another batch of content by itself while scrolling down ([loadedMore])
 * also counts as a page; before an action that changes page, [before] makes up the time this page has not yet dwelled, and hands how long it waited to [onWait] (recorded as this call's wait).
 * [pace] gives, by host name, what site knowledge says about how fast to browse this site.
 * When [idle] is given and the action is not done by screen coordinates (a port was passed), the page is gently scrolled a few times during the dwell as it arranges ([WebPort.idleScroll]), and the number of scrolls goes to [onIdleScroll].
 * When the pages from one site in this task reach the cap, [before] no longer waits and throws [PageLimitReached]: the caller does not perform this action;
 * the cap only governs browsing: an outward action in progress (sending, submitting, between [outwardStart] and [outwardEnd]) is not blocked,
 * and once this task has completed an outward action on this site, there is no cap any more.
 * When the user steers during the dwell ([waitOrSteer]), [before] no longer waits and throws [DwellInterrupted]: the caller likewise does not perform this action;
 * the part of this page's dwell that fell short does not count as dwelled, and is still made up before the next page change.
 */
internal class PageDwell(
    private val pacing: PagePacing,
    private val pace: (String) -> PlacePace = { PlacePace.NORMAL },
    private val idle: IdleScroll? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    /** Called after stopping (the argument is how many milliseconds it waited). */
    var onWait: (Long) -> Unit = {}

    /** Called after gently scrolling the page during the dwell (the argument is how many scrolls). */
    var onIdleScroll: (Int) -> Unit = {}

    /** Called after gently scrolling the page during the dwell, right before doing the action (look again at how things were before the action, so that the scrolling isn't counted as the action's effect). */
    var afterIdle: suspend () -> Unit = {}

    private var lastUrl: String? = null

    private val paces = HashMap<String, PlacePace>()

    val paced: Boolean get() = pacing.paced

    /** Saw the page's current address (from a screen read or opening a web page): if it differs from the last one seen (ignoring what follows #), a new page has come. */
    @Synchronized
    fun seen(url: String?) {
        val u = url?.substringBefore('#')?.takeIf { it.startsWith("http://") || it.startsWith("https://") } ?: return
        if (u == lastUrl) return
        lastUrl = u
        pacing.noteLoad(u, clock(), paceOf(u))
    }

    /** The address did not change, but the page pulled in another batch of content by itself (scrolling down to load more). */
    @Synchronized
    fun loadedMore() {
        lastUrl?.let { pacing.noteLoad(it, clock(), paceOf(it)) }
    }

    /** The user has answered: page counts for every site start over. */
    fun userAnswered() = pacing.userAnswered()

    /** Site (registrable domain) of the outward action in progress; null if none. */
    @Volatile private var outwardNow: String? = null

    /** An outward action is about to be done on [site] (site host name): this one is not blocked by the page cap. */
    fun outwardStart(site: String) { outwardNow = siteKey(site) }

    /** Outward action finished; when [done] (it succeeded), this site no longer has a page cap. */
    fun outwardEnd(site: String, done: Boolean) {
        outwardNow = null
        if (done) pacing.outwardDone(site)
    }

    /**
     * Before changing page: make up the dwell if this page has not dwelled enough; [target] is the URL to open (when opening a web page); if not given, the site of the current page is used. Returns how long it waited.
     * When [port] is given (the action is not done by screen coordinates), the page may be gently scrolled a few times during the dwell. With [gate], the page cap is checked first, and [PageLimitReached] is thrown when it is reached.
     */
    suspend fun before(target: String? = null, port: WebPort? = null, gate: Boolean = true): Long {
        val site = target ?: synchronized(this) { lastUrl } ?: return 0
        val p = paceOf(site)
        if (gate && siteKey(site) != outwardNow && pacing.capReached(site, p)) {
            throw PageLimitReached(hostOf(site), pacing.pagesOn(site), pacing.capFor(p) ?: 0, PageLimitReached.Scope.WEB_PAGES)
        }
        val wait = pacing.waitBefore(site, clock())
        if (wait <= 0) return 0
        if (port != null && idle != null) idleWait(port, idle, wait) else pause(wait)
        pacing.served(site)
        onWait(wait)
        return wait
    }

    /** Dwell [ms] milliseconds; if the user steers, stop dwelling and throw [DwellInterrupted]. */
    private suspend fun pause(ms: Long) {
        waitOrSteer { sleep(ms) } ?: throw DwellInterrupted()
    }

    /**
     * Wait [wait] milliseconds, gently scrolling a few times as [plan] arranges; when the port says scrolling is not convenient right now (a dialog, an input field holding focus, etc.), stop scrolling but still wait the full time.
     * When the user's steer cuts the dwell short, the scrolls done are still reported, and the screen the model holds is still marked stale.
     */
    private suspend fun idleWait(port: WebPort, plan: IdleScroll, wait: Long) {
        val start = clock()
        var done = 0
        suspend fun scrolled() { if (done > 0) { onIdleScroll(done); afterIdle() } }
        try {
            for (step in plan.plan(wait)) {
                val left = step.atMs - (clock() - start)
                if (left > 0) pause(left)
                val ok = try { port.idleScroll(step.fraction) } catch (e: CancellationException) { throw e } catch (e: Exception) { false }
                if (!ok) break
                done++
            }
            val rest = wait - (clock() - start)
            if (rest > 0) pause(rest)
        } catch (e: DwellInterrupted) {
            scrolled()
            throw e
        }
        scrolled()
    }

    private fun paceOf(site: String): PlacePace {
        val host = hostOf(site)
        return synchronized(paces) { paces.getOrPut(host) { pace(host) } }
    }

    private fun siteKey(site: String): String { val h = hostOf(site); return UrlHost.registrable(h) ?: h }

    private fun hostOf(site: String): String = UrlHost.of(if ("://" in site) site else "https://$site") ?: site

    /** Before scrolling down, note the responses the page has already received; after scrolling, compare with [afterScroll]: new batch data means more was loaded. */
    suspend fun scrollMark(port: WebPort): Set<String>? = if (!paced) null else try {
        port.captures(null, null, false).mapTo(HashSet()) { it.id }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    suspend fun afterScroll(port: WebPort, mark: Set<String>?) {
        mark ?: return
        val fresh = try { port.captures(null, null, false) } catch (e: CancellationException) { throw e } catch (e: Exception) { return }
        if (fresh.any { it.id !in mark && batch(it) }) loadedMore()
    }

    /** A response that looks like a batch of list data: fully received with success, JSON or text, not too small (small responses such as analytics and heartbeats do not count). */
    private fun batch(c: CapturedResponse): Boolean {
        if (c.state != CapturedResponse.State.DONE || c.status !in 200..299) return false
        val mime = c.mime?.lowercase().orEmpty()
        if ("json" !in mime && !mime.startsWith("text/")) return false
        return (c.size ?: 0) >= MORE_MIN_BYTES
    }

    private companion object {
        /** Minimum size of a response that counts as "another batch of content came". */
        const val MORE_MIN_BYTES = 2_048L
    }
}
