// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.setup

import android.content.Context
import android.content.Intent
import com.wangzan101.mika.cap.phone.PhoneServices
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.core.device.shell.BuiltinShellFix
import com.wangzan101.mika.core.device.shell.BuiltinShellStatus
import com.wangzan101.mika.core.device.shell.PhoneSetupFlow
import com.wangzan101.mika.settings.MikaPause
import com.wangzan101.mika.ui.MainActivity

/** Result of automatic assistance: [Done] finished or nothing to do; [Stopped] the user paused, left Settings or accessibility dropped, so nothing was tapped; [Failed] halfway through, the place to tap wasn't found. */
internal enum class AssistOutcome { Done, Stopped, Failed }

/**
 * The user tapped automatic assistance once: open Developer options, USB debugging and the pairing window for the user; the confirmations the system pops up are still tapped by the user.
 * When it doesn't succeed midway ([AssistOutcome.Failed]) and is still in system Settings, bring Mika back to the foreground and the setup guide falls back to the manual steps.
 */
internal suspend fun runAssistedDeveloperSetup(
    phone: PhoneServices,
    source: Context,
    service: ScreenAccessibility,
    profile: DeveloperOptionsProfile,
): AssistOutcome {
    val outcome = assist(phone, source, service, profile)
    if (outcome == AssistOutcome.Failed && DeveloperOptionsNavigator.hasForegroundSettings(service)) {
        runCatching { service.startActivity(Intent(service, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
    return outcome
}

private suspend fun assist(
    phone: PhoneServices,
    source: Context,
    service: ScreenAccessibility,
    profile: DeveloperOptionsProfile,
): AssistOutcome {
    val app = service.applicationContext
    val resolver = app.contentResolver
    val pause = MikaPause.get(app)
    fun canContinue(from: Context) = !pause.paused() && ScreenAccessibility.instance.value === service &&
        (from !== service || DeveloperOptionsNavigator.hasForegroundSettings(service))

    var from = source
    if (!canContinue(from)) return AssistOutcome.Stopped
    val progress = PhoneSetupProgress(service)
    try {
        if (!runCatching { DeveloperSettings.developerOptions(resolver) }.getOrDefault(false)) {
            val entry = when (profile.start) {
                DeveloperOptionsStart.AboutPhone -> DeveloperSettings.aboutPhone().take(1)
                DeveloperOptionsStart.DeveloperOptions -> DeveloperSettings.developerOptionsPage().take(1)
            }
            if (!openSetupSettings(from, entry) || !DeveloperOptionsNavigator.enable(app, profile, progress::waitingForConfirmation)) return AssistOutcome.Failed
            from = service
        }

        fun needsPairing(): Boolean = when (val status = PhoneSetupFlow.effectiveStatus(phone.shellControl.status.value, phone.pairing.repairing.value)) {
            BuiltinShellStatus.NotPaired -> true
            is BuiltinShellStatus.Failed -> status.reason.duringPairing || status.fix == BuiltinShellFix.RePair
            else -> false
        }
        if (!needsPairing()) return AssistOutcome.Done
        if (!canContinue(from)) return AssistOutcome.Stopped
        if (!runCatching { DeveloperSettings.usbDebugging(resolver) }.getOrDefault(false)) {
            if (!openSetupSettings(from, DeveloperSettings.usbDebuggingPage()) ||
                !DeveloperOptionsNavigator.enableUsbDebugging(app, service, progress::waitingForConfirmation)
            ) return AssistOutcome.Failed
            from = service
        }
        if (!needsPairing()) return AssistOutcome.Done
        if (!canContinue(from)) return AssistOutcome.Stopped
        if (!openSetupSettings(from, DeveloperSettings.wirelessDebuggingPage())) return AssistOutcome.Failed
        phone.pairing.begin()
        return if (WirelessPairingNavigator.openPairing(app, profile.wirelessLayout, progress::waitingForConfirmation)) AssistOutcome.Done
            else AssistOutcome.Failed
    } finally {
        progress.close()
    }
}

private fun openSetupSettings(source: Context, intents: List<Intent>): Boolean = intents.any { intent ->
    val target = DeveloperOptionsNavigator.trustedSettingsIntent(source, intent) ?: return@any false
    if (source is ScreenAccessibility) target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { source.startActivity(target) }.isSuccess
}
