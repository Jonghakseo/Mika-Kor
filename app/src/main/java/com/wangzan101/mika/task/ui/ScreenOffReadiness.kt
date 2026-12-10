// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task.ui

import com.wangzan101.mika.settings.DeviceAccessConfig

/** The battery policy the system gives Mika. When restricted, both alarms and foreground services may be blocked, so a plan may not run when due. */
internal enum class PlanBatteryPolicy { Restricted, Managed, Unrestricted, Unknown }

/**
 * Whether phone steps in a scheduled task can unlock by themselves when the screen is locked (the mechanism of #852: unlocking works if either the local or the remote switch for scheduled tasks is on,
 * the local switch taking precedence; when neither is on, phone steps wait for the user to unlock).
 */
internal enum class PlanUnlockReadiness {
    /** The switch is on; if a screen lock password is set, the credentials are saved too. */
    Ready,
    /** The switch is on, but a screen lock password is set and no credentials are saved: unlocking will fail when due and it falls back to waiting for the user to unlock. */
    NeedsCredential,
    /** Disabled after the last unlock failed; the user needs to check the credentials again. */
    Blocked,
    /** The system does not support entering credentials on the lock screen (below Android 13) and the phone has a screen lock password: it cannot run automatically while locked, and phone steps wait for the user to unlock. */
    Unsupported,
    /** Neither switch is on: phone steps wait for the user to unlock; reminder, web and sandbox steps are not affected. */
    Off,
}

/** The three conditions for plans to run on time with the screen off. Only reads the system and settings; changes nothing. */
internal data class ScreenOffReadiness(
    val exactAlarm: Boolean,
    val battery: PlanBatteryPolicy,
    val unlock: PlanUnlockReadiness,
)

/**
 * Judged by the branching the task actually takes at run time: with the local switch on it goes local, otherwise it checks the remote switch (see RunPhoneStage.assembleGate).
 * [credentialUnlock] is whether the system supports entering credentials on the lock screen (see CredentialUnlock); when unsupported and a screen lock password is set, no switch setting can unlock.
 */
internal fun unlockReadiness(config: DeviceAccessConfig, deviceSecure: Boolean, credentialUnlock: Boolean = true): PlanUnlockReadiness {
    if (deviceSecure && !credentialUnlock) return PlanUnlockReadiness.Unsupported
    if (!config.localEnabled && !config.enabled) return PlanUnlockReadiness.Off
    val blocked = if (config.localEnabled) config.localBlocked else config.blocked
    return when {
        blocked -> PlanUnlockReadiness.Blocked
        deviceSecure && config.kind == null -> PlanUnlockReadiness.NeedsCredential
        else -> PlanUnlockReadiness.Ready
    }
}
