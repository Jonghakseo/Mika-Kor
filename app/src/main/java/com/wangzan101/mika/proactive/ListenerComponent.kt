// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.proactive

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log

/**
 * Enabling the notification listener component [NoticeListenerService]. Proactive and the mini-app notification data source share this one listener (the same notification access),
 * and both enable it only through here, and neither ever disables it: the manifest has it disabled by default (people who never used either don't see Mika in the system "Notification access" list),
 * it is enabled the first time it is needed, and never disabled after that. On a real device (Android 16), as soon as the component is disabled the system revokes notification access,
 * so turning off one side would take the other side's access with it, and turning it back on would make the user grant access again.
 */
object ListenerComponent {
    private const val TAG = "MikaProactive"

    fun of(context: Context): ComponentName = ComponentName(context.applicationContext, NoticeListenerService::class.java)

    /** Enable it if not enabled yet; on failure, only log. */
    fun enable(context: Context) {
        val component = of(context)
        val pm = context.applicationContext.packageManager
        runCatching {
            if (pm.getComponentEnabledSetting(component) != PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
                pm.setComponentEnabledSetting(component, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
            }
        }.onFailure { Log.w(TAG, "cannot enable the notification listener", it) }
    }
}
