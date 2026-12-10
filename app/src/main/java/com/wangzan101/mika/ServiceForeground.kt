// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika

import android.app.Notification
import android.app.Service
import android.os.Build
import android.content.pm.ServiceInfo

/**
 * Puts the service in the foreground, returns true on success. From Android [typeSince] on, the foreground service type [type] is included (the special-use type has to be declared from Android 14, the microphone type from Android 11);
 * older systems get no type. When the system does not allow entering the foreground (background start refused, missing permission), returns false and hands off to [onFailure] instead of crashing the process.
 * The notification is built inside: an error building the notification also counts as failing to enter the foreground.
 */
internal inline fun Service.enterForeground(
    id: Int,
    type: Int = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
    typeSince: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
    onFailure: (Throwable) -> Unit = {},
    notification: () -> Notification,
): Boolean = runCatching {
    val shown = notification()
    if (Build.VERSION.SDK_INT >= typeSince) startForeground(id, shown, type) else startForeground(id, shown)
}.onFailure(onFailure).isSuccess
