// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.web

import com.wangzan101.mika.core.net.UrlHost
import kotlin.random.Random
import com.wangzan101.mika.core.screen.uistate.PlacePace

/**
 * Pace of reading a website page by page (pure logic, touches neither the clock nor the page): a person who opens a page always looks at it for a while before turning to the next page or opening the next item.
 * Each time a new page of content comes ([noteLoad]: a new address was opened, or the page pulled in another batch by itself while scrolling down), the dwell for that page is set by how many pages of this site were viewed recently;
 * before a later action that changes page (opening a same-site URL, tapping, going back, scrolling down, pressing a key), [waitBefore] is asked first: if this page has not dwelled enough, the remaining time is made up.
 *
 * - The first page on a site has no dwell (just arrived at this site, so the first action goes as usual);
 * - From the second page on, the dwell is picked at random within [Limits.firstDwellMs]; the more pages viewed in the last [Limits.windowMs], the more both bounds grow ([Limits.perPageMs]),
 *   never beyond [Limits.maxDwellMs];
 * - The dwell is counted from the moment that page came; time the model spends thinking and reading the page counts too, and only the shortfall is made up;
 * - Sites are identified by registrable domain (www.example.com and m.example.com are the same one); going to another site does not wait, and counting there starts from the first page.
 * - When site knowledge says this site limits browsing speed ([PlacePace.CAREFUL]), pages of this site dwell within the [careful] range (longer).
 * - When a page cap ([Limits.pageCap]) is given, pages from one site within one task are at most that many; once it is reached, [capReached] is true and the caller stops changing pages;
 *   not set by default (a hard stop to ask the user would leave reading and summarizing tasks, and tasks with nobody around, unfinished; the risk of being blocked is kept down by dwelling instead);
 *   counting starts over after the user answers ([userAnswered]). The cap only governs browsing: after this task has done an outward action on this site ([outwardDone], sending, submitting and the like),
 *   this site has no cap for the rest of this task (batch contacting and submitting applications must be able to go up to the site's own limit); dwelling stays as before.
 *
 * [Off] never waits and sets no page cap (for tests and callers that need no pacing).
 */
class PagePacing(private val random: Random?, val limits: Limits = Limits(), val careful: Limits = Limits.CAREFUL) {
    /** Durations are in milliseconds. */
    data class Limits(
        /** Dwell range for the second page of a site. */
        val firstDwellMs: LongRange = 4_000L..7_000L,
        /** How much both bounds grow for each further page (lower, upper). */
        val perPageMs: Pair<Long, Long> = 600L to 1_000L,
        /** Upper limit of the dwell: no page goes beyond it, however many pages there are. */
        val maxDwellMs: Long = 12_000L,
        /** Time window for counting "how many pages were viewed recently". */
        val windowMs: Long = 10 * 60_000L,
        /** Most pages from one site within one task (between user answers); null for no cap (default). */
        val pageCap: Int? = null,
    ) {
        companion object {
            /** Sites that limit browsing speed: dwell longer on each page. */
            val CAREFUL = Limits(firstDwellMs = 10_000L..16_000L, perPageMs = 600L to 1_000L, maxDwellMs = 30_000L)
        }
    }

    private class Load(val site: String, val atMs: Long, var dwellMs: Long, val limits: Limits)

    private val loads = ArrayDeque<Load>()

    /** How many pages came from each site in this task (since the user last answered); not cleared with the time window. */
    private val pages = HashMap<String, Int>()

    /** Sites where this task has done an outward action: the page cap no longer applies to them; a user answer does not clear this either. */
    private val outward = HashSet<String>()

    /** Paced (not [Off]). */
    val paced: Boolean get() = random != null

    /**
     * A new page of content came on site [site] (host name or URL both work); returns the dwell set for this page.
     * [pace] is what site knowledge says about how fast to browse this site.
     */
    @Synchronized
    fun noteLoad(site: String, nowMs: Long, pace: PlacePace = PlacePace.NORMAL): Long {
        if (random == null) return 0
        val key = key(site) ?: return 0
        prune(nowMs)
        val l = limitsFor(pace)
        val seen = loads.count { it.site == key }
        val dwell = if (seen == 0) 0 else dwellFor(seen + 1, l)
        loads.addLast(Load(key, nowMs, dwell, l))
        pages[key] = (pages[key] ?: 0) + 1
        return dwell
    }

    /** How many pages came on [site] in this task (since the user last answered). */
    @Synchronized
    fun pagesOn(site: String): Int = key(site)?.let { pages[it] } ?: 0

    /** Page cap for [pace]; null for none. */
    fun capFor(pace: PlacePace): Int? = limitsFor(pace).pageCap

    /** Pages from [site] have reached the cap: stop before changing page again (continue once the user agrees). Always false for sites with an outward action done ([outwardDone]) and for [Off]. */
    @Synchronized
    fun capReached(site: String, pace: PlacePace = PlacePace.NORMAL): Boolean =
        random != null && key(site)?.let { it in outward } != true && capFor(pace)?.let { pagesOn(site) >= it } == true

    /** This task did an outward action (sending, submitting) on [site]: this site has no page cap for the rest of the time. */
    @Synchronized
    fun outwardDone(site: String) {
        key(site)?.let(outward::add)
    }

    /** The user has answered (replied to a follow-up question, handed back a takeover): page counts for every site start over. */
    @Synchronized
    fun userAnswered() = pages.clear()

    /**
     * How long to wait before an action on [site] that may change page: the remaining time when the latest page came from this site and has not dwelled enough, otherwise 0.
     * Always 0 for [Off].
     */
    @Synchronized
    fun waitBefore(site: String?, nowMs: Long): Long {
        if (random == null) return 0
        val key = site?.let(::key) ?: return 0
        val last = loads.lastOrNull() ?: return 0
        if (last.site != key) return 0
        return (last.dwellMs - (nowMs - last.atMs)).coerceIn(0, last.limits.maxDwellMs)
    }

    /** The latest page on [site] has dwelled enough (the caller finished waiting): actions after this page no longer wait. */
    @Synchronized
    fun served(site: String) {
        val key = key(site) ?: return
        loads.lastOrNull()?.takeIf { it.site == key }?.dwellMs = 0
    }

    private fun limitsFor(pace: PlacePace) = if (pace == PlacePace.CAREFUL) careful else limits

    /** Dwell for page [n] (n ≥ 2) under [l]. */
    private fun dwellFor(n: Int, l: Limits): Long {
        val r = random ?: return 0
        val extra = (n - 2).toLong()
        val lo = (l.firstDwellMs.first + extra * l.perPageMs.first).coerceAtMost(l.maxDwellMs)
        val hi = (l.firstDwellMs.last + extra * l.perPageMs.second).coerceAtMost(l.maxDwellMs)
        return if (lo >= hi) hi else r.nextLong(lo, hi + 1)
    }

    private fun prune(nowMs: Long) {
        while (loads.isNotEmpty() && nowMs - loads.first().atMs > limits.windowMs) loads.removeFirst()
    }

    private fun key(site: String): String? {
        val host = UrlHost.of(if ("://" in site) site else "https://$site") ?: return null
        return UrlHost.registrable(host) ?: host
    }

    companion object {
        /** Never waits. */
        val Off = PagePacing(null)

        /** Pace like a person reading web pages; [random] can be replaced with a fixed seed (tests). */
        fun human(random: Random = Random.Default, limits: Limits = Limits(), careful: Limits = Limits.CAREFUL) =
            PagePacing(random, limits, careful)
    }
}
