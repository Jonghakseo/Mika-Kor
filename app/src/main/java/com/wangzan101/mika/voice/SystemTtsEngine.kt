// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.util.Locale

/** Result of setting a voice by name: applied, this engine doesn't offer this voice (or its voice data isn't installed), engine error. */
enum class SystemVoiceResult { Applied, NotOffered, Failed }

/**
 * A one-shot facade over the system [TextToSpeech]. Each synthesis creates a new engine and calls [shutdown] when done,
 * so the engine here is an injectable interface: JVM tests drive the synthesis state machine with a fake engine; only a real device touches [TextToSpeech].
 * The interface uses only JVM types (Locale/File/functions); callbacks are plain lambdas, and no Android listeners appear in the interface.
 */
interface SystemTtsEngine {
    /** Asynchronous initialization; calls [onInit] once when done (TextToSpeech.SUCCESS or TextToSpeech.ERROR). */
    fun init(onInit: (status: Int) -> Unit)

    /** Returns TextToSpeech.LANG_AVAILABLE / LANG_MISSING_DATA / LANG_NOT_SUPPORTED. */
    fun setLanguage(locale: Locale): Int

    fun setSpeechRate(rate: Float): Int

    /** Sets the voice by [android.speech.tts.Voice.getName]. */
    fun setVoice(voiceName: String): SystemVoiceResult

    /** Registers synthesis progress callbacks; [onError] carries only the utteranceId, the real engine normalizes error codes itself. */
    fun setOnUtteranceProgressListener(onDone: (utteranceId: String) -> Unit, onError: (utteranceId: String) -> Unit)

    /** Synthesizes into [file]; returns TextToSpeech.SUCCESS or TextToSpeech.ERROR. */
    fun synthesizeToFile(text: String, file: File, utteranceId: String): Int

    fun stop()

    fun shutdown()
}

/**
 * Real implementation: each instance holds its own [TextToSpeech]; the caller guarantees it is closed after one synthesis.
 * An empty [enginePackage] uses the phone's default engine; when the specified engine isn't installed, [TextToSpeech] connects to the default engine itself,
 * and when it connects but initialization fails, this falls back to the default engine for one more try.
 */
class AndroidSystemTtsEngine(
    context: Context,
    private val enginePackage: String? = null,
) : SystemTtsEngine {
    private val context = context.applicationContext
    private var tts: TextToSpeech? = null

    override fun init(onInit: (status: Int) -> Unit) {
        val engine = enginePackage?.takeIf { it.isNotBlank() }
        if (engine == null) {
            tts = TextToSpeech(context) { status -> onInit(status) }
            return
        }
        tts = TextToSpeech(context, { status ->
            if (status == TextToSpeech.SUCCESS) {
                onInit(status)
            } else {
                runCatching { tts?.shutdown() }
                tts = TextToSpeech(context) { fallback -> onInit(fallback) }
            }
        }, engine)
    }

    override fun setLanguage(locale: Locale): Int = tts?.setLanguage(locale) ?: TextToSpeech.ERROR

    override fun setVoice(voiceName: String): SystemVoiceResult {
        val t = tts ?: return SystemVoiceResult.Failed
        return try {
            val voice = t.voices?.firstOrNull { it.name == voiceName && !it.notInstalled() }
                ?: return SystemVoiceResult.NotOffered
            if (t.setVoice(voice) == TextToSpeech.SUCCESS) SystemVoiceResult.Applied else SystemVoiceResult.Failed
        } catch (e: RuntimeException) {
            // getVoices/setVoice may throw directly when the engine process dies
            SystemVoiceResult.Failed
        }
    }

    override fun setSpeechRate(rate: Float): Int = tts?.setSpeechRate(rate) ?: TextToSpeech.ERROR

    override fun setOnUtteranceProgressListener(onDone: (String) -> Unit, onError: (String) -> Unit) {
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String) {}
            override fun onDone(utteranceId: String) = onDone(utteranceId)
            override fun onError(utteranceId: String) = onError(utteranceId)
            override fun onError(utteranceId: String, errorCode: Int) = onError(utteranceId)
        })
    }

    override fun synthesizeToFile(text: String, file: File, utteranceId: String): Int =
        tts?.synthesizeToFile(text, null, file, utteranceId) ?: TextToSpeech.ERROR

    override fun stop() {
        runCatching { tts?.stop() }
    }

    override fun shutdown() {
        runCatching { tts?.shutdown() }
        tts = null
    }
}

/** The engine says this voice's data hasn't been downloaded to the phone yet. */
internal fun android.speech.tts.Voice.notInstalled(): Boolean =
    features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) == true
