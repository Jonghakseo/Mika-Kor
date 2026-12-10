// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.web

import kotlinx.coroutines.delay

/**
 * How long to wait after a web action. Waiting for the page to go quiet is as before ([domQuiet] with the old limit [domCapMs]; if the page keeps changing, it waits out the full limit without reporting it);
 * the network is a separate condition: only while requests sent by this action are still in flight ([networkBusy]) does it wait longer, at most [netCapMs] in total from the start of the action,
 * and after the requests end, it checks once more for page quiet within the remaining time. When the network was idle anyway, it waits as long as when there is no network record.
 * Returns whether the network went quiet within the limit (true when it did not wait for the network).
 */
object SettlePolicy {
    suspend fun settle(
        clock: () -> Long,
        domQuiet: suspend (capMs: Long) -> Boolean,
        networkBusy: () -> Boolean,
        domCapMs: Long,
        netCapMs: Long,
        pollMs: Long,
    ): Boolean {
        val deadline = clock() + netCapMs
        domQuiet(domCapMs)
        if (!networkBusy()) return true
        while (networkBusy()) {
            if (clock() >= deadline) return false
            delay(pollMs)
        }
        val left = deadline - clock()
        if (left > 0) domQuiet(minOf(left, domCapMs))
        return true
    }

    /**
     * Before reading a page, wait for the text to be stable (not just page quiet: with lazy loading and batched rendering the DOM may go quiet and then move again).
     * Every [intervalMs], take a (length, hash) of the text; the same as the previous one [stableIntervals] times in a row counts as stable;
     * while there is no text at all yet, it takes [emptyIntervals] times in a row (the page is most likely still loading). Returns false if still not stable at [capMs]; also false when no sample can be taken.
     */
    suspend fun contentStable(
        clock: () -> Long,
        sample: suspend () -> Pair<Int, Int>?,
        intervalMs: Long,
        stableIntervals: Int,
        emptyIntervals: Int,
        capMs: Long,
    ): Boolean {
        val deadline = clock() + capMs
        var last = sample() ?: return false
        var same = 0
        while (true) {
            if (clock() + intervalMs > deadline) return false
            delay(intervalMs)
            val now = sample() ?: return false
            same = if (now == last) same + 1 else 0
            last = now
            if (same >= if (now.first == 0) emptyIntervals else stableIntervals) return true
        }
    }
}
