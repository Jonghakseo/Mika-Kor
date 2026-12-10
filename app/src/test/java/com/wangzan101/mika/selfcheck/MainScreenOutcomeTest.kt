// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.selfcheck

import com.wangzan101.mika.core.selfcheck.Advice
import com.wangzan101.mika.core.selfcheck.CheckStatus
import org.junit.Assert.assertEquals
import org.junit.Test

/** Main screen undisturbed: when the virtual display has no focus of its own, the main screen being affected is a known system limitation, reported as partial support rather than failure (#393, #80). */
class MainScreenOutcomeTest {
    @Test fun unchangedMainScreenPasses() {
        val outcome = MainScreenOutcome.of(emptyList(), focusShared = true, who = "Mika")
        assertEquals(CheckStatus.Pass, outcome.status)
    }

    @Test fun changeWithSharedFocusIsKnownLimitNotFailure() {
        val outcome = MainScreenOutcome.of(listOf("actions", "end"), focusShared = true, who = "Mika")
        assertEquals(CheckStatus.Partial, outcome.status)
        assertEquals(Advice.FocusShared, outcome.advice)
        assertEquals("top task changed during: actions, end (virtual display has no own focus)", outcome.detail)
    }

    @Test fun changeWithOwnFocusStillFails() {
        val outcome = MainScreenOutcome.of(listOf("end"), focusShared = false, who = "Mika")
        assertEquals(CheckStatus.Fail, outcome.status)
        assertEquals(Advice.MainScreenChanged, outcome.advice)
    }
}
