// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.ui.components

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.app.ActivityCompat
import com.wangzan101.mika.browser.ui.findActivity

/**
 * Marker that a runtime permission was denied, and the check for "the system no longer shows the dialog; it can only be turned on in the App info page", shared by every entry point (microphone, camera, photos ...).
 *
 * Usage: in the permission request callback only [record], do not judge on the spot -- when the first dialog is canceled with Back or a tap outside, rationale is false too,
 * and on some systems rationale is always false, so judging on the spot would throw the user straight into settings. On the user's next tap ask [blocked]:
 * only when it was denied and none of [permissions] still wants "explain, then ask again" does it mean the system will not show the dialog again; only then go to the App info page ([appDetailsIntent]).
 *
 * The marker is stored under [key] in the [prefs] file; the file names and keys of entry points already shipped live on users' phones and must not change.
 */
internal class PermissionDenial(
    private val prefs: String,
    private val key: String,
    private vararg val permissions: String,
) {
    fun denied(context: Context): Boolean =
        context.getSharedPreferences(prefs, Context.MODE_PRIVATE).getBoolean(key, false)

    fun record(context: Context, denied: Boolean) =
        context.getSharedPreferences(prefs, Context.MODE_PRIVATE).edit().putBoolean(key, denied).apply()

    /** Denied before, and the system no longer shows the dialog nor wants an explanation: it can only be turned on in the app's permission page. */
    fun blocked(context: Context): Boolean {
        val activity = context.findActivity() ?: return false
        return isBlocked(denied(context)) { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }
    }

    /** The check itself: denied before, and the system wants "explain, then ask again" for none of the permissions. */
    internal fun isBlocked(denied: Boolean, showRationale: (String) -> Boolean): Boolean =
        denied && permissions.none(showRationale)
}

/** This app's system "App info" page, where the user turns on a denied permission. */
internal fun appDetailsIntent(context: Context): Intent =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
