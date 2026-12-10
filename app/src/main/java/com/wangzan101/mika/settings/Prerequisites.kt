// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings

import com.wangzan101.mika.core.device.shell.BuiltinShellStatus
import com.wangzan101.mika.core.device.shell.HelperRestart
import com.wangzan101.mika.core.device.shell.PairingChannelHealth
import com.wangzan101.mika.core.device.shell.ShellTransport
import com.wangzan101.mika.core.device.shell.ShizukuPlatformState

enum class AccessibilityState {
    Off,
    /** On in system settings, but the service is not running (common after the app was force-stopped); it needs to be turned off and on again. */
    EnabledNotRunning,
    On,
}

data class SystemStatus(
    val sdkInt: Int,
    /** State of the built-in helper. */
    val builtinShell: BuiltinShellStatus,
    val accessibility: AccessibilityState,
    val notificationsAllowed: Boolean,
    /** The "Needs you" notification channel was lowered below high importance by the user or the system (does not pop up, may not sound). */
    val attentionLowered: Boolean = false,
    /** Same for the "Task results" notification channel. */
    val resultLowered: Boolean = false,
    /** The "Pairing" notification channel: the pairing code is entered here; the setup guide must say so when it is turned off or set not to pop up. */
    val pairingChannel: PairingChannelHealth = PairingChannelHealth.Ready,
    /** Current importance of the three task notification channels; null means the channel is not created yet. The notifications page shows these. */
    val attentionImportance: Int? = null,
    val resultImportance: Int? = null,
    val progressImportance: Int? = null,
    /** System "Developer options" is on. */
    val developerOptions: Boolean = false,
    /** System "Wireless debugging" is on. */
    val wirelessDebugging: Boolean = false,
    /** The system has no "Wireless debugging" item at all (the feature is not included): the setup guide then offers "Start from a computer instead". */
    val wirelessDebuggingMissing: Boolean = false,
    /** The system cannot open the "Developer options" page: when this holds together with [wirelessDebuggingMissing], phone control cannot be set up in this environment. */
    val developerSettingsMissing: Boolean = false,
    /** System "USB debugging" is on: while it is on, the helper keeps running even when Wi-Fi disconnects. */
    val usbDebugging: Boolean = true,
    /** The user turned on "Start the phone helper with root" and it works right now: the watchdog starts the helper via su (no need for Wi-Fi or Wireless debugging). */
    val rootStart: Boolean = false,
    /** The system may block turning on the accessibility service (from Android 13, apps not installed from an app store must first allow restricted settings). */
    val restrictedSettings: Boolean = false,
    /** How the helper comes back after it stops: when it was only ever started with the USB start command, nowhere points to Wireless debugging; it says plainly that the command must be run again. */
    val helperRestart: HelperRestart = HelperRestart.None,
    /** The user has not unlocked once since boot ([android.os.UserManager.isUserUnlocked] is false): the accessibility service cannot bind at this point anyway. */
    val userLocked: Boolean = false,
    /** The currently selected helper start channel. */
    val shellTransport: ShellTransport = ShellTransport.Auto,
    /** Install, running and permission state of Shizuku. */
    val shizuku: ShizukuPlatformState = ShizukuPlatformState.Unavailable,
    /** Whether Wireless debugging is paired; null means follow [builtinShell]. */
    val wirelessPaired: Boolean? = null,
    /** Whether the helper is currently started via Shizuku first. */
    val shizukuStart: Boolean = false,
)

fun SystemStatus.notificationOverview() = NotificationOverview.of(
    notificationsAllowed, attentionImportance, resultImportance, progressImportance,
)

sealed interface Problem {
    /** Below Android 12, Mika's phone control is not enabled. */
    data object SystemTooOld : Problem
    /** The built-in helper is not running (not set up, Wireless debugging off, connecting, error). */
    data class PhoneHelper(val status: BuiltinShellStatus) : Problem
    /** When [userLocked] is true, it is not running because the phone has not been unlocked since boot; when [restrictedSettings] is true, the system may block binding. */
    data class Accessibility(val state: AccessibilityState, val userLocked: Boolean = false, val restrictedSettings: Boolean = false) : Problem
    data object NoModel : Problem
    /** Does not block tasks; only progress and "Needs you" reminders can't be seen. */
    data object NotificationsOff : Problem
    /** Notifications for "Needs you" (takeover, questions, confirmations) or "Task results" were lowered, do not pop up and may go unseen; [attention] and [result] say which. */
    data class AttentionLowered(val attention: Boolean, val result: Boolean) : Problem
    /** Does not block tasks: on Android 12 and 13 the virtual display has no focus of its own, so background operation may briefly take input focus from the main screen. */
    data object FocusMayLeak : Problem
}

/** Checks before starting a task; the UI shows hints from them and task entry points block on them. */
object Prerequisites {
    /** Minimum version for operating phone apps; chat, web pages and the sandbox do not need this capability. */
    const val MIN_SDK = 31
    /** From Android 14 the virtual display can have its own focus and no longer affects the main screen. */
    const val OWN_FOCUS_SDK = 34
    private fun isWarning(p: Problem) = p == Problem.NotificationsOff || p == Problem.FocusMayLeak || p is Problem.AttentionLowered

    data class Check(val problems: List<Problem>) {
        /** Problems that block tasks. The system version for phone control, the built-in helper and the accessibility service are only needed when operating phone apps. */
        val blockers: List<Problem> get() = problems.filter { !isWarning(it) && !phoneOnly(it) }
        val canStartTask: Boolean get() = blockers.isEmpty()
        /** Can operate phone apps. */
        val phoneReady: Boolean get() = problems.none(::phoneOnly)
    }

    private fun phoneOnly(p: Problem) = p is Problem.SystemTooOld || p is Problem.PhoneHelper || p is Problem.Accessibility

    fun check(status: SystemStatus, hasMainModel: Boolean): Check = Check(
        buildList {
            if (status.sdkInt < MIN_SDK) add(Problem.SystemTooOld)
            // Below Android 12 phone features are unavailable, already explained by SystemTooOld
            if (status.sdkInt >= MIN_SDK && status.builtinShell != BuiltinShellStatus.Running) {
                add(Problem.PhoneHelper(status.builtinShell))
            }
            if (status.sdkInt >= MIN_SDK && status.accessibility != AccessibilityState.On) {
                add(Problem.Accessibility(status.accessibility, status.userLocked, status.restrictedSettings))
            }
            if (!hasMainModel) add(Problem.NoModel)
            if (!status.notificationsAllowed) add(Problem.NotificationsOff)
            else if (status.attentionLowered || status.resultLowered) add(Problem.AttentionLowered(status.attentionLowered, status.resultLowered))
            if (status.sdkInt in MIN_SDK until OWN_FOCUS_SDK) add(Problem.FocusMayLeak)
        },
    )
}
