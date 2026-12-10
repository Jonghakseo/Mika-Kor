// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.setup

import com.wangzan101.mika.cap.phone.setup.BootRestoreHandler
import com.wangzan101.mika.task.TriggerRuntime
import android.content.Context
import android.content.Intent
import android.app.AlarmManager

/**
 * Entry point for the boot broadcast: the manifest registers this full name; the implementation lives in the phone capability.
 * After an app update ([Intent.ACTION_MY_PACKAGE_REPLACED]) the auxiliary services are restored as on boot, see [BootRestoreHandler.isRestart].
 */
class BootRestoreReceiver : BootRestoreHandler() {
    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val restart = isRestart(intent.action)
        if (restart || intent.action == Intent.ACTION_TIME_CHANGED ||
            intent.action == AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED ||
            intent.action == Intent.ACTION_TIMEZONE_CHANGED) TriggerRuntime.rearm(context)
        // Time zone changed: local-time plans that follow the device time zone are recomputed for the new zone right away (alarms are rescheduled internally); plans explicitly pinned to another time zone are left alone
        if (intent.action == Intent.ACTION_TIMEZONE_CHANGED) TriggerRuntime.syncTimeZone(context)
        // After boot or an update, listen again if a local-network computer connection is on (a USB one does not survive a reboot: the boot ID changed, so here it already counts as off, and the previous connection info is cleared too)
        // Do not start it automatically while in a crash loop (the UI fills it in when the user opens Mika)
        if (restart && !com.wangzan101.mika.diag.CrashGuard.crashLoop) (context.applicationContext as com.wangzan101.mika.MikaApp).mcp.ensureRunning()
        // AI calls were set up before: start the call runtime; once the built-in helper reconnects, it automatically redoes the step that was lost after boot.
        // An update does not change the boot ID: what was already set up during this boot must be started too
        if (restart) {
            val access = com.wangzan101.mika.calls.CallTelecomAccess(context.applicationContext)
            if (access.preparedOnEarlierBoot() || access.ready()) (context.applicationContext as com.wangzan101.mika.MikaApp).calls
        }
    }
}
