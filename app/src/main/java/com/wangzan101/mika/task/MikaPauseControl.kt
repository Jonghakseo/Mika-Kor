// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.a11y.MikaAccessibilityService
import com.wangzan101.mika.cap.phone.PhoneServices
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.cap.phone.setup.DeveloperSettings
import com.wangzan101.mika.core.device.shell.BuiltinShellControl
import com.wangzan101.mika.core.device.shell.BuiltinShellStatus
import com.wangzan101.mika.core.device.shell.PermissionCommands
import com.wangzan101.mika.core.device.shell.RecoveryCapability
import com.wangzan101.mika.core.device.shell.RepairPhase
import com.wangzan101.mika.settings.AccessibilityState
import com.wangzan101.mika.settings.MikaPause
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * "Pause Mika": the user personally stops Mika entirely, until they personally resume it.
 *
 * Pausing does only these things, and the wording in the UI promises only these:
 * - writes a persistent pause marker ([MikaPause]); from then on the task service, schedules, channels, tasks from the computer, workflows and auto-repair all block new work based on it;
 * - stops running and queued tasks, and clears the persistent queue;
 * - stops the built-in helper and the pairing listener, and the watchdog no longer brings it back up;
 * - turns off Mika's accessibility service and Wireless debugging.
 * The pairing key, port cache and "paired" marker are never touched: pausing is not unpairing, and [BuiltinShellControl.unpair] must never be called here.
 *
 * Two things the app can't always do; whatever can't be done on resume must be listed as steps for the user:
 * - accessibility service: when the app has permission to modify system settings, or the helper reconnects, auto-repair ([com.wangzan101.mika.core.device.shell.AccessibilityRepair])
 *   turns it on; without either path (or if repair ran but it didn't connect), Android only lets the user turn it on in system settings. So after resuming, first wait for the repair side to reach a result
 *   ([awaitAccessibilityRepair]), then decide whether to list this step;
 * - the Wireless debugging switch can only be written with permission to modify system settings; if it can't be written, the user has to turn it on in Developer options.
 *
 * Writing the pause marker to disk ([MikaPause.set] persists synchronously) happens on the IO thread so the main thread isn't blocked; the other steps run on the main thread.
 *
 * Reworked from "Banking mode" in PR #804 (Vagif Novruzov).
 */
class MikaPauseControl private constructor(
    private val app: Context,
    private val pause: MikaPause,
    private val shell: BuiltinShellControl,
    private val canWriteSecureSettings: () -> Boolean,
) {
    companion object {
        private const val HANDOFF_MS = 1_500L
        /** Leaves enough margin for the worst case of the helper reconnecting (connecting) plus auto-repair; once past it, the steps are listed as they are. */
        private const val REPAIR_WAIT_MS = 60_000L

        fun create(context: Context): MikaPauseControl {
            val app = context.applicationContext
            return MikaPauseControl(app, MikaPause.get(app), PhoneServices.of(app).shellControl) {
                app.checkSelfPermission(PermissionCommands.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
            }
        }
    }

    /** The real state at this moment: accessibility, Wireless debugging and the helper are all read straight from the system, not from caches. */
    fun snapshot(): PauseState {
        val instanceRunning = ScreenAccessibility.instance.value != null
        val enabled = Settings.Secure.getString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            .orEmpty().split(':').mapNotNull { ComponentName.unflattenFromString(it.trim()) }
        val me = ComponentName(app, MikaAccessibilityService::class.java)
        val accessibility = when {
            instanceRunning -> AccessibilityState.On
            me in enabled -> AccessibilityState.EnabledNotRunning
            else -> AccessibilityState.Off
        }
        return PauseState(
            paused = pause.paused(),
            accessibility = accessibility,
            wirelessDebugging = DeveloperSettings.wirelessDebugging(app.contentResolver),
            helper = shell.status.value,
            helperPaired = shell.paired,
        )
    }

    /**
     * Pause: first write the marker to disk (if it can't be written, touch nothing and return null), then stop tasks, stop the helper, turn off accessibility, turn off Wireless debugging.
     * The marker goes first, so every async handoff point after that reads "paused" again, and an error midway still leaves it paused.
     * Call on the main thread ([ScreenAccessibility.disableSelf] is a method of the accessibility service); the disk write switches to the IO thread.
     * Once started it runs to completion (not cancelled when the UI goes away), so there is never a half state where the marker is written but later steps weren't done.
     */
    suspend fun pause(): PauseResult? = withContext(NonCancellable) { pauseNow() }

    private suspend fun pauseNow(): PauseResult? {
        val tasksRunning = (app as? MikaApp)?.taskState?.runs?.value?.isNotEmpty() ?: false
        if (!withContext(Dispatchers.IO) { pause.set(true) }) return null
        val before = snapshot()
        TaskService.pauseAll(app)
        (app as? MikaApp)?.workflows?.haltForPause()
        // Stop the helper and the pairing listener: from this moment the watchdog no longer restarts it; the pairing key and port cache are not touched.
        shell.pauseChanged()
        runCatching { PhoneServices.of(app).pairing.end() }
        // Accessibility: while the service is running it can turn itself off; when it is in the list but not running, only the user can turn it off in system settings.
        var a11yOff = before.accessibility == AccessibilityState.Off
        var a11yNeedsManual = false
        if (!a11yOff) {
            val instance = ScreenAccessibility.instance.value
            if (instance != null) {
                a11yOff = runCatching { instance.disableSelf() }.isSuccess
                a11yNeedsManual = !a11yOff
            } else {
                a11yNeedsManual = true
            }
        }
        // Wireless debugging: only turn off the switch, don't unpair; if it can't be written, tell the user to turn it off themselves in Developer options.
        var wirelessOff = !before.wirelessDebugging
        var wirelessNeedsManual = false
        if (!wirelessOff) {
            wirelessOff = canWriteSecureSettings() &&
                DeveloperSettings.turnOffWirelessDebugging(app.contentResolver) &&
                !DeveloperSettings.wirelessDebugging(app.contentResolver)
            wirelessNeedsManual = !wirelessOff
        }
        return PauseResult(
            tasksStopped = tasksRunning,
            accessibilityOff = a11yOff,
            accessibilityNeedsManual = a11yNeedsManual,
            wirelessOff = wirelessOff,
            wirelessNeedsManual = wirelessNeedsManual,
            helperPaused = shell.status.value == BuiltinShellStatus.Paused,
        )
    }

    /**
     * Resume: first clear the marker (if it can't be written, return null and stay paused); when paired, turn on Wireless debugging (if it can be written), then let the helper reconnect over the paired connection.
     * Schedules reschedule their alarms once (windows that came due during the pause are recorded as skipped as usual and advanced to the next time); no catch-up runs.
     * Schedules skipped and messages and tasks turned away during the pause are not run late. Re-pairing is needed only if the pairing was lost; normally that step is never taken.
     * On return, accessibility may still be in auto-repair: if the steps should wait for its result, call [awaitAccessibilityRepair] next.
     * Call on the main thread; the disk write, switch write and alarm scheduling switch to the IO thread. Like [pause], once started it runs to completion.
     */
    suspend fun resume(): ResumeResult? = withContext(NonCancellable) { resumeNow() }

    private suspend fun resumeNow(): ResumeResult? {
        if (!withContext(Dispatchers.IO) { pause.set(false) }) return null
        val before = snapshot()
        if (!before.wirelessDebugging && before.helperPaired && canWriteSecureSettings()) {
            withContext(Dispatchers.IO) { DeveloperSettings.turnOnWirelessDebugging(app.contentResolver) }
        }
        shell.pauseChanged()
        withContext(Dispatchers.IO) { runCatching { TriggerRuntime.rearm(app) } }
        // Read the system again: the system may revert the switch write on a Wi-Fi network where it isn't allowed, so the measured state is what counts.
        return ResumeResult(planResumeSteps(snapshot()))
    }

    /** Whether auto-repair can turn on accessibility for the user right now: the user hasn't turned off "Turn on accessibility for me", and the app can write system settings directly or the helper is paired and running. */
    private fun accessibilityRepairPossible(): Boolean {
        val phone = PhoneServices.of(app)
        if (!phone.recoverySettings.consent.value.wants(RecoveryCapability.Accessibility)) return false
        return canWriteSecureSettings() || shell.paired || shell.status.value == BuiltinShellStatus.Running
    }

    /**
     * After resuming, wait for accessibility auto-repair to reach a result: the service connects, or the repair side stops (gives up, has no path to repair, the helper didn't connect), for at most [REPAIR_WAIT_MS].
     * Returns immediately when there is no path to repair. Right after the pause marker is cleared, the repair side takes a moment to pick it up, so [HANDOFF_MS] is left for it first.
     */
    suspend fun awaitAccessibilityRepair() {
        if (ScreenAccessibility.instance.value != null || !accessibilityRepairPossible()) return
        val repair = PhoneServices.of(app).recovery.accessibilityRepair
        val handedOff = flow { emit(false); delay(HANDOFF_MS); emit(true) }
        withTimeoutOrNull(REPAIR_WAIT_MS) {
            combine(ScreenAccessibility.instance, shell.status, repair.phase, handedOff) { service, helper, phase, waited ->
                service != null || (waited && phase == RepairPhase.Idle && helper != BuiltinShellStatus.Connecting)
            }.first { it }
        }
    }

}

/** The real state relevant to pausing. */
data class PauseState(
    val paused: Boolean,
    val accessibility: AccessibilityState,
    val wirelessDebugging: Boolean,
    val helper: BuiltinShellStatus,
    val helperPaired: Boolean,
)

/** After one pause has finished: what was turned off, and what the user still has to do personally. */
data class PauseResult(
    val tasksStopped: Boolean,
    val accessibilityOff: Boolean,
    val accessibilityNeedsManual: Boolean,
    val wirelessOff: Boolean,
    val wirelessNeedsManual: Boolean,
    val helperPaused: Boolean,
) {
    /** Everything promised to be turned off was turned off. */
    val complete: Boolean get() = accessibilityOff && wirelessOff && helperPaused
}

/** After one resume has finished: which steps the user still has to do personally. */
data class ResumeResult(val steps: List<ResumeStep>)

/** Steps on resume that the app can't do itself and the user must do personally. */
enum class ResumeStep {
    /** Turn on Mika's accessibility service in system settings: needed only when auto-repair has no path or repair ran but it didn't connect. */
    OpenAccessibilitySettings,
    /** Turn on Wireless debugging in Developer options: needed only when the app can't write the switch. */
    OpenWirelessDebuggingPage,
    /** The pairing was lost: go through the pairing flow again. Doesn't come up normally. */
    RePairHelper,
}

/** Pure function: from the real state after resuming, works out which steps the user still has to do personally. Wireless debugging is required to be on only when the helper relies on its pairing connection; a helper started via Shizuku or root doesn't mention pairing. */
fun planResumeSteps(state: PauseState): List<ResumeStep> = buildList {
    if (state.accessibility != AccessibilityState.On) add(ResumeStep.OpenAccessibilitySettings)
    if (state.helperPaired && !state.wirelessDebugging) add(ResumeStep.OpenWirelessDebuggingPage)
    if (state.helper == BuiltinShellStatus.NotPaired) add(ResumeStep.RePairHelper)
}
