// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.assist

import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession

/**
 * Lets Mika be chosen as Android's default digital assistant (system Settings > Default apps > Digital assistant app). Once chosen, the system keeps it bound; when the user long-presses the power / home button
 * or swipes up from a bottom corner, the system opens a session per `res/xml/voice_interaction.xml` ([MikaVoiceSessionService]).
 * When the system starts the UI via `ACTION_ASSIST` instead ([MikaAssistActivity]), the instance still bound here is used to open a session just the same.
 * The full name registered in the manifest must not change (system settings store it).
 */
class MikaVoiceInteractionService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        active = this
    }

    override fun onShutdown() {
        if (active === this) active = null
        super.onShutdown()
    }

    companion object {
        @Volatile private var active: MikaVoiceInteractionService? = null

        /** When the system has Mika bound as the voice interaction service, opens an assistant session, the same panel as a long press on the power key; returns false when not bound. */
        fun showSession(): Boolean {
            val service = active ?: return false
            return runCatching {
                service.showSession(Bundle(), VoiceInteractionSession.SHOW_WITH_ASSIST or VoiceInteractionSession.SHOW_WITH_SCREENSHOT)
            }.isSuccess
        }
    }
}
