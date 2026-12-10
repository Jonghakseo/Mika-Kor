// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task.ui

import com.wangzan101.mika.core.trigger.TriggerWindow
import com.wangzan101.mika.core.trigger.TriggerWindowState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlanFailureReasonTest {
    private fun window(state: TriggerWindowState, reason: String?) =
        TriggerWindow(triggerId = "p1", dueAtMs = 1L, claimedAtMs = 1L, state = state, reason = reason)

    /** The plans screen shows the failure reason (design doc §17 item 2): when the unsuccessful run recorded a reason, include it. */
    @Test fun failedWindowShowsItsRecordedReason() {
        assertEquals("模型没配好", failedReason(window(TriggerWindowState.Failed, "模型没配好")))
    }

    /** Without a recorded reason (or only whitespace) it still just says "Failed"; line breaks in the reason collapse into one line so the list row doesn't grow taller. */
    @Test fun blankReasonsAndOtherStatesShowNoReason() {
        assertNull(failedReason(window(TriggerWindowState.Failed, null)))
        assertNull(failedReason(window(TriggerWindowState.Failed, "  \n ")))
        assertNull(failedReason(window(TriggerWindowState.Skipped, "condition_not_met")))
        assertEquals("网页打不开 换个时间再试", failedReason(window(TriggerWindowState.Failed, " 网页打不开\n换个时间再试 ")))
    }
}
