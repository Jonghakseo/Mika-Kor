// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.trigger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TriggerToggleTest {
    private val now = 1_000_000L

    private fun plan(enabled: Boolean = false) =
        TriggerDefinition("plan", "thread", "goal", now + 60_000, enabled = enabled)

    private fun window(dueAtMs: Long, state: TriggerWindowState = TriggerWindowState.Delivered) =
        TriggerWindow("plan", dueAtMs, dueAtMs, state = state)

    private fun engine(plan: TriggerDefinition, window: TriggerWindow?): TriggerEngine {
        val store = MemoryTriggerStore(TriggerSnapshot(listOf(plan), listOfNotNull(window)))
        return TriggerEngine(store, {}, dispatch = { _, _ -> })
    }

    /** A manual run is recorded only in the "now" slot and does not take the plan's own next slot, so the plan can be turned on again after pausing. */
    @Test fun manualRunDoesNotBlockResumingAOneShot() {
        val plan = plan()
        val manual = window(now)

        assertTrue(plan.canToggle(listOf(manual)))
        assertTrue(engine(plan, manual).setEnabled(plan.id, true, now))
    }

    /** A one-time plan that has run at its scheduled time cannot be turned on again; to run it again, change the time or run it now; the toggle and the engine must judge it the same way. */
    @Test fun aOneShotThatUsedItsOwnSlotCannotBeResumed() {
        val plan = plan()
        val used = window(plan.nextAtMs)

        assertFalse(plan.canToggle(listOf(used)))
        assertFalse(engine(plan, used).setEnabled(plan.id, true, now))
    }

    @Test fun enabledPlansCanAlwaysBePaused() {
        val plan = plan(enabled = true)
        assertTrue(plan.canToggle(listOf(window(plan.nextAtMs))))
    }

    /** The user paused the plan while its condition check was still running: even when that check finishes it must not dispatch the action, and the ledger keeps no Dispatched. */
    @Test fun pausingAConditionPlanSkipsItsInFlightWindow() {
        val plan = plan(enabled = true).copy(conditionGoal = "price above 100")
        val checking = window(plan.nextAtMs, TriggerWindowState.Dispatched)
        val store = MemoryTriggerStore(TriggerSnapshot(listOf(plan), listOf(checking)))

        assertTrue(TriggerEngine(store, {}, dispatch = { _, _ -> }).setEnabled(plan.id, false, now))

        val skipped = store.windows().single { it.key == checking.key }
        assertEquals(TriggerWindowState.Skipped, skipped.state)
        assertEquals(CONDITION_PLAN_DISABLED, skipped.reason)
        assertTrue(store.windows().none { it.state == TriggerWindowState.Dispatched })
        assertFalse(store.get(plan.id)!!.enabled)
    }

    @Test fun repeatingPlansStayToggleable() {
        val plan = plan().copy(intervalMs = 60_000)

        assertTrue(plan.canToggle(emptyList()))
        assertTrue(engine(plan, null).setEnabled(plan.id, true, now))
    }
}
