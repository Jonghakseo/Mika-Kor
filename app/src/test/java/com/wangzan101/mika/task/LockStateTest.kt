// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import com.wangzan101.mika.core.agent.TaskState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LockStateTest {
    private var interactive = false
    private var keyguardLocked = true
    private var deviceLocked = true
    private var reads = 0

    private fun TestScope.lockState() = LockState({ reads++; LockState.Reading(interactive, keyguardLocked, deviceLocked) }, backgroundScope)

    private fun TestScope.tick() {
        advanceTimeBy(DeviceStateWatcher.POLL_MS)
        runCurrent()
    }

    // The unlock broadcast arrives before the lock screen goes away: the read still says locked and no broadcast follows, yet the unlock must be noticed on its own
    @Test fun unlockSeenWithoutAnotherBroadcast() = runTest {
        val lock = lockState()
        val gate = TaskGate(lock.locked, MutableStateFlow(true)) { true }
        val reported = mutableListOf<TaskState?>()
        var passed = false
        launch { gate.pass { reported += it }; passed = true }
        runCurrent()
        assertEquals(TaskState.Held(TaskGate.LOCKED), reported.last())

        interactive = true
        lock.refresh() // SCREEN_ON or USER_PRESENT: the screen is on, the lock screen is still showing
        tick()
        assertFalse(passed)
        deviceLocked = false // The device actually unlocks (the lock screen goes away), with no broadcast
        tick()
        assertTrue(passed)
        assertEquals(null, reported.last())

        // No more reads once unlocked has been read
        val unlocked = reads
        repeat(10) { tick() }
        assertEquals(unlocked, reads)
    }

    // #638: polling doesn't stop while the screen is off; even if no screen-on or unlock broadcast ever arrives, polling must let it continue automatically.
    // The old guard blocked re-reads using the snapshot taken with the screen off (interactive=false); missing one SCREEN_ON left it stuck at "Waiting for you to unlock" forever.
    @Test fun screenOnAndUnlockSeenWithoutAnyBroadcast() = runTest {
        val lock = lockState() // Screen off, locked
        val gate = TaskGate(lock.locked, MutableStateFlow(true)) { true }
        val reported = mutableListOf<TaskState?>()
        var passed = false
        launch { gate.pass { reported += it }; passed = true }
        runCurrent()
        assertEquals(TaskState.Held(TaskGate.LOCKED), reported.last())

        val dark = reads
        repeat(5) { tick() } // Reads continue while the screen is off: there is no broadcast to rely on after the screen wakes
        assertTrue(reads > dark)
        assertFalse(passed)

        interactive = true // Screen on, SCREEN_ON did not arrive
        tick()
        assertFalse(passed) // The device is still locked; don't let it through
        deviceLocked = false // Unlocked, USER_PRESENT did not arrive either
        tick()
        assertTrue(passed)
        assertEquals(null, reported.last())
    }

    // On some ROMs the lock screen goes away first (keyguardLocked already false) while the device is still locked (deviceLocked still true):
    // polling must not stop just because the lock screen is gone, or deviceLocked never reads false and the task gets stuck at "Waiting for you to unlock".
    @Test fun unlockSeenWhenKeyguardClearsBeforeDevice() = runTest {
        interactive = true
        keyguardLocked = true
        deviceLocked = true
        val lock = lockState()
        val gate = TaskGate(lock.locked, MutableStateFlow(true)) { true }
        val reported = mutableListOf<TaskState?>()
        var passed = false
        launch { gate.pass { reported += it }; passed = true }
        runCurrent()
        assertEquals(TaskState.Held(TaskGate.LOCKED), reported.last())

        keyguardLocked = false // The lock screen goes away first
        tick()
        assertFalse(passed) // The device is still locked; it must not be let through
        deviceLocked = false // The device actually unlocks, with no broadcast
        tick()
        assertTrue(passed)
        assertEquals(null, reported.last())
    }

    // Re-read once as soon as a subscription starts: a missed wake/unlock doesn't have to wait another polling cycle
    @Test fun staleLockedHealsOnSubscribe() = runTest {
        val lock = lockState() // Read at creation: screen off, locked
        interactive = true
        deviceLocked = false // The system is actually awake and unlocked, but there was no broadcast and no subscriber was reading before

        val gate = TaskGate(lock.locked, MutableStateFlow(true)) { true }
        val reported = mutableListOf<TaskState?>()
        var passed = false
        launch { gate.pass { reported += it }; passed = true }
        runCurrent() // The subscription starts and re-reads immediately, without waiting for the first 500ms
        assertTrue(passed)
        assertEquals(null, reported.last())
    }

    // No reads while nobody is watching this state
    @Test fun noReadsWithoutSubscribers() = runTest {
        interactive = true
        val lock = lockState()
        runCurrent()
        val start = reads
        repeat(10) { tick() }
        assertEquals(start, reads)
        assertTrue(lock.locked.value)
    }
}
