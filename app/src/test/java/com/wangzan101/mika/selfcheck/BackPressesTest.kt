// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.selfcheck

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Self-check pressing back: presses made while the IME is up close the IME and don't count; the total number of presses has a cap. */
class BackPressesTest {
    /** One screen: the IME takes [imePresses] presses to close (first clearing uncommitted text, then hiding), then another [pageLeavesAfter] presses make the page leave. */
    private class Screen(var imePresses: Int, val pageLeavesAfter: Int = 1) {
        var presses = 0
        private var pageBacks = 0
        var gone = false
        fun press() {
            presses++
            if (imePresses > 0) imePresses-- else if (++pageBacks >= pageLeavesAfter) gone = true
        }
    }

    private fun run(screen: Screen, tries: Int = 2, max: Int = 5) = runBlocking {
        BackPresses.until(tries, max, { screen.imePresses > 0 }, { screen.press() }, { screen.gone })
    }

    @Test fun keyboardThatTakesTwoPressesNoLongerFailsTheCheck() {
        // Before, both presses being eaten by the IME meant a failure
        val screen = Screen(imePresses = 2)
        assertTrue(run(screen))
        assertEquals(3, screen.presses)
    }

    @Test fun withoutKeyboardOnlyTheTriesCount() {
        val screen = Screen(imePresses = 0, pageLeavesAfter = Int.MAX_VALUE)
        assertFalse(run(screen))
        assertEquals(2, screen.presses)
    }

    @Test fun keyboardThatNeverHidesStopsAtTheCap() {
        val screen = Screen(imePresses = Int.MAX_VALUE)
        assertFalse(run(screen))
        assertEquals(5, screen.presses)
    }

    @Test fun firstPressLeavingIsEnough() {
        val screen = Screen(imePresses = 0)
        assertTrue(run(screen))
        assertEquals(1, screen.presses)
    }
}
