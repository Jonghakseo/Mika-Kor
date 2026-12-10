// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task.ui

import com.wangzan101.mika.core.trigger.MemoryTriggerStore
import com.wangzan101.mika.core.trigger.TriggerDefinition
import com.wangzan101.mika.core.trigger.TriggerSnapshot
import com.wangzan101.mika.core.trigger.TriggerWindow
import com.wangzan101.mika.core.trigger.TriggerWindowState
import com.wangzan101.mika.core.trigger.canToggle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Plans screen sections and row states: once a one-shot plan is claimed when due, enabled is already false, but this run is still going, so it must not count as completed/paused. */
class PlanSectionTest {
    private fun oneShot(enabled: Boolean = true, nextAtMs: Long = 1_000L) =
        TriggerDefinition(id = "once", threadId = "thread", goal = "提醒我", nextAtMs = nextAtMs, enabled = enabled)

    private fun window(state: TriggerWindowState, dueAtMs: Long) =
        TriggerWindow(triggerId = "once", dueAtMs = dueAtMs, claimedAtMs = dueAtMs, state = state)

    // Same as the scheduler: a one-shot plan is claimed by claimDue when due and enabled is set to false; after dispatch the window is Dispatched
    private fun claimedOneShot(due: Long, state: TriggerWindowState): TriggerSnapshot {
        val store = MemoryTriggerStore(TriggerSnapshot(listOf(oneShot(nextAtMs = due)), emptyList()))
        val claimed = store.claimDue(due).single()
        store.mark(claimed.key, state)
        return store.snapshot()
    }

    @Test fun dispatchedOneShotIsRunningNotCompleted() {
        val due = 1_000L
        val snapshot = claimedOneShot(due, TriggerWindowState.Dispatched)
        val plan = snapshot.triggers.single()
        val last = latestPlanWindow(snapshot.windows, plan.id)

        assertFalse("认领后一次性计划已被调度器关掉", plan.enabled)
        assertEquals(TriggerWindowState.Dispatched, last?.state)
        assertEquals(PlanSection.Running, planSection(plan, snapshot.windows, due + 1))
        assertNotEquals(PlanSection.Completed, planSection(plan, snapshot.windows, due + 1))
        assertEquals(PlanRowStatus.RunningNow, planRowStatus(plan, last))
    }

    @Test fun claimedAndActionDispatchedOneShotsAreRunningToo() {
        val due = 1_000L
        for (state in listOf(TriggerWindowState.Claimed, TriggerWindowState.ActionDispatched)) {
            val snapshot = claimedOneShot(due, state)
            val plan = snapshot.triggers.single()
            assertEquals(state.name, PlanSection.Running, planSection(plan, snapshot.windows, due + 1))
            assertEquals(state.name, PlanRowStatus.RunningNow, planRowStatus(plan, snapshot.windows.single()))
        }
    }

    // Plans the user paused manually (not yet due, recurring, calendar) still go under stopped; with no window the row state is still paused
    @Test fun pausedPlansStayStopped() {
        val pausedOnce = oneShot(enabled = false, nextAtMs = 5_000L)
        assertEquals(PlanSection.Stopped, planSection(pausedOnce, emptyList(), 1_000L))
        assertEquals(PlanRowStatus.Paused, planRowStatus(pausedOnce, null))

        // Even past nextAt it still goes under stopped: a plan with an interval is not treated as a completed one-shot plan
        val pausedInterval = pausedOnce.copy(id = "interval", intervalMs = 60_000L)
        assertEquals(PlanSection.Stopped, planSection(pausedInterval, emptyList(), 5_000L))
        assertEquals(PlanSection.Stopped, planSection(pausedInterval, emptyList(), 9_999L))
        assertEquals(PlanRowStatus.Paused, planRowStatus(pausedInterval, null))

        // The same for calendar plans: they must not be swallowed by the "expired one-shot plan" judgment
        val pausedCalendar = pausedOnce.copy(
            id = "calendar", calendarTime = "08:00", calendarZone = "Asia/Shanghai",
            calendarDays = listOf(1, 2, 3, 4, 5, 6, 7),
        )
        assertEquals(PlanSection.Stopped, planSection(pausedCalendar, emptyList(), 9_999L))
        assertEquals(PlanRowStatus.Paused, planRowStatus(pausedCalendar, null))
    }

    // A one-shot plan that really ran and was delivered, or that was kept after failing/skipping, still goes under completed
    @Test fun finishedOneShotStaysCompleted() {
        val due = 1_000L
        val plan = oneShot(enabled = false, nextAtMs = due)
        val expected = mapOf(
            TriggerWindowState.Delivered to PlanRowStatus.Done,
            TriggerWindowState.Failed to PlanRowStatus.Failed,
            TriggerWindowState.Skipped to PlanRowStatus.Checked,
        )
        for ((state, status) in expected) {
            val w = window(state, due)
            assertEquals(state.name, PlanSection.Completed, planSection(plan, listOf(w), due + 1))
            assertEquals(state.name, status, planRowStatus(plan, w))
        }
    }

    // When a manual run ended early and the plan was claimed only after its original slot, the latest run is chosen by claim time and picks the in-flight one: sections, row state and polling all look at it
    @Test fun latestWindowPicksTheInFlightOneAfterAManualRun() {
        val due = 8_000L
        val manualAt = 8_300L
        val scheduledAt = 9_000L
        val plan = oneShot(nextAtMs = due)
        val store = MemoryTriggerStore(TriggerSnapshot(listOf(plan), emptyList()))
        val manual = store.claimNow(plan.id, manualAt)!!
        store.mark(manual.key, TriggerWindowState.Delivered)
        // Claimed when the original slot came due (a manual run neither deletes this plan nor changes nextAt)
        val scheduled = store.claimDue(scheduledAt).single()
        store.mark(scheduled.key, TriggerWindowState.Dispatched)
        val snapshot = store.snapshot()
        val claimed = snapshot.triggers.single()

        assertFalse(claimed.enabled)
        assertEquals(2, snapshot.windows.size)
        val latest = latestPlanWindow(snapshot.windows, claimed.id)
        assertEquals(TriggerWindowState.Dispatched, latest?.state)
        assertEquals(due, latest?.dueAtMs)
        assertEquals(PlanSection.Running, planSection(claimed, snapshot.windows, scheduledAt + 1))
        assertEquals(PlanRowStatus.RunningNow, planRowStatus(claimed, latest))
        // The old logic picked the delivered manual-run window by dueAt and would stop polling
        assertTrue(PlanRunsInFlight().check(snapshot, scheduledAt))
    }

    // With no in-flight window, the latest run is taken by claim time, then by due time (consistent with how the list orders run records)
    @Test fun latestWindowWithoutInFlightUsesClaimedTimeFirst() {
        val older = TriggerWindow("once", dueAtMs = 100L, claimedAtMs = 100L, state = TriggerWindowState.Delivered)
        val newer = TriggerWindow("once", dueAtMs = 90L, claimedAtMs = 200L, state = TriggerWindowState.Failed)
        assertEquals(newer, latestPlanWindow(listOf(older, newer), "once"))
    }

    // A window claimed later that has already ended is still the latest: an earlier unfinished record must not cover it, or sections, row state and polling would contradict each other
    @Test fun newerSettledWindowWinsOverAnOlderUnfinishedOne() {
        val stale = TriggerWindow("once", dueAtMs = 1_000L, claimedAtMs = 1_000L, state = TriggerWindowState.Claimed)
        val newer = TriggerWindow("once", dueAtMs = 2_000L, claimedAtMs = 2_000L, state = TriggerWindowState.Failed)
        val snapshot = TriggerSnapshot(listOf(oneShot(enabled = false, nextAtMs = 1_000L)), listOf(stale, newer))
        val plan = snapshot.triggers.single()
        val latest = latestPlanWindow(snapshot.windows, plan.id)
        assertEquals(newer, latest)
        assertEquals(PlanSection.Completed, planSection(plan, snapshot.windows, 3_000L))
        assertEquals(PlanRowStatus.Failed, planRowStatus(plan, latest))
        assertFalse(PlanRunsInFlight().check(snapshot, 3_000L))
    }

    // An expired one-shot plan can't be toggled on even if a manual run put it under "Running":
    // turning it on would reschedule the alarm from the expired nextAt and fire by mistake after the manual run ends
    @Test fun expiredOneShotCannotBeToggledBackOn() {
        val due = 8_000L
        val plan = oneShot(enabled = false, nextAtMs = due)
        val store = MemoryTriggerStore(TriggerSnapshot(listOf(plan), emptyList()))
        val runNow = store.claimNow(plan.id, 9_000L)!!
        val snapshot = store.snapshot()
        val expired = snapshot.triggers.single()

        assertEquals(TriggerWindowState.Claimed, runNow.state)
        assertEquals(PlanSection.Running, planSection(expired, snapshot.windows, 10_000L))
        // This window's dueAt differs from nextAt, so checking only slotTaken would let it through
        assertTrue(expired.canToggle(snapshot.windows))
        assertFalse(canTogglePlan(expired, snapshot.windows, 10_000L))
        // An expired one-shot plan with no in-flight window can't be toggled either
        assertFalse(canTogglePlan(expired, emptyList(), 10_000L))
    }

    // Recurring plans and plans not yet due keep their behavior and can be toggled as usual
    @Test fun recurringAndNotYetDuePlansKeepTheirToggle() {
        val interval = oneShot(enabled = false, nextAtMs = 5_000L).copy(id = "interval", intervalMs = 60_000L)
        assertTrue(canTogglePlan(interval, emptyList(), 9_999L))

        val notDue = oneShot(enabled = false, nextAtMs = 5_000L)
        assertTrue(canTogglePlan(notDue, emptyList(), 1_000L))
    }

    // In-flight windows of other plans don't change this plan's section
    @Test fun anotherPlansInFlightWindowDoesNotAffectClassification() {
        val other = oneShot(enabled = false, nextAtMs = 5_000L).copy(id = "other")
        val otherInFlight = TriggerWindow("a", dueAtMs = 1_000L, claimedAtMs = 1_000L, state = TriggerWindowState.Dispatched)
        assertEquals(PlanSection.Stopped, planSection(other, listOf(otherInFlight), 2_000L))
        assertNull(latestPlanWindow(listOf(otherInFlight), other.id))
        assertEquals(PlanRowStatus.Paused, planRowStatus(other, null))
    }
}
