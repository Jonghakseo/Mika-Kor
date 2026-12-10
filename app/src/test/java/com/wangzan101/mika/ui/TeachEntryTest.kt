// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.ui

import com.wangzan101.mika.core.learn.teach.TeachPhase
import com.wangzan101.mika.core.learn.teach.TeachSession
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.wangzan101.mika.teach.ui.showDone

class TeachEntryTest {
    private fun saved(goal: String) = TeachSession(id = "s1", goal = goal, phase = TeachPhase.Saved)

    /** After accepting, the user comes in again with another goal: ask about the new goal first, do not stay on the previous one's "Learned" page. */
    @Test fun aNewGoalBringsBackTheIntroInsteadOfTheOldDonePage() {
        assertFalse(showDone(saved("在小红书搜装修"), "在地图里找充电桩"))
    }

    @Test fun enteringWithoutANewGoalStaysOnTheDonePage() {
        assertTrue(showDone(saved("在小红书搜装修"), null))
        assertTrue(showDone(saved("在小红书搜装修"), ""))
        assertTrue(showDone(saved("在小红书搜装修"), "在小红书搜装修"))
    }

    @Test fun onlyTheSavedPageIsDone() {
        assertFalse(showDone(saved("目标").copy(phase = TeachPhase.Recording), "别的目标"))
        assertFalse(showDone(null, "别的目标"))
    }
}
