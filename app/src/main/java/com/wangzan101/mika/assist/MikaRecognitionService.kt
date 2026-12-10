// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.assist

import android.content.Intent
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

/**
 * Placeholder recognition service: Android lists the default digital assistant as a selectable assistant only if it also registers a recognition service. Mika does no recognition for other apps,
 * and reports an error right away on a request; Mika's own voice input does not use it (see `voice/SystemSpeech.kt`: Mika itself is skipped when picking a recognition service).
 * The full name in the manifest must not change.
 */
class MikaRecognitionService : RecognitionService() {
    override fun onStartListening(recognizerIntent: Intent?, listener: Callback) {
        runCatching { listener.error(SpeechRecognizer.ERROR_CLIENT) }
    }

    override fun onStopListening(listener: Callback) = Unit

    override fun onCancel(listener: Callback) = Unit
}
