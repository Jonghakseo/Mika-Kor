// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task.ui

import com.wangzan101.mika.core.device.CredentialKind
import com.wangzan101.mika.settings.DeviceAccessConfig
import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenOffReadinessTest {
    @Test
    fun bothSwitchesOffMeansPhoneStepsWaitForTheUser() {
        assertEquals(PlanUnlockReadiness.Off, unlockReadiness(DeviceAccessConfig(kind = CredentialKind.Pin), deviceSecure = true))
        assertEquals(PlanUnlockReadiness.Off, unlockReadiness(DeviceAccessConfig(), deviceSecure = false))
    }

    @Test
    fun eitherSwitchAuthorizesScheduledUnlockLikeTheRunDoes() {
        val pin = CredentialKind.Pin
        assertEquals(PlanUnlockReadiness.Ready, unlockReadiness(DeviceAccessConfig(localEnabled = true, kind = pin), deviceSecure = true))
        // The scheduled-task remote switch also counts as authorization (taskUnlockAuthorization of RunPhoneStage)
        assertEquals(PlanUnlockReadiness.Ready, unlockReadiness(DeviceAccessConfig(enabled = true, kind = pin), deviceSecure = true))
    }

    @Test
    fun secureLockWithoutASavedCredentialNeedsSetupButASwipeLockDoesNot() {
        assertEquals(PlanUnlockReadiness.NeedsCredential, unlockReadiness(DeviceAccessConfig(localEnabled = true), deviceSecure = true))
        assertEquals(PlanUnlockReadiness.Ready, unlockReadiness(DeviceAccessConfig(localEnabled = true), deviceSecure = false))
    }

    @Test
    fun secureLockWithoutCredentialUnlockSupportIsUnsupportedWhateverTheSwitches() {
        val pin = CredentialKind.Pin
        assertEquals(PlanUnlockReadiness.Unsupported,
            unlockReadiness(DeviceAccessConfig(localEnabled = true, kind = pin), deviceSecure = true, credentialUnlock = false))
        assertEquals(PlanUnlockReadiness.Unsupported, unlockReadiness(DeviceAccessConfig(), deviceSecure = true, credentialUnlock = false))
        // Swipe unlock or no screen lock: no credentials to enter, works as usual
        assertEquals(PlanUnlockReadiness.Ready,
            unlockReadiness(DeviceAccessConfig(localEnabled = true), deviceSecure = false, credentialUnlock = false))
    }

    @Test
    fun blockedFlagFollowsThePathTheRunWillTake() {
        val pin = CredentialKind.Pin
        // With the local switch on it takes the local branch and looks only at the local disabled flag
        assertEquals(PlanUnlockReadiness.Blocked,
            unlockReadiness(DeviceAccessConfig(localEnabled = true, kind = pin, localBlocked = true), deviceSecure = true))
        assertEquals(PlanUnlockReadiness.Ready,
            unlockReadiness(DeviceAccessConfig(localEnabled = true, enabled = true, kind = pin, blocked = true), deviceSecure = true))
        // With only the remote switch on, it looks at the remote disabled flag
        assertEquals(PlanUnlockReadiness.Blocked,
            unlockReadiness(DeviceAccessConfig(enabled = true, kind = pin, blocked = true), deviceSecure = true))
    }
}
