// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings

import com.wangzan101.mika.core.device.shell.BuiltinShellStatus
import com.wangzan101.mika.task.PauseState
import com.wangzan101.mika.task.ResumeStep
import com.wangzan101.mika.task.planResumeSteps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Pause Mika": the persisted flag is the single source of truth, and only a successful write to disk counts; resume steps are computed from the real state.
 * Pausing/resuming itself has to read the system (accessibility list, wireless debugging switch) and doesn't run in JVM unit tests; the helper's projection is covered by core's
 * BuiltinShellEnginePauseTest.
 */
class MikaPauseTest {
    @Test
    fun setWritesToDiskBeforeTheValueChanges() {
        val disk = mutableListOf<Boolean>()
        val pause = MikaPause(false) { disk += it; true }
        assertTrue(pause.set(true))
        assertTrue(pause.paused())
        assertTrue(pause.state.value)
        assertEquals(listOf(true), disk)
        // The same value is not written to disk again.
        assertTrue(pause.set(true))
        assertEquals(listOf(true), disk)
    }

    @Test
    fun failedWriteLeavesTheFlagUnchanged() {
        val pause = MikaPause(false) { false }
        assertFalse(pause.set(true))
        assertFalse(pause.paused())
        val paused = MikaPause(true) { false }
        assertFalse(paused.set(false))
        assertTrue(paused.paused())
    }

    @Test
    fun restartReadsThePersistedFlag() {
        var disk = false
        MikaPause(disk) { disk = it; true }.set(true)
        assertTrue(MikaPause(disk) { disk = it; true }.paused())
    }

    private fun state(
        accessibility: AccessibilityState = AccessibilityState.On,
        wirelessDebugging: Boolean = true,
        helper: BuiltinShellStatus = BuiltinShellStatus.Running,
        helperPaired: Boolean = true,
    ) = PauseState(
        paused = false,
        accessibility = accessibility,
        wirelessDebugging = wirelessDebugging,
        helper = helper,
        helperPaired = helperPaired,
    )

    @Test
    fun everythingBackOnNeedsNoManualStep() {
        assertTrue(planResumeSteps(state()).isEmpty())
    }

    @Test
    fun accessibilityOffNeedsTheSettingsStep() {
        assertEquals(listOf(ResumeStep.OpenAccessibilitySettings), planResumeSteps(state(accessibility = AccessibilityState.Off)))
        // Same when the service is in the list but not running: the user has to turn it on by hand in system settings.
        assertEquals(
            listOf(ResumeStep.OpenAccessibilitySettings),
            planResumeSteps(state(accessibility = AccessibilityState.EnabledNotRunning)),
        )
    }

    @Test
    fun wirelessOffNeedsTheDeveloperOptionsStepOnlyForAPairedHelper() {
        assertEquals(listOf(ResumeStep.OpenWirelessDebuggingPage), planResumeSteps(state(wirelessDebugging = false)))
        // Helper started via Shizuku or root, wireless debugging never paired: don't require turning it on.
        assertTrue(planResumeSteps(state(wirelessDebugging = false, helperPaired = false)).isEmpty())
    }

    @Test
    fun lostPairingNeedsRePairing() {
        assertEquals(
            listOf(ResumeStep.RePairHelper),
            planResumeSteps(state(helper = BuiltinShellStatus.NotPaired, helperPaired = false)),
        )
    }

    @Test
    fun pausedHelperWithSavedPairingNeedsNoRePairing() {
        // Resuming after a pause: the helper is still Paused and the pairing is still there, so no re-pairing is needed.
        assertTrue(planResumeSteps(state(helper = BuiltinShellStatus.Paused)).isEmpty())
    }
}
