// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.setup

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.wangzan101.mika.cap.phone.PhoneServices
import kotlinx.coroutines.launch

/**
 * Boot broadcast. Acts only when the user turned on "Restore after restart" and Mika still holds the permission to modify system settings;
 * otherwise does nothing (the check is in [BuiltinShellRecovery.restoreAfterBoot]).
 * An app update ([Intent.ACTION_MY_PACKAGE_REPLACED]) kills the process and cuts off the built-in helper, so it takes the same recovery path as boot.
 */
open class BootRestoreHandler : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!isRestart(intent.action)) return
        val pending = goAsync()
        val phone = PhoneServices.of(context)
        phone.pairing.scope.launch {
            try {
                runCatching { phone.recovery.restoreAfterBoot() }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        /** The process was just started again by the system and everything that was running is gone: boot, or the app was just updated. Both take the same recovery path. */
        fun isRestart(action: String?): Boolean =
            action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED
    }
}
