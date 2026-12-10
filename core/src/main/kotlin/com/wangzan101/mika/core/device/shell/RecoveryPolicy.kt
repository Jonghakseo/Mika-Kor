// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.device.shell

import kotlinx.coroutines.delay

/** The things looked at when deciding whether to restart the helper. */
data class RecoveryInputs(
    /** This phone has the pairing key stored. */
    val paired: Boolean,
    /** The system's Wireless debugging switch; null on phones where it can't be read. */
    val wirelessDebugging: Boolean?,
    val status: BuiltinShellStatus,
)

enum class StopReason {
    NotPaired,
    /** Wireless debugging is off: try again when it is turned on (triggered again by whoever watches the switch). */
    WirelessDebuggingOff,
    /** The kind of failure needs the user to act (pair again, connect to Wi-Fi); retrying won't help. */
    NeedsUser,
    OutOfAttempts,
}

sealed interface RecoveryDecision {
    data object Healthy : RecoveryDecision
    /** Reconnect once with the paired key after [delayMs]. */
    data class Try(val delayMs: Long) : RecoveryDecision
    /** Someone else is connecting: check again after [delayMs] instead of stacking another reconnect. */
    data class Wait(val delayMs: Long) : RecoveryDecision
    data class Stop(val reason: StopReason) : RecoveryDecision
}

data class RecoveryOutcome(val recovered: Boolean, val attempts: Int, val stoppedBecause: StopReason?)

/**
 * When the helper is gone: when to restart it, how long to wait in between, and how many times to try. Unplugging USB or an adbd restart takes down every process running with the shell identity,
 * so "how it went away" is not distinguished: as long as the pairing is still there, Wireless debugging has not been confirmed off and the failure does not need the user to act, reconnect with backoff.
 * Whether the network is trusted can't be read, so always try first and let the connection result speak for itself.
 */
object RecoveryPolicy {
    const val MAX_ATTEMPTS = 5
    const val BASE_DELAY_MS = 2_000L
    const val MAX_DELAY_MS = 30_000L

    /** The first try is immediate, then 2, 4, 8, 16 seconds... capped at 30 seconds. */
    fun backoffMs(attempt: Int): Long =
        if (attempt <= 0) 0L else (BASE_DELAY_MS shl (attempt - 1).coerceAtMost(20)).coerceAtMost(MAX_DELAY_MS)

    fun decide(inputs: RecoveryInputs, attempts: Int): RecoveryDecision {
        val s = inputs.status
        return when {
            s == BuiltinShellStatus.Running -> RecoveryDecision.Healthy
            s == BuiltinShellStatus.Paused -> RecoveryDecision.Stop(StopReason.NeedsUser)
            !inputs.paired || s == BuiltinShellStatus.NotPaired -> RecoveryDecision.Stop(StopReason.NotPaired)
            inputs.wirelessDebugging == false -> RecoveryDecision.Stop(StopReason.WirelessDebuggingOff)
            s is BuiltinShellStatus.Failed && needsUser(s.reason) -> RecoveryDecision.Stop(StopReason.NeedsUser)
            attempts >= MAX_ATTEMPTS -> RecoveryDecision.Stop(StopReason.OutOfAttempts)
            s == BuiltinShellStatus.Connecting -> RecoveryDecision.Wait(backoffMs(attempts).coerceAtLeast(BASE_DELAY_MS))
            else -> RecoveryDecision.Try(backoffMs(attempts))
        }
    }

    private fun needsUser(f: BuiltinShellFailure) = f.defaultFix != BuiltinShellFix.Retry

    /**
     * Keeps trying according to [decide] until recovered or until it should stop. [attempt] is one reconnect (in the real implementation `BuiltinShellControl.retry()`,
     * which does not throw; the result is written into the status); [inputs] is re-read every round.
     */
    suspend fun recover(
        inputs: suspend () -> RecoveryInputs,
        attempt: suspend () -> Unit,
        sleep: suspend (Long) -> Unit = { delay(it) },
    ): RecoveryOutcome {
        var attempts = 0
        while (true) {
            when (val d = decide(inputs(), attempts)) {
                RecoveryDecision.Healthy -> return RecoveryOutcome(recovered = true, attempts = attempts, stoppedBecause = null)
                is RecoveryDecision.Stop -> return RecoveryOutcome(recovered = false, attempts = attempts, stoppedBecause = d.reason)
                is RecoveryDecision.Wait -> { sleep(d.delayMs); attempts++ }
                is RecoveryDecision.Try -> { sleep(d.delayMs); attempt(); attempts++ }
            }
        }
    }
}

/** Whether "Restore after restart" should act at boot: looks at whether it is already in effect (on by default, and ones filled in later also count), not at whether the user has flipped the switch. */
object BootRestore {
    const val MIN_SDK = 31

    enum class Gate { Act, Skip, PermissionMissing }

    fun gate(sdkInt: Int, consent: RecoveryConsent, holdsPermission: Boolean): Gate = when {
        sdkInt < MIN_SDK || !consent.isApplied(RecoveryCapability.RestoreAfterReboot) -> Gate.Skip
        !holdsPermission -> Gate.PermissionMissing
        else -> Gate.Act
    }
}

/** The result of the last automatic restore at boot, shown truthfully on the settings page. */
enum class RestoreOutcome {
    Restored,
    /** This item was turned on, but the permission to modify system settings is gone. */
    PermissionMissing,
    /** Writing the Wireless debugging switch was refused by the system or had no effect: this phone does not support turning it on automatically at boot. */
    SettingUnavailable,
    /** The switch was turned on, but connecting failed (for example, not on a trusted Wi-Fi). */
    NotRecovered,
}
