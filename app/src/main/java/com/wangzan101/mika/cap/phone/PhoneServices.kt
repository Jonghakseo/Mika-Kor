// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone

import android.content.Context
import com.wangzan101.mika.cap.phone.setup.BuiltinShellManager
import com.wangzan101.mika.cap.phone.setup.BuiltinShellRecovery
import com.wangzan101.mika.cap.phone.setup.PairingCoordinator
import com.wangzan101.mika.cap.phone.setup.PhoneSetupPrompt
import com.wangzan101.mika.cap.phone.shell.BuiltinShellConnection
import com.wangzan101.mika.cap.phone.shell.HelperHub
import com.wangzan101.mika.cap.phone.shell.SharedShell
import com.wangzan101.mika.core.device.shell.BuiltinShellControl
import com.wangzan101.mika.settings.RecoverySettings

/**
 * Phone capability services in the Mika process, created once by the App and provided through [Owner]: the built-in helper (hand-off landing point, pairing and watchdog,
 * automatic recovery and authorization), the shell connection shared by tasks and startup recovery, the pairing flow, the "Open settings" prompt.
 * The helper processes (HelperMain, ShellService) run as the shell identity with no App object, and do not go through here.
 */
class PhoneServices(context: Context) {
    private val app = context.applicationContext

    /** Landing point where the helper hands over its Binder: the helper only accepts one landing point in one process. */
    val hub = HelperHub(app)

    /** Opt-in incoming SMS login and process-wide single-attempt admission. */
    val smsLogin by lazy { com.wangzan101.mika.cap.phone.sms.SmsLoginRuntime(app) }

    /** Pairing, starting the helper through adbd, watchdog. */
    val shellManager = BuiltinShellManager(app, hub) { recoverySettings.consent.value }

    /** The built-in helper itself (state, pairing, retry, unpairing). */
    val shellControl: BuiltinShellControl get() = shellManager.engine

    /** Settings for automatic recovery and the authorization switches. */
    val recoverySettings: RecoverySettings by lazy { RecoverySettings(RecoverySettings.prefs(app)) }

    /** Automatic recovery and those authorization switches. */
    val recovery: BuiltinShellRecovery by lazy { BuiltinShellRecovery(app, shellManager.commandRunner, recoverySettings, shellControl) }

    /** The shell connection shared by tasks and startup recovery. */
    val sharedShell = SharedShell { BuiltinShellConnection(hub) { shellManager.need() } }

    /** The whole process of one pairing. */
    val pairing: PairingCoordinator by lazy { PairingCoordinator(app, shellControl) }

    /** Prompt shown when a task needs the phone but the helper is not running. */
    val setupPrompt = PhoneSetupPrompt(app)

    /** The Application that provides the single instance in the process. */
    interface Owner {
        val phone: PhoneServices
    }

    companion object {
        fun of(context: Context): PhoneServices = (context.applicationContext as? Owner)?.phone
            ?: error("the Application (${context.applicationContext.javaClass.name}) must implement PhoneServices.Owner to give the phone's shared services")
    }
}
