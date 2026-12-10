// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.assist

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.wangzan101.mika.ui.MainActivity

/**
 * The system lands here when it looks for an assistant UI via `ACTION_ASSIST` / `VOICE_COMMAND` (power key, assistant key, Bluetooth headset button, and systems that don't hand the voice interaction service to Mika
 * and launch the assistant only as an Activity). When the system has Mika bound as the voice interaction service, opens the same assistant panel as a long press on the power key; otherwise opens Mika.
 * The full name registered in the manifest must not change.
 */
class MikaAssistActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!MikaVoiceInteractionService.showSession()) {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        finish()
    }
}
