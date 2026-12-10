// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task.ui

import com.wangzan101.mika.core.trigger.ExecutionWindow
import com.wangzan101.mika.core.trigger.TriggerDefinition
import com.wangzan101.mika.core.trigger.TriggerSnapshot
import com.wangzan101.mika.core.trigger.TriggerWindow
import com.wangzan101.mika.core.trigger.TriggerWindowState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * While the plans screen is open, if any plan's latest run is still going (the list says "Running"), re-read every so often; only when it finishes (for example failing at once while the mini app is closed) does it change to the result;
 * once all have finished there is no need to re-read.
 */
class PlanRunsInFlightTest {
    private fun w(id: String, due: Long, state: TriggerWindowState) = TriggerWindow(triggerId = id, dueAtMs = due, claimedAtMs = due, state = state)
    private fun snap(vararg windows: TriggerWindow) = TriggerSnapshot(emptyList(), windows.toList())
    private fun planRunsInFlight(snapshot: TriggerSnapshot) = PlanRunsInFlight().check(snapshot, 0L)

    @Test fun enabledPlanNeedsARefreshWhenItBecomesDue() {
        val plan = TriggerDefinition(id = "p1", threadId = "t1", goal = "test", nextAtMs = 2_000L)
        val snapshot = TriggerSnapshot(listOf(plan), emptyList())
        val runs = PlanRunsInFlight()
        assertFalse(runs.check(snapshot, 1_999L))
        assertTrue(runs.check(snapshot, 2_000L))
        assertTrue(runs.check(snapshot, 2_001L))
    }

    @Test fun disabledOverduePlanNeedsNoRefresh() {
        val plan = TriggerDefinition(id = "p1", threadId = "t1", goal = "test", nextAtMs = 2_000L, enabled = false)
        assertFalse(PlanRunsInFlight().check(TriggerSnapshot(listOf(plan), emptyList()), 2_001L))
    }

    @Test fun duePlanOutsideExecutionWindowWaitsUntilWindowOpens() {
        fun at(text: String) = Instant.parse(text).toEpochMilli()
        val plan = TriggerDefinition(
            id = "p1",
            threadId = "t1",
            goal = "test",
            nextAtMs = at("2026-11-06T08:00:00Z"),
            executionWindowZone = "UTC",
            executionWindows = listOf(ExecutionWindow(9 * 60, 10 * 60)),
        )
        val snapshot = TriggerSnapshot(listOf(plan), emptyList())
        val runs = PlanRunsInFlight()
        assertFalse(runs.check(snapshot, at("2026-11-06T08:00:00Z")))
        assertFalse(runs.check(snapshot, at("2026-11-06T08:59:59Z")))
        assertTrue(runs.check(snapshot, at("2026-11-06T09:00:00Z")))
        assertTrue(runs.check(snapshot, at("2026-11-06T09:30:00Z")))
        assertFalse(runs.check(snapshot, at("2026-11-06T10:00:00Z")))
    }

    @Test fun latestWindowStillRunningNeedsARefresh() {
        assertTrue(planRunsInFlight(snap(w("p1", 1, TriggerWindowState.Delivered), w("p1", 2, TriggerWindowState.Claimed))))
        assertTrue(planRunsInFlight(snap(w("p1", 2, TriggerWindowState.Dispatched))))
        assertTrue(planRunsInFlight(snap(w("p1", 2, TriggerWindowState.ActionDispatched), w("p2", 2, TriggerWindowState.Failed))))
    }

    @Test fun finishedLatestWindowsNeedNoRefresh() {
        assertFalse(planRunsInFlight(snap()))
        assertFalse(planRunsInFlight(snap(w("p1", 1, TriggerWindowState.Claimed), w("p1", 2, TriggerWindowState.Failed))))
        assertFalse(planRunsInFlight(snap(w("p1", 2, TriggerWindowState.Skipped), w("p2", 3, TriggerWindowState.Delivered))))
    }

    // The task service stopped right after the result was saved, so this run is first recorded as "Result needs checking" (Unknown) and changes to delivered or failed only once the outcome is judged:
    // keep re-reading while the list says "Result needs checking" too, otherwise the result only shows after leaving and coming back (device acceptance E5)
    @Test fun resultStillBeingConfirmedNeedsARefresh() {
        assertTrue(planRunsInFlight(snap(w("p1", 1, TriggerWindowState.Delivered), w("p1", 2, TriggerWindowState.Unknown))))
    }

    // Some "Result needs checking" runs never settle (process restarted before dispatch, dispatch error): even with the page open it must not re-read every 2 seconds forever.
    // Once the limit has passed since it was first seen pending, treat it as settled; a new run that shows up later is re-read as usual
    @Test fun aResultThatNeverGetsConfirmedStopsTheRefreshAfterAWhile() {
        val runs = PlanRunsInFlight(pendingMaxMs = 60_000L)
        val stale = snap(w("p1", 1, TriggerWindowState.Unknown))
        assertTrue(runs.check(stale, 1_000L))
        assertTrue(runs.check(stale, 60_999L))
        assertFalse(runs.check(stale, 61_000L))
        assertFalse(runs.check(stale, 600_000L))
        // Another plan just finished and is pending confirmation: start counting again
        assertTrue(runs.check(snap(w("p1", 1, TriggerWindowState.Unknown), w("p2", 5, TriggerWindowState.Unknown)), 600_000L))
        // Runs still going are not subject to this limit
        assertTrue(runs.check(snap(w("p1", 1, TriggerWindowState.Unknown), w("p3", 9, TriggerWindowState.Dispatched)), 10_000_000L))
    }
}
