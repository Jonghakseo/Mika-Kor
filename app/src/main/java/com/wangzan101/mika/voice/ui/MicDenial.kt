// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice.ui

import android.Manifest
import android.content.Context
import androidx.core.app.ActivityCompat
import com.wangzan101.mika.browser.ui.findActivity

/**
 * Marker that the record-audio permission was denied before, and the check for "the system no longer shows the dialog". Each entry point stores it in its own prefs file ([InputBar] hold to talk, [Call] calls),
 * the key is always `mic_denied`; the file names and key already exist on users' phones and must not change.
 */
internal class MicDenial private constructor(private val prefs: String) {
    fun denied(context: Context): Boolean =
        context.getSharedPreferences(prefs, Context.MODE_PRIVATE).getBoolean(KEY, false)

    fun record(context: Context, denied: Boolean) =
        context.getSharedPreferences(prefs, Context.MODE_PRIVATE).edit().putBoolean(KEY, denied).apply()

    /** Denied, and the system no longer shows the dialog and it should not be explained again either: it can only be turned on in the app's permission page. */
    fun blocked(context: Context): Boolean {
        val activity = context.findActivity()
        return denied(context) && activity != null &&
            !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.RECORD_AUDIO)
    }

    companion object {
        private const val KEY = "mic_denied"
        val InputBar = MicDenial("voice_input")
        val Call = MicDenial("voice_call")
    }
}
