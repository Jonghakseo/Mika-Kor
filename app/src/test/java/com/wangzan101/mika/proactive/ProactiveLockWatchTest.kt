// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.proactive

import com.wangzan101.mika.proactive.ProactiveLockWatch.Reading
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ProactiveLockWatchTest {
    private var interactive = false
    private var keyguardLocked = true
    private var reads = 0

    private fun TestScope.watch() = ProactiveLockWatch({ reads++; Reading(interactive, keyguardLocked) }, backgroundScope)

    private fun TestScope.ticks(n: Int) = repeat(n) {
        advanceTimeBy(ProactiveLockWatch.POLL_MS)
        runCurrent()
    }

    @Test fun pollsOnlyWhenWatchingAndScreenOnWithKeyguard() {
        for (active in listOf(true, false)) for (i in listOf(true, false)) for (k in listOf(true, false)) {
            assertEquals("$active $i $k", active && i && k, ProactiveLockWatch.shouldPoll(active, Reading(i, k)))
        }
    }

    // No polling while the screen is off; nothing is read however long it waits
    @Test fun noPollWhileScreenOff() = runTest {
        val w = watch()
        w.start()
        assertTrue(w.locked.value)
        assertNull(w.pollJob)
        val before = reads
        advanceTimeBy(3_600_000); runCurrent()
        assertEquals(before, reads)
        assertNull(w.pollJob)
        // The same when the screen is off and the lock screen isn't up (just turned off, not locked yet)
        keyguardLocked = false
        w.refresh()
        assertTrue(w.locked.value)
        assertNull(w.pollJob)
    }

    // Screen on but the lock screen still up: poll until unlock is read, then stop; no more reads after that
    @Test fun pollStopsOnUnlock() = runTest {
        val w = watch()
        w.start()
        interactive = true
        w.refresh() // SCREEN_ON
        assertNotNull(w.pollJob)
        ticks(3)
        assertTrue(w.locked.value)
        keyguardLocked = false // The lock screen goes away, no broadcast
        ticks(1)
        assertFalse(w.locked.value)
        assertNull(w.pollJob)
        val after = reads
        ticks(20)
        assertEquals(after, reads)
    }

    // Screen turns off while polling: stops at the next read that sees it off
    @Test fun pollStopsWhenScreenGoesOff() = runTest {
        val w = watch()
        interactive = true
        w.start()
        assertNotNull(w.pollJob)
        interactive = false // The broadcast hasn't arrived yet; the poll reads it itself
        ticks(1)
        assertNull(w.pollJob)
        val after = reads
        ticks(20)
        assertEquals(after, reads)
        // Stops right away in the same way when the broadcast arrives first
        interactive = true
        w.refresh()
        assertNotNull(w.pollJob)
        interactive = false
        w.refresh() // SCREEN_OFF
        assertNull(w.pollJob)
        val now = reads
        ticks(20)
        assertEquals(now, reads)
    }

    // Stopping the watch stops polling; a broadcast arriving while stopped doesn't start it
    @Test fun stopCancelsAndKeepsPollOff() = runTest {
        val w = watch()
        interactive = true
        w.start()
        assertNotNull(w.pollJob)
        w.stop()
        assertNull(w.pollJob)
        w.refresh()
        assertNull(w.pollJob)
        val after = reads
        ticks(20)
        assertEquals(after, reads)
    }

    // Unlock -> lock again -> screen on: polling starts again
    @Test fun pollRestartsOnTheNextLockedScreenOn() = runTest {
        val w = watch()
        interactive = true
        w.start()
        keyguardLocked = false
        ticks(1)
        assertNull(w.pollJob)
        interactive = false; keyguardLocked = true
        w.refresh() // SCREEN_OFF
        assertNull(w.pollJob)
        interactive = true
        w.refresh() // SCREEN_ON
        assertNotNull(w.pollJob)
        assertTrue(w.pollJob!!.isActive)
        keyguardLocked = false
        ticks(1)
        assertFalse(w.locked.value)
        assertNull(w.pollJob)
    }
}
