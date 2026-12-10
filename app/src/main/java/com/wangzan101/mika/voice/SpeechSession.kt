// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.receiveAsFlow

/**
 * One hold-to-talk session; both engines (the phone's built-in recognition, provider transcription) look the same to the UI:
 * the UI only receives [events], calls [release] on release and [cancel] on cancel, and doesn't care which engine is behind it.
 */
sealed interface SpeechEvent {
    /** 0..1, for drawing the waveform. */
    data class Level(val value: Float) : SpeechEvent

    /** Full text heard up to this moment: [tail] is the last few characters that may still change, the rest is [stable]. */
    data class Partial(val stable: String, val tail: String) : SpeechEvent

    /** Provider: converting after release. */
    data object Converting : SpeechEvent

    /** Final text; empty string = didn't catch that. */
    data class Final(val text: String) : SpeechEvent

    data class Failed(val why: SpeechFailure) : SpeechEvent
}

sealed interface SpeechFailure {
    data object NoPermission : SpeechFailure
    data object Busy : SpeechFailure
    data object Network : SpeechFailure
    /** The local recorder can't start (the recorder used for provider transcription): another app may be holding it; recognition service initialization failures are reported separately. */
    data object MicUnavailable : SpeechFailure
    /**
     * The recognition service reports a recording error (ERROR_AUDIO): even with the record permission granted it may get no audio, e.g. when the system's microphone master switch is off,
     * or the mic was turned off separately in the system's permission manager. The UI uses this to explain where to look.
     */
    data object AudioError : SpeechFailure
    /**
     * The recognition service says it has no permission, and it can be determined that it is the service itself (another app) that lacks the record permission, not Mika (see [SpeechServiceMic]).
     * The UI explains this and takes the user to that app's settings page.
     */
    data class ServiceNoPermission(val service: SpeechServiceTarget) : SpeechFailure
    data class Provider(val error: Exception) : SpeechFailure
    data class Unavailable(val why: SpeechEngineSpec.Why) : SpeechFailure
}

interface SpeechSession {
    /** Single collector only; each event is delivered once, and the flow ends after [SpeechEvent.Final]/[SpeechEvent.Failed] or after [cancel]. */
    val events: Flow<SpeechEvent>

    /** Can show text while speaking (true for system and native streaming ASR, false for whole-file transcription). */
    val live: Boolean

    /**
     * Can be held for any length: streaming recognition that uploads while speaking and doesn't buffer the whole recording; not subject to the 60-second hold-to-talk limit, and no countdown.
     * Default false (the phone's built-in recognition, whole-recording transcription and the other engines keep the limit as before).
     */
    val unlimited: Boolean get() = false

    /** Release: wrap up and give Final. */
    fun release()

    /** Discard; idempotent. */
    fun cancel()
}

/**
 * The session's event outlet: unbounded buffer, so nothing is lost if the UI starts collecting a bit late; closed after the end event is sent.
 * On cancel, whatever hasn't been collected is dropped too: the user no longer wants this one, so a late result must not pop up.
 */
internal class SessionEvents {
    private val channel = Channel<SpeechEvent>(Channel.UNLIMITED)

    @Volatile
    var cancelled = false
        private set

    @Volatile
    var finished = false
        private set

    val flow: Flow<SpeechEvent> = channel.receiveAsFlow().filter { !cancelled }

    fun send(e: SpeechEvent) {
        if (!finished && !cancelled) channel.trySend(e)
    }

    /** Sends the last event and closes; does nothing if already finished or cancelled. Returns whether it actually sent this time. */
    @Synchronized
    fun finish(e: SpeechEvent): Boolean {
        if (finished || cancelled) return false
        finished = true
        channel.trySend(e)
        channel.close()
        return true
    }

    /** Returns whether this is the first cancel. */
    @Synchronized
    fun cancel(): Boolean {
        if (cancelled) return false
        cancelled = true
        channel.close()
        return true
    }
}

/** A session that is unusable from the start (no permission, engine unavailable): sends a single Failed. */
internal class FailedSession(why: SpeechFailure) : SpeechSession {
    private val out = SessionEvents().also { it.finish(SpeechEvent.Failed(why)) }
    override val events: Flow<SpeechEvent> = out.flow
    override val live = false
    override fun release() {}
    override fun cancel() { out.cancel() }
}
