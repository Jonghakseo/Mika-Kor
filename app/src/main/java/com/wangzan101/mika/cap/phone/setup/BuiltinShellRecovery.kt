// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.setup

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.NonCancellable
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Build
import android.os.UserManager
import android.provider.Settings
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.core.device.shell.A11yLossRecord
import com.wangzan101.mika.core.device.shell.A11yObservation
import com.wangzan101.mika.core.device.shell.A11yStartCheck
import com.wangzan101.mika.core.device.shell.AccessibilityList
import com.wangzan101.mika.core.device.shell.AccessibilityRepair
import com.wangzan101.mika.core.device.shell.BootRestore
import com.wangzan101.mika.core.device.shell.BuiltinShellControl
import com.wangzan101.mika.core.device.shell.BuiltinShellStatus
import com.wangzan101.mika.core.device.shell.PermissionCommands
import com.wangzan101.mika.core.device.shell.PermissionResult
import com.wangzan101.mika.core.device.shell.RecoveryCapability
import com.wangzan101.mika.core.device.shell.RecoveryInputs
import com.wangzan101.mika.core.device.shell.RecoveryPermissions
import com.wangzan101.mika.core.device.shell.RecoveryPolicy
import com.wangzan101.mika.core.device.shell.RestoreOutcome
import com.wangzan101.mika.core.device.shell.ShellCommandRunner
import com.wangzan101.mika.core.device.shell.ShellTransport
import com.wangzan101.mika.settings.MikaPause
import com.wangzan101.mika.settings.FeatureFlags
import com.wangzan101.mika.settings.RecoverySettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Automatic recovery of the built-in helper and those capabilities. Shell commands run through [runner] (via the helper or a paired connection; not provided when neither exists);
 * capabilities and boot results are recorded in [settings]; [control] is the built-in helper itself. [com.wangzan101.mika.cap.phone.PhoneServices] builds one instance,
 * and [start] begins watching the connection when the app starts.
 */
class BuiltinShellRecovery(
    context: Context,
    private val runner: ShellCommandRunner,
    private val settings: RecoverySettings,
    private val control: BuiltinShellControl,
) {
    private val app = context.applicationContext

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var started = false

    val permissions: RecoveryPermissions by lazy {
        // When the helper is running (however it was started) or has been paired, commands have a way through
        RecoveryPermissions({ runner.takeIf { control.status.value == BuiltinShellStatus.Running || control.paired } }, settings, app.packageName,
            paused = MikaPause.get(app)::paused)
    }

    /**
     * Automatically turn on the accessibility service when it isn't running; the result ([AccessibilityRepair.last]) gives the settings page a line to show.
     * When the app itself holds the permission to modify system settings (granted by "Restore after restart"), write directly without waiting for the helper; only otherwise go through the helper.
     */
    val accessibilityRepair = AccessibilityRepair(
        restart = { gap -> if (canWriteSecure()) restartDirectly(gap) else permissions.restartAccessibility(gap) },
        consent = { settings.consent.value },
        direct = ::canWriteSecure,
        allowed = { !FeatureFlags.get(app).quitRequested() },
        paused = MikaPause.get(app)::paused,
    )

    private fun canWriteSecure() =
        app.checkSelfPermission(PermissionCommands.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    /** The same steps as [RecoveryPermissions.restartAccessibility], except that the app writes the system setting itself: add it if missing; if present but not bound, remove it and add it back. */
    private suspend fun restartDirectly(gapMs: Long): PermissionResult = withContext(Dispatchers.IO) {
        val cr = app.contentResolver
        val me = PermissionCommands.accessibilityService(app.packageName)
        fun read() = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        fun write(list: String) {
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, list.ifEmpty { null })
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, if (list.isEmpty()) 0 else 1)
        }
        try {
            val current = read()
            if (AccessibilityList.contains(current, me)) {
                write(AccessibilityList.without(current, me))
                withContext(NonCancellable) {
                    delay(gapMs)
                    // The user paused Mika after the removal and before adding it back: don't add it back, pausing requires accessibility to be off anyway
                    if (MikaPause.get(app).paused()) return@withContext
                    // When adding back fails, write the original list (together with the master switch) back so Mika doesn't disappear from the list; this time is still reported as a failed add-back
                    try {
                        write(AccessibilityList.with(read(), me))
                    } catch (e: Exception) {
                        runCatching { write(current.orEmpty()) }
                        throw e
                    }
                }
            } else {
                if (MikaPause.get(app).paused()) return@withContext PermissionResult.Failed("paused")
                write(AccessibilityList.with(current, me))
            }
            if (MikaPause.get(app).paused()) PermissionResult.Failed("paused") else PermissionResult.Done
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PermissionResult.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    /**
     * Each time the helper becomes running (just paired, restarted after dropping, already paired when the app starts, connected by boot auto-restore), apply the items that are on by default,
     * not turned off by the user and not yet in effect. All these paths end in the same state, so watch only here instead of calling from each place.
     * Also watch the accessibility service: when it isn't running and there is a way to write system settings (the app has the permission or the helper is running), turn it on automatically.
     */
    @Synchronized
    fun start() {
        if (started) return
        started = true
        // Don't touch system settings while Mika is fully quit or paused; on resume these two flows re-evaluate
        val active = combine(FeatureFlags.get(app).quitChanges(), MikaPause.get(app).state) { quit, paused -> !quit && !paused }
        scope.launch { permissions.applyWhenRunning(control.status, active) }
        val service = accessibility
        // Take a look at startup: after a force stop the system removes the service from the list, or it is in the list but never gets bound; record this for diagnostics
        val initial = service.value
        val seen = settings.accessibilitySeen
        scope.launch {
            val connected = withTimeoutOrNull(A11yStartCheck.CONNECT_WAIT_MS) { service.first { it.connected } } != null
            A11yStartCheck.loss(initial, connected, seen)?.let {
                settings.recordA11yLoss(A11yLossRecord(it, System.currentTimeMillis()))
            }
        }
        scope.launch { service.collect { if (it.connected) settings.accessibilitySeen = true } }
        scope.launch { accessibilityRepair.watch(service, control.status, userUnlocked, active) }
    }

    /**
     * Whether the user has unlocked since boot ([UserManager.isUserUnlocked]): before unlocking the accessibility service can't bind anyway, so automatic repair waits;
     * on [Intent.ACTION_USER_UNLOCKED] read it again so automatic repair re-evaluates. One per process.
     */
    private val userUnlocked: StateFlow<Boolean> by lazy {
        fun read() = runCatching { app.getSystemService(UserManager::class.java)?.isUserUnlocked }.getOrNull() != false
        callbackFlow {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) { trySend(read()) }
            }
            val filter = IntentFilter(Intent.ACTION_USER_UNLOCKED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            else app.registerReceiver(receiver, filter)
            trySend(read()) // Changes between before and after registration
            awaitClose { runCatching { app.unregisterReceiver(receiver) } }
        }.stateIn(scope, SharingStarted.Eagerly, read())
    }

    /** Whether Mika is in the system list (follows changes to system settings) and whether the service instance is connected (follows connects and disconnects). One per process. */
    val accessibility: StateFlow<A11yObservation> by lazy { serviceObservations() }

    private fun serviceObservations(): StateFlow<A11yObservation> {
        val cr = app.contentResolver
        val me = PermissionCommands.accessibilityService(app.packageName)
        fun enabled() = AccessibilityList.contains(Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), me)
        val listChanges = callbackFlow {
            val observer = object : ContentObserver(null) {
                override fun onChange(selfChange: Boolean) { trySend(Unit) }
            }
            cr.registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), false, observer)
            send(Unit)
            awaitClose { cr.unregisterContentObserver(observer) }
        }
        return combine(listChanges, ScreenAccessibility.instance) { _, service -> A11yObservation(enabled(), service != null) }
            .stateIn(scope, SharingStarted.Eagerly, A11yObservation(enabled(), ScreenAccessibility.instance.value != null))
    }

    /** Unpair: first revoke the permissions while the connection is still there, then delete the pairing. */
    suspend fun unpair() {
        val a11yApplied = settings.consent.value.isApplied(RecoveryCapability.Accessibility)
        val result = permissions.revokeAll()
        // When the connection is already gone, the accessibility service can at least turn itself off; the battery allowlist and the permission to modify system settings can only be revoked over the connection
        if (result != PermissionResult.Done && a11yApplied) {
            runCatching { ScreenAccessibility.instance.value?.disableSelf() }
        }
        control.unpair()
    }

    /** After boot, per the active "Restore after restart", turn Wireless debugging on again and restart the helper; returns null when nothing needs doing. */
    suspend fun restoreAfterBoot(): RestoreOutcome? {
        // The user paused Mika: even at boot, don't turn on Wireless debugging for them or restart the helper
        if (MikaPause.get(app).paused()) return null
        // Never paired (the helper was started from a computer over USB): Mika can't start the helper itself, so leave Wireless debugging alone;
        // also leave Wireless debugging alone when starting with root, in Shizuku mode or when Shizuku is ready
        if (!control.paired || control.rootStart || control.shizukuStart || control.transport == ShellTransport.Shizuku) return null
        val holds = app.checkSelfPermission(PermissionCommands.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
        when (BootRestore.gate(Build.VERSION.SDK_INT, settings.consent.value, holds)) {
            BootRestore.Gate.Skip -> return null
            BootRestore.Gate.PermissionMissing -> return RestoreOutcome.PermissionMissing.also(settings::recordRestore)
            BootRestore.Gate.Act -> Unit
        }
        val cr = app.contentResolver
        // Capability check: if the write is rejected (throws/returns false) or the value read back after writing isn't 1, treat this phone as unsupported
        val written = DeveloperSettings.turnOnWirelessDebugging(cr) && DeveloperSettings.wirelessDebugging(cr)
        if (!written) return RestoreOutcome.SettingUnavailable.also(settings::recordRestore)

        val outcome = withTimeoutOrNull(BOOT_BUDGET_MS) {
            RecoveryPolicy.recover(
                inputs = {
                    RecoveryInputs(
                        paired = control.paired,
                        // The system flips the switch back when not on a trusted Wi-Fi: re-read every round, and stop once it is flipped back
                        wirelessDebugging = DeveloperSettings.wirelessDebugging(cr),
                        status = control.status.value,
                    )
                },
                attempt = { control.retry() },
            )
        }
        val result = if (outcome?.recovered == true) RestoreOutcome.Restored else RestoreOutcome.NotRecovered
        return result.also(settings::recordRestore)
    }

    private companion object {
        /** About one minute is available after goAsync in the boot broadcast; leave a margin. */
        const val BOOT_BUDGET_MS = 50_000L
    }
}
