// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.action

import com.wangzan101.mika.core.net.UrlHost
import kotlin.random.Random

/**
 * Spacing between outward actions (pure logic, touches neither the clock nor the screen): sends, submits (contacting someone, filing an application), deletes and orders recognized by the irreversibility judgment,
 * when done one after another in the same website or App, are separated by a random amount of time, like a person handling them one by one rather than tapping in rapid succession.
 * Regardless of whether the page changed in between: dwell on a page change is handled separately by the web pacing. Phone and web share one scheme, because the judgment is the same.
 *
 * - the first one in a website (App) does not wait;
 * - after that, each one is spaced from the previous one by at least a random amount drawn from [Limits.firstGapMs]; the more done within this window, the more both bounds grow ([Limits.perActionMs]),
 *   never beyond [Limits.maxGapMs];
 * - the gap counts from when the previous one finished; time spent reading the page and thinking about the next step counts toward it, and only the shortfall is waited;
 * - web pages are identified by registrable domain (www.example.com and m.example.com are the same), the phone by package name; other websites and Apps are counted separately.
 *
 * [Off] never waits (used by tests and by callers that need no pacing).
 */
class OutwardPacing(private val random: Random?, val limits: Limits = Limits()) {
    /** Durations are in milliseconds. */
    data class Limits(
        /** Range of the gap between the second one and the first. */
        val firstGapMs: LongRange = 8_000L..20_000L,
        /** How much each bound grows for every further action (lower bound, upper bound). */
        val perActionMs: Pair<Long, Long> = 500L to 1_000L,
        /** Upper limit of the gap. */
        val maxGapMs: Long = 30_000L,
        /** The time window for counting "how many done recently". */
        val windowMs: Long = 30 * 60_000L,
    )

    private class Done(val site: String, val atMs: Long, val gapMs: Long)

    private val done = ArrayDeque<Done>()

    /** Paced (not [Off]). */
    val paced: Boolean get() = random != null

    /** How long to wait before the next outward action on [site]: the remaining time if the gap since the last one is not yet long enough, otherwise 0. */
    @Synchronized
    fun waitBefore(site: String, nowMs: Long): Long {
        if (random == null) return 0
        prune(nowMs)
        val last = done.lastOrNull { it.site == site } ?: return 0
        return (last.gapMs - (nowMs - last.atMs)).coerceIn(0, limits.maxGapMs)
    }

    /** An outward action was done on [site]: based on how many were done in this window, sets the minimum gap before the next one. */
    @Synchronized
    fun noteDone(site: String, nowMs: Long) {
        if (random == null) return
        prune(nowMs)
        val count = done.count { it.site == site } + 1
        done.addLast(Done(site, nowMs, gapAfter(count)))
    }

    /** The gap to the next one after [n] were done (n ≥ 1). */
    private fun gapAfter(n: Int): Long {
        val r = random ?: return 0
        val extra = (n - 1).toLong()
        val lo = (limits.firstGapMs.first + extra * limits.perActionMs.first).coerceAtMost(limits.maxGapMs)
        val hi = (limits.firstGapMs.last + extra * limits.perActionMs.second).coerceAtMost(limits.maxGapMs)
        return if (lo >= hi) hi else r.nextLong(lo, hi + 1)
    }

    private fun prune(nowMs: Long) {
        while (done.isNotEmpty() && nowMs - done.first().atMs > limits.windowMs) done.removeFirst()
    }

    companion object {
        /** Never waits. */
        val Off = OutwardPacing(null)

        /** Pacing like a person handling things one by one; [random] can be replaced by a fixed seed (tests). */
        fun human(random: Random = Random.Default, limits: Limits = Limits()) = OutwardPacing(random, limits)

        /** Which website or App a screen belongs to: web ([web] is true) by registrable domain, the phone by package name. */
        fun siteOf(packageName: String?, web: Boolean): String? {
            val p = packageName?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
            return if (web) UrlHost.registrable(p) ?: p else p
        }
    }
}
