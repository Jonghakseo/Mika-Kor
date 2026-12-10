// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The relock obligation left after a task unlocked the phone: it stays pending until the system confirms it is locked. */
class TaskRelockTest {
    @Test fun keepsObligationUntilSystemConfirmsLock() {
        val c = TaskRelock()
        c.unlocked(7)
        assertEquals(TaskRelock.Decision.WAIT, c.decide(runsRemain = true, locked = false, interactions = 7, canLock = true))
        assertEquals(TaskRelock.Decision.LOCK, c.decide(runsRemain = false, locked = false, interactions = 7, canLock = true))
        // The obligation remains until the system confirms: relocking can be retried if it was refused or didn't take effect
        assertTrue(c.hasPending())
        assertEquals(TaskRelock.Decision.LOCK, c.decide(runsRemain = false, locked = false, interactions = 7, canLock = true))
        c.confirmed()
        assertFalse(c.hasPending())
        assertEquals(TaskRelock.Decision.NONE, c.decide(runsRemain = false, locked = false, interactions = 7, canLock = true))
    }

    @Test fun onlyLocksAfterAnIdleGracePeriod() {
        val c = TaskRelock()
        c.unlocked(3)
        // New interaction on the main screen during the wait: wait for idle first, don't lock based on the old baseline
        assertEquals(TaskRelock.Decision.WAIT_IDLE, c.decide(runsRemain = false, locked = false, interactions = 4, canLock = true))
        // Interaction changed again during the idle period: not accepted, the obligation remains
        assertFalse(c.acceptIdle(start = 4, current = 5))
        assertTrue(c.hasPending())
        // Interaction didn't change again by the end of the idle period: accept the current count as the new baseline
        assertTrue(c.acceptIdle(start = 5, current = 5))
        assertEquals(TaskRelock.Decision.LOCK, c.decide(runsRemain = false, locked = false, interactions = 5, canLock = true))
        assertEquals(TaskRelock.Decision.WAIT_IDLE, c.decide(runsRemain = false, locked = false, interactions = 6, canLock = true))
    }

    @Test fun unavailableLockPathWarnsWithoutDroppingObligation() {
        val c = TaskRelock()
        c.unlocked(5)
        assertEquals(TaskRelock.Decision.WARN, c.decide(runsRemain = false, locked = false, interactions = 5, canLock = false))
        assertTrue(c.hasPending())
        // Already locked (for example the user locked it): the obligation is settled
        assertEquals(TaskRelock.Decision.NONE, c.decide(runsRemain = false, locked = true, interactions = 5, canLock = false))
        assertFalse(c.hasPending())
    }

    @Test fun nothingToRelockWithoutAnUnlock() {
        val c = TaskRelock()
        assertFalse(c.hasPending())
        assertEquals(TaskRelock.Decision.NONE, c.decide(runsRemain = false, locked = false, interactions = 0, canLock = true))
    }
}
