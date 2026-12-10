// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.shell

/**
 * During wrap-up, waits for the tasks moved to the back of the main screen to really recede out of the user's sight (pure logic, no system APIs, tested directly by unit tests).
 *
 * After they are moved, the system plays a TO_BACK transition, during which TaskInfo.isVisible is still true, so a single "visible" reading can't be taken as a failure;
 * so look every [POLL_MS]: once none are visible, settle; those still visible are reordered to the very back again every [REORDER_EVERY_MS];
 * those still visible at [TIMEOUT_MS] can't stay in front of the user and go to the fallback ([Plan.Done.fallback]): moved back to Mika's display and closed with it, or closed directly if they can't be moved back
 * (the same path as for one that makes sound again after being moved), recorded in the result as not kept. Those no longer on the main screen (taken by another task, or already closed) are no longer handled and don't count as kept.
 */
object SettleBehind {
    const val TIMEOUT_MS = 2_000L
    const val REORDER_EVERY_MS = 750L
    const val POLL_MS = 100L

    /** The current state of one moved task: [onMain] it is still on the main screen; [visible] it is visible on the main screen (when isVisible can't be read, the caller gives "is it at the top of the main screen"). */
    data class Seen(val id: Int, val onMain: Boolean, val visible: Boolean)

    sealed interface Plan {
        /** Still in transition: [reorder] are those to reorder to the very back this round (may be empty), [gone] are no longer followed from now on; look again after [POLL_MS]. */
        data class Wait(val reorder: Set<Int>, val gone: Set<Int>) : Plan

        /** Settled: [kept] stay behind the main screen; [fallback] were still visible at the timeout and take the fallback; [gone] are no longer on the main screen. */
        data class Done(val kept: Set<Int>, val fallback: Set<Int>, val gone: Set<Int>) : Plan
    }

    /**
     * What to do this round. [moved] are the tasks still followed, [seen] is their current state (any not listed count as no longer on the main screen),
     * [elapsedMs] is how long since the wait began, [sinceReorderMs] is how long since the last reorder (null if not reordered yet).
     */
    fun plan(moved: Set<Int>, seen: List<Seen>, elapsedMs: Long, sinceReorderMs: Long?): Plan {
        val byId = seen.associateBy { it.id }
        val gone = moved.filterTo(LinkedHashSet()) { byId[it]?.onMain != true }
        val front = moved.filterTo(LinkedHashSet()) { byId[it]?.let { s -> s.onMain && s.visible } == true }
        val behind = moved - gone - front
        if (front.isEmpty()) return Plan.Done(behind, emptySet(), gone)
        if (elapsedMs >= TIMEOUT_MS) return Plan.Done(behind, front, gone)
        val due = sinceReorderMs == null || sinceReorderMs >= REORDER_EVERY_MS
        return Plan.Wait(if (due) front else emptySet(), gone)
    }

    /**
     * After the wait, settle once more back inside the lock (the lock is not held while waiting, and during that time a task may be taken by another task). [moved] is everything moved,
     * [fallback] are those still visible at the timeout, [seen] is the current state on the main screen: those not on the main screen no longer count as kept; the fallback is limited to those few from the timeout that are still visible now;
     * one that had already receded to the back and is visible again now was opened by the user, and is left where it is.
     */
    fun closeOut(moved: Set<Int>, fallback: Set<Int>, seen: List<Seen>): Plan.Done {
        val byId = seen.associateBy { it.id }
        val gone = moved.filterTo(LinkedHashSet()) { byId[it]?.onMain != true }
        val front = (fallback intersect moved).filterTo(LinkedHashSet()) { byId[it]?.let { s -> s.onMain && s.visible } == true }
        return Plan.Done(moved - gone - front, front, gone)
    }
}
