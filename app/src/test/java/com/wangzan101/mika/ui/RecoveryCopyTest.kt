// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.ui

import org.junit.Rule
import com.wangzan101.mika.i18n.ChineseTexts
import com.wangzan101.mika.core.device.shell.AutoOnBlock
import com.wangzan101.mika.core.device.shell.HelperRestart
import com.wangzan101.mika.core.device.shell.RecoveryCapability
import com.wangzan101.mika.core.device.shell.RecoveryConsent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.core.device.shell.PermissionResult
import com.wangzan101.mika.core.device.shell.RepairOutcome
import com.wangzan101.mika.core.device.shell.RestoreOutcome
import com.wangzan101.mika.settings.ui.RecoveryCopy

class RecoveryCopyTest {
    @get:Rule val texts = ChineseTexts()

    @Test
    fun pendingNoteOnlyForDefaultOnesNotYetApplied() {
        val a11y = RecoveryCapability.Accessibility
        val fresh = RecoveryConsent()
        // Phone control not set up yet: the switch shows on, and the text below says to finish setup first
        assertNotNull(RecoveryCopy.pending(a11y, fresh, paired = false, autoFailed = emptyMap()))
        // Set up and being restored: say nothing more; restoring failed: say so plainly
        assertNull(RecoveryCopy.pending(a11y, fresh, paired = true, autoFailed = emptyMap()))
        assertNotNull(RecoveryCopy.pending(a11y, fresh, paired = true, autoFailed = mapOf(a11y to "x")))
        // Already in effect, or turned off by the user's own hand: say nothing
        assertNull(RecoveryCopy.pending(a11y, RecoveryConsent(applied = setOf(a11y)), paired = false, autoFailed = mapOf(a11y to "x")))
        assertNull(RecoveryCopy.pending(a11y, RecoveryConsent(declined = setOf(a11y)), paired = false, autoFailed = emptyMap()))
    }

    /** The helper was only ever started by a USB command: the two items that restart the helper via Wireless debugging say plainly they can't be used; the other items are as before. */
    @Test
    fun wirelessOnlyCapabilitiesSayTheyNeedPairingWhenStartedOverUsb() {
        val usb = HelperRestart.UsbCommand
        listOf(RecoveryCapability.RestoreAfterReboot, RecoveryCapability.AutoWirelessDebugging).forEach { c ->
            val note = RecoveryCopy.pending(c, RecoveryConsent(applied = setOf(c)), paired = true, autoFailed = emptyMap(), restart = usb)
            assertNotNull(c.name, note)
            // Ones the user turned off get no extra text; paired ones are as before
            assertNull(RecoveryCopy.pending(c, RecoveryConsent(declined = setOf(c)), paired = true, autoFailed = emptyMap(), restart = usb))
            assertNull(RecoveryCopy.pending(c, RecoveryConsent(applied = setOf(c)), paired = true, autoFailed = emptyMap(), restart = HelperRestart.Wireless))
        }
        assertNull(RecoveryCopy.pending(RecoveryCapability.Accessibility, RecoveryConsent(), paired = true, autoFailed = emptyMap(), restart = usb))
    }

    /** Started with Shizuku: the two items that restart via Wireless debugging explain that no Wireless debugging pairing is needed; the accessibility service and battery allowlist are as before. */
    @Test
    fun shizukuRestartExplainsNoWirelessPairingNeeded() {
        val shizuku = HelperRestart.Shizuku
        listOf(RecoveryCapability.RestoreAfterReboot, RecoveryCapability.AutoWirelessDebugging).forEach { c ->
            val note = RecoveryCopy.pending(c, RecoveryConsent(applied = setOf(c)), paired = false, autoFailed = emptyMap(), restart = shizuku)
            assertNotNull(c.name, note)
            assertNull(RecoveryCopy.pending(c, RecoveryConsent(declined = setOf(c)), paired = false, autoFailed = emptyMap(), restart = shizuku))
        }
        assertNull(RecoveryCopy.pending(RecoveryCapability.Accessibility, RecoveryConsent(applied = setOf(RecoveryCapability.Accessibility)), paired = false, autoFailed = emptyMap(), restart = shizuku))
        assertNull(RecoveryCopy.pending(RecoveryCapability.BatteryWhitelist, RecoveryConsent(applied = setOf(RecoveryCapability.BatteryWhitelist)), paired = false, autoFailed = emptyMap(), restart = shizuku))
    }

    /** Every failed path carries the reason the system gave and the vendor-specific hint: flipping the switch, automatic restore, automatically restarting the accessibility service, turning on Wireless debugging for you being refused, restore at boot. */
    @Test
    fun failuresCarryTheSystemReasonAndTheVendorHint() {
        val hint = R.string.rec_hint_oplus
        val reason = "pm grant: SecurityException"
        val tip = tr(hint)
        fun check(note: String?, withReason: Boolean = true) {
            assertNotNull(note)
            assertTrue(note, note!!.contains(tip))
            if (withReason) assertTrue(note, note.contains(reason))
        }
        check(RecoveryCopy.result(PermissionResult.Failed(reason), hint))
        check(RecoveryCopy.pending(RecoveryCapability.Accessibility, RecoveryConsent(), paired = true,
            autoFailed = mapOf(RecoveryCapability.Accessibility to reason), hint = hint))
        check(RecoveryCopy.restartFailed(RepairOutcome(restarted = false, atMillis = 0, attempts = 2, error = reason), hint))
        check(RecoveryCopy.autoOnBlocked(AutoOnBlock.Refused, reason, hint))
        check(RecoveryCopy.lastRestore(RestoreOutcome.PermissionMissing, hint), withReason = false)
        // Succeeded, or all commands succeeded and it just didn't connect: don't say it failed
        assertNull(RecoveryCopy.result(PermissionResult.Done, hint))
        assertNull(RecoveryCopy.restartFailed(RepairOutcome(restarted = false, atMillis = 0, attempts = 2), hint))
        assertNull(RecoveryCopy.restartFailed(RepairOutcome(restarted = true, atMillis = 0, attempts = 1, error = reason), hint))
    }

    @Test
    fun autoOnNoteOnlyWhenStopped() {
        assertNull(RecoveryCopy.autoOnBlocked(null))
        assertNotNull(RecoveryCopy.autoOnBlocked(AutoOnBlock.NotAllowedHere))
        assertEquals(AutoOnBlock.entries.size, AutoOnBlock.entries.mapNotNull(RecoveryCopy::autoOnBlocked).toSet().size)
    }
}
