// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.device.shell

/** The six steps of the guide, in the usual order; when Mika can tap through settings for the user, accessibility moves to the front, see [SetupInputs.accessibilityFirst]. */
enum class SetupStep { DeveloperOptions, UsbDebugging, Accessibility, WirelessDebugging, PairingCode, Connect }

/** [Skipped]: the user skipped this step (only accessibility can be skipped). */
enum class StepMark { Done, Current, Todo, Failed, Skipped }

enum class SetupPhase {
    /** Waiting for the user to do a step. */
    Guide,
    /** Pairing, connecting, starting: show progress. */
    Working,
    Success,
    /** Error: [SetupView.failure] gives the cause and the fix, [SetupView.suspect] points to the step most likely to need redoing. */
    Failed,
    /** There is no way to start the helper in this environment (see [PhoneSetupFlow.unavailable]): say so up front, and don't offer steps that lead nowhere. */
    Unavailable,
}

/** State of the pairing notification channel: [Off] means it is turned off and notifications can't be sent; [Lowered] means the user set it not to pop up at the top of the screen, but the code can still be entered by pulling down the notification shade. */
enum class PairingChannelHealth { Ready, Lowered, Off }

/** The pairing code is entered in a notification; what isn't ready on the notification side. */
enum class PairingNotifyIssue {
    /** Mika isn't allowed to post notifications (the permission or the app-wide notification switch). */
    NotificationsOff,
    /** The "Pairing" notification category is turned off. */
    ChannelOff,
    /** The "Pairing" notification won't pop up: doesn't block, only a reminder. */
    NotHeadsUp,
}

/**
 * Inputs of the guide page: switches read from system settings, the user's own confirmations and the helper's state.
 * The switches read are only used to tick steps automatically and give hints, never to block hard: some phones can't read them or read them wrong, and when the user taps "It's on, next" ([confirmed]) it moves on.
 * [wirelessDebugging] null means this phone can't read that switch (it doesn't write the setting the stock way): don't block, treat it as on and move on.
 * [confirmed] are the steps the user says are done; [revisit] is an earlier step the user tapped in the checklist to go back and redo.
 * [repair] means the user tapped "Pair again" on the settings page: even if already running, go back to the pairing step until the new pairing starts.
 * While [usbDebugging] is on, the helper doesn't stop even after Wi-Fi disconnects or the system turns Wireless debugging off.
 * [accessibility] means Mika's accessibility service is running: during pairing it reads the pairing code; the user can skip it ([accessibilitySkipped]) and fall back to entering the code in the notification.
 * [accessibilityFirst]: on this phone Mika can tap through system settings for the user (turning on Developer options, opening the pairing window), so accessibility moves to the first step;
 * otherwise the order stays as before, Developer options, USB debugging, accessibility, and skipping accessibility is recommended.
 * [accessibilityConfirmationPending] only matters with [accessibilityFirst]: after accessibility is on the user still has to come back to Mika and confirm, and then Mika carries on tapping.
 * [restrictedSettings] means the system may block turning on accessibility (an app not installed from an app store has to allow restricted settings in App info first).
 * [notificationsAllowed] and [pairingChannel] decide whether the pairing code can be entered in the notification.
 * The next three decide whether to offer "Start from a computer instead" (see [SetupView.usbFallback]):
 * [wirelessMissing] means the system has no Wireless debugging entry at all (stock Android always writes this setting at boot, so if it can't be read the system doesn't ship the feature);
 * [stalledMs] is how long there has been no progress at Wireless debugging, pairing (pairing window not found yet) or automatic connection (see [PhoneSetupFlow.stallPoint]);
 * [usbAsked] means the user tapped "Can't find Wireless debugging?", or the card has already appeared (once shown it isn't taken back, so it doesn't come and go).
 * [restart] is how the helper gets back up after it stops (see [HelperRestart]): if it was only ever started with the USB start command, the Wireless debugging and pairing steps are marked skipped,
 * and when the helper stops the guide stays at the connect step, says it stopped and gives the command, instead of going back to the Wireless debugging step.
 * [developerSettingsMissing] means the system can't open the Developer options page (no page handles the Intent that jumps there): together with [wirelessMissing],
 * the user can turn on neither USB debugging nor Wireless debugging, see [PhoneSetupFlow.unavailable].
 */
data class SetupInputs(
    val developerOptions: Boolean,
    val wirelessDebugging: Boolean?,
    val status: BuiltinShellStatus,
    val discovery: PairingDiscovery = PairingDiscovery.Idle,
    val notificationsAllowed: Boolean = true,
    val pairingChannel: PairingChannelHealth = PairingChannelHealth.Ready,
    val repair: Boolean = false,
    val usbDebugging: Boolean = true,
    val accessibility: Boolean = true,
    val accessibilitySkipped: Boolean = false,
    val restrictedSettings: Boolean = false,
    val confirmed: Set<SetupStep> = emptySet(),
    val revisit: SetupStep? = null,
    val wirelessMissing: Boolean = false,
    val stalledMs: Long = 0L,
    val usbAsked: Boolean = false,
    val restart: HelperRestart = HelperRestart.None,
    val developerSettingsMissing: Boolean = false,
    val accessibilityFirst: Boolean = false,
    val accessibilityConfirmationPending: Boolean = false,
)

/** The most likely cause when pairing or connecting failed: the [step] step reads as off; [unreadable] true means this phone can't read it at all. */
data class SetupSuspect(val step: SetupStep, val unreadable: Boolean)

data class SetupView(
    val phase: SetupPhase,
    val marks: Map<SetupStep, StepMark>,
    /** The step to do now (in Guide and Failed); null in Working/Success. */
    val current: SetupStep?,
    val failure: BuiltinShellStatus.Failed? = null,
    /** The pairing window has been found: tell the user to enter the code in the notification. */
    val portFound: Boolean = false,
    /** Notification-side problem while at the pairing step; when [needsNotifications] is true it must be fixed before the code can be entered in the notification. */
    val notifyIssue: PairingNotifyIssue? = null,
    /** Accessibility is on at the pairing step: Mika reads the pairing code itself, no need to enter it in the notification. */
    val autoRead: Boolean = false,
    /** At the accessibility step, offer the "Allow restricted settings in App info" entry point. */
    val showAppInfo: Boolean = false,
    /** On failure, the earlier step most likely to need redoing; the UI shows a button to go back to it. */
    val suspect: SetupSuspect? = null,
    /** The current step is one the user tapped back to redo: the UI offers "Back to where I was". */
    val revisiting: Boolean = false,
    /** Offer the "Start from a computer instead" card at the current step: Wireless debugging probably can't be used, or it is stuck. Not offered when things go normally. */
    val usbFallback: Boolean = false,
    /** How the helper gets back up after it stops (taken from [SetupInputs.restart]): the success page's reminder and the wording of the "Start from a computer instead" card depend on it. */
    val restart: HelperRestart = HelperRestart.None,
    val canConfirmAccessibility: Boolean = false,
    /** Order of the steps in the checklist, see [PhoneSetupFlow.order]. */
    val order: List<SetupStep> = SetupStep.entries,
) {
    /** Notifications can't be sent (not allowed, or the "Pairing" notification is turned off): the pairing code is entered in the notification, so fix this first. */
    val needsNotifications: Boolean
        get() = notifyIssue == PairingNotifyIssue.NotificationsOff || notifyIssue == PairingNotifyIssue.ChannelOff
}

/**
 * State machine of the guide page: recomputed on every input change (system settings switches, user confirmations, helper state, progress of finding the pairing window), with no intermediate state stored.
 * Success depends only on the helper: once connected it counts as set up, whatever was read earlier. Earlier steps read as done are ticked automatically; a step read as not done and not confirmed by the user is where it stops,
 * but the user can always tap "It's on, next" to move on, so no step can get stuck for good.
 * When a switch reads as turned off and was never confirmed, go back to that step whatever the helper did before.
 */
object PhoneSetupFlow {
    /** Failure kinds during pairing or connecting that can come from an earlier switch not being on (a wrong pairing code means the pairing window is open, so it doesn't count). */
    private val SWITCH_RELATED = setOf(BuiltinShellFailure.PairingWindowClosed, BuiltinShellFailure.ConnectFailed, BuiltinShellFailure.Unknown)

    /** Steps the user can tap back to redo: the automatic connect step has nothing for the user to do. */
    val REVISITABLE: Set<SetupStep> = SetupStep.entries.toSet() - SetupStep.Connect

    /** Steps with "It's on, next": they read system switches (accessibility has its own skip). */
    val CONFIRMABLE: Set<SetupStep> = setOf(SetupStep.DeveloperOptions, SetupStep.UsbDebugging, SetupStep.WirelessDebugging)

    /** After this long without progress at [stallPoint], offer "Start from a computer instead". */
    const val STALL_MS = 45_000L

    /** These failures mean the Wireless debugging path doesn't work, so offer "Start from a computer instead": pairing window not found, can't connect, the computer-started helper stopped. */
    private val USB_FAILURES = setOf(BuiltinShellFailure.PairingWindowClosed, BuiltinShellFailure.ConnectFailed, BuiltinShellFailure.UsbHelperStopped)

    fun view(i: SetupInputs): SetupView {
        if (unavailable(i)) return SetupView(SetupPhase.Unavailable, SetupStep.entries.associateWith { StepMark.Todo }, null, restart = i.restart, order = order(i))
        return steps(i).let { it.copy(usbFallback = usbFallback(it, i), restart = i.restart, order = order(i)) }
    }

    /** Order of the checklist: with [SetupInputs.accessibilityFirst] accessibility comes first, the rest as before. */
    fun order(i: SetupInputs): List<SetupStep> =
        if (i.accessibilityFirst) listOf(SetupStep.Accessibility) + (SetupStep.entries - SetupStep.Accessibility) else SetupStep.entries

    private fun rank(step: SetupStep, i: SetupInputs): Int = order(i).indexOf(step)

    /**
     * Whether phone control can be set up in this environment: if the system can't open the Developer options page and has no Wireless debugging entry, there is no way to start the helper
     * (USB debugging and Wireless debugging are both in Developer options, and starting from a computer also needs USB debugging). If the helper is already running, starting up, or has been up before,
     * there is another way, so it doesn't count.
     */
    fun unavailable(developerSettingsMissing: Boolean, wirelessMissing: Boolean, status: BuiltinShellStatus, restart: HelperRestart): Boolean =
        developerSettingsMissing && wirelessMissing && restart == HelperRestart.None &&
            status != BuiltinShellStatus.Running && status != BuiltinShellStatus.Connecting

    fun unavailable(i: SetupInputs): Boolean =
        unavailable(i.developerSettingsMissing, i.wirelessMissing, i.status, i.restart)

    /**
     * Where the stall timer counts: at the Wireless debugging step, at the pairing step with no pairing window found yet (the system never offers a pairing service), or during automatic connection.
     * The earlier steps have the user find things in system settings themselves, so any time spent there is normal and doesn't count; moving to another place restarts the count.
     */
    fun stallPoint(v: SetupView): SetupStep? = when {
        v.phase == SetupPhase.Working -> SetupStep.Connect
        v.phase != SetupPhase.Guide -> null
        v.current == SetupStep.WirelessDebugging -> SetupStep.WirelessDebugging
        v.current == SetupStep.PairingCode && !v.portFound -> SetupStep.PairingCode
        else -> null
    }

    /**
     * Whether to offer "Start from a computer instead": no Wireless debugging in the system, or the user says they can't find it, both only from the Wireless debugging step on (starting from a computer also needs the first two steps done);
     * a pairing or connection failure of the kinds above, or the user says it is on but the helper reads it as off; or stopped at [stallPoint] for more than [STALL_MS]. Not offered otherwise.
     */
    private fun usbFallback(v: SetupView, i: SetupInputs): Boolean {
        if (v.phase == SetupPhase.Success) return false
        val reachedWireless = v.phase == SetupPhase.Working || (v.current != null && v.current >= SetupStep.WirelessDebugging)
        return (reachedWireless && (i.wirelessMissing || i.usbAsked)) ||
            v.failure?.reason in USB_FAILURES ||
            (v.phase == SetupPhase.Failed && v.suspect?.step == SetupStep.WirelessDebugging) ||
            (stallPoint(v) != null && i.stalledMs >= STALL_MS)
    }

    private fun steps(i: SetupInputs): SetupView {
        val status = effectiveStatus(i.status, i.repair)
        if (status == BuiltinShellStatus.Running) return SetupView(SetupPhase.Success, marks(SetupStep.entries.size, i), null)
        val natural = natural(i, status)
        // While connecting, progress wins; if an earlier step reads as turned off, go back to that step first
        val back = i.revisit?.takeIf { it in REVISITABLE && status != BuiltinShellStatus.Connecting } ?: return natural
        val earlier = natural.phase == SetupPhase.Guide && natural.current != null && rank(natural.current, i) < rank(back, i)
        if (earlier) return natural
        // Other steps keep their tick or failed mark, and the step it was stopped at goes back to to-do first
        val marks = natural.marks.mapValues { (_, m) -> if (m == StepMark.Current) StepMark.Todo else m } + (back to StepMark.Current)
        return guide(back, i).copy(marks = marks, revisiting = true)
    }

    /**
     * How it looks without going back to redo a step. While connecting (including a helper changing hands, or just started and waiting for the handoff) progress wins, and reading Wireless debugging as off doesn't send it back to that step:
     * neither a computer-started helper nor the case where Wireless debugging can be turned on for the user needs the user to turn it on. When a helper started by the USB start command stops, likewise don't point to Wireless debugging.
     */
    private fun natural(i: SetupInputs, status: BuiltinShellStatus): SetupView {
        if (i.accessibilityFirst && (i.accessibilityConfirmationPending || blocks(SetupStep.Accessibility, i))) return guide(SetupStep.Accessibility, i)
        if (blocks(SetupStep.DeveloperOptions, i)) return guide(SetupStep.DeveloperOptions, i)
        if (blocks(SetupStep.UsbDebugging, i)) return guide(SetupStep.UsbDebugging, i)
        if (blocks(SetupStep.Accessibility, i)) return guide(SetupStep.Accessibility, i)
        if (status == BuiltinShellStatus.Connecting) return working(i)
        if (status is BuiltinShellStatus.Failed && status.reason == BuiltinShellFailure.UsbHelperStopped) {
            return SetupView(
                SetupPhase.Failed, marks(rank(SetupStep.Connect, i), i, current = SetupStep.Connect, mark = StepMark.Failed), SetupStep.Connect,
                failure = status,
            )
        }
        // When the switch can't be read, go by what the helper says; once the user has confirmed, don't block
        val wirelessConfirmed = SetupStep.WirelessDebugging in i.confirmed
        val wirelessOff = !wirelessConfirmed &&
            (i.wirelessDebugging == false || (i.wirelessDebugging == null && status == BuiltinShellStatus.WirelessDebuggingOff))
        if (wirelessOff) return guide(SetupStep.WirelessDebugging, i)
        // The user says it is on but the helper reads it as off and won't connect: don't spin forever, point out which step and give a button to go back
        if (status == BuiltinShellStatus.WirelessDebuggingOff && wirelessConfirmed && i.wirelessDebugging != true) {
            return SetupView(
                SetupPhase.Failed, marks(rank(SetupStep.Connect, i), i, current = SetupStep.Connect, mark = StepMark.Failed), SetupStep.Connect,
                suspect = SetupSuspect(SetupStep.WirelessDebugging, unreadable = i.wirelessDebugging == null),
            )
        }
        return when (status) {
            BuiltinShellStatus.Running -> error("handled above")
            BuiltinShellStatus.Connecting -> error("handled above")
            // Paired and Wireless debugging is on but the state hasn't caught up: the implementation will connect automatically any moment, so show "Connecting" first
            BuiltinShellStatus.WirelessDebuggingOff -> working(i)
            BuiltinShellStatus.NotPaired -> guide(SetupStep.PairingCode, i)
            // The user has paused Mika: it isn't a setup problem. Stay at the "Connect" step: resuming means reconnecting here.
            BuiltinShellStatus.Paused -> guide(SetupStep.Connect, i)
            is BuiltinShellStatus.Failed -> {
                val step = if (status.reason.duringPairing || status.fix == BuiltinShellFix.RePair) SetupStep.PairingCode else SetupStep.Connect
                SetupView(
                    SetupPhase.Failed, marks(rank(step, i), i, current = step, mark = StepMark.Failed), step, failure = status,
                    portFound = step == SetupStep.PairingCode && i.discovery is PairingDiscovery.Found,
                    notifyIssue = notifyIssue(step, i),
                    autoRead = step == SetupStep.PairingCode && i.accessibility,
                    suspect = if (status.reason in SWITCH_RELATED) suspect(i) else null,
                )
            }
        }
    }

    private fun working(i: SetupInputs) = SetupView(SetupPhase.Working, marks(rank(SetupStep.Connect, i), i, current = SetupStep.Connect), null)

    /** This step reads as not done and the user hasn't confirmed it (accessibility can also be skipped): stop at this step. */
    private fun blocks(step: SetupStep, i: SetupInputs): Boolean =
        detected(step, i) == false && step !in i.confirmed && !(step == SetupStep.Accessibility && i.accessibilitySkipped)

    /** Whether this step is done, as read from system settings; null when it can't be read or the step isn't a switch. */
    fun detected(step: SetupStep, i: SetupInputs): Boolean? = when (step) {
        SetupStep.DeveloperOptions -> i.developerOptions
        SetupStep.UsbDebugging -> i.usbDebugging
        SetupStep.Accessibility -> i.accessibility
        SetupStep.WirelessDebugging -> i.wirelessDebugging
        SetupStep.PairingCode, SetupStep.Connect -> null
    }

    /** Pairing and connecting depend on Developer options and Wireless debugging: find, in order, the first one that reads as off (only reached when the user has confirmed) or can't be read. */
    private fun suspect(i: SetupInputs): SetupSuspect? = when {
        !i.developerOptions -> SetupSuspect(SetupStep.DeveloperOptions, unreadable = false)
        i.wirelessDebugging != true -> SetupSuspect(SetupStep.WirelessDebugging, unreadable = i.wirelessDebugging == null)
        else -> null
    }

    private fun guide(step: SetupStep, i: SetupInputs) = SetupView(
        SetupPhase.Guide, marks(rank(step, i), i, current = step), step,
        portFound = step == SetupStep.PairingCode && i.discovery is PairingDiscovery.Found,
        notifyIssue = notifyIssue(step, i),
        autoRead = step == SetupStep.PairingCode && i.accessibility,
        showAppInfo = step == SetupStep.Accessibility && i.restrictedSettings,
        canConfirmAccessibility = step == SetupStep.Accessibility && i.accessibilityFirst && i.accessibilityConfirmationPending && i.accessibility,
    )

    private fun notifyIssue(step: SetupStep, i: SetupInputs): PairingNotifyIssue? = when {
        step != SetupStep.PairingCode -> null
        !i.notificationsAllowed -> PairingNotifyIssue.NotificationsOff
        i.pairingChannel == PairingChannelHealth.Off -> PairingNotifyIssue.ChannelOff
        i.pairingChannel == PairingChannelHealth.Lowered -> PairingNotifyIssue.NotHeadsUp
        else -> null
    }

    /** The two steps not taken when the helper was only ever started with the USB start command. */
    private val WIRELESS_STEPS = setOf(SetupStep.WirelessDebugging, SetupStep.PairingCode)

    /** The first [done] steps are done (a skipped accessibility step, and the Wireless debugging and pairing steps not taken with a USB start, are marked skipped), the [current] step gets [mark], the rest are to-do. */
    private fun marks(done: Int, i: SetupInputs, current: SetupStep? = null, mark: StepMark = StepMark.Current): Map<SetupStep, StepMark> =
        SetupStep.entries.associateWith { s ->
            val before = rank(s, i) < done
            when {
                before && s == SetupStep.Accessibility && !i.accessibility && s !in i.confirmed -> StepMark.Skipped
                before && s in WIRELESS_STEPS && (i.restart == HelperRestart.UsbCommand || i.restart == HelperRestart.LocalPort) -> StepMark.Skipped
                before -> StepMark.Done
                s == current -> mark
                else -> StepMark.Todo
            }
        }

    /** On "Pair again", until pairing starts ([BuiltinShellStatus.Connecting]) treat it as not paired whether or not the helper is running. */
    fun effectiveStatus(status: BuiltinShellStatus, repair: Boolean): BuiltinShellStatus =
        if (repair && status !is BuiltinShellStatus.Connecting) BuiltinShellStatus.NotPaired else status
}
