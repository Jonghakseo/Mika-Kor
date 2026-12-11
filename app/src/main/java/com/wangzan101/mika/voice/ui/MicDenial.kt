// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice.ui

import android.Manifest
import com.wangzan101.mika.ui.components.PermissionDenial

/**
 * Marker that the record-audio permission was denied before (the shared approach is in [PermissionDenial]). Each entry point stores it in its own prefs file ([InputBar] hold to talk, [Call] calls),
 * the key is always `mic_denied`; the file names and key already exist on users' phones and must not change.
 */
internal object MicDenial {
    val InputBar = PermissionDenial("voice_input", "mic_denied", Manifest.permission.RECORD_AUDIO)
    val Call = PermissionDenial("voice_call", "mic_denied", Manifest.permission.RECORD_AUDIO)
}
