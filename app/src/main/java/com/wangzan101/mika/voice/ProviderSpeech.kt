// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice

import com.wangzan101.mika.core.model.ModelError
import com.wangzan101.mika.voice.model.VoiceModelError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Minimal recorder interface: [PcmRecorder] implements it, tests swap in a fake. */
interface Recorder {
    val level: StateFlow<Float>
    fun start(): Boolean
    fun stop(): ShortArray
    fun cancel()
}

/**
 * The provider path: while held it records and only emits [SpeechEvent.Level]; after release it emits [SpeechEvent.Converting],
 * hands the whole recording to [transcribe] (WAV in, text out, throws [ModelError] on failure), and gives Final or Failed(Provider).
 * Starts recording on construction; a recording shorter than [MIN_MS] counts as not caught and the provider is not called.
 * Waits at most [timeoutMs] for transcription (default [TRANSCRIBE_TIMEOUT_MS]); a timeout counts as no network and gives Failed(Network), so the UI does not spin forever.
 */
class ProviderSpeech(
    private val recorder: Recorder,
    private val transcribe: suspend (wav: ByteArray) -> String,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val timeoutMs: Long = TRANSCRIBE_TIMEOUT_MS,
) : SpeechSession {
    private val out = SessionEvents()
    override val events: Flow<SpeechEvent> = out.flow
    override val live = false

    private var levels: Job? = null
    private var work: Job? = null
    private var released = false

    init {
        if (!recorder.start()) {
            out.finish(SpeechEvent.Failed(SpeechFailure.MicUnavailable))
        } else {
            levels = scope.launch { recorder.level.collect { out.send(SpeechEvent.Level(it)) } }
        }
    }

    @Synchronized
    override fun release() {
        if (released || out.finished || out.cancelled) return
        released = true
        levels?.cancel()
        // stop waits for the read loop to exit (blocks briefly); run it on a background thread so the main thread isn't stalled
        work = scope.launch {
            val pcm = recorder.stop()
            if (pcm.size < Wav.RATE * MIN_MS / 1000) {
                out.finish(SpeechEvent.Final(""))
                return@launch
            }
            out.send(SpeechEvent.Converting)
            val wav = Wav.encode(pcm)
            // The connection never answers (the client has only a very long read timeout, no overall timeout): stop waiting when time is up.
            // Catch errors inside the timeout block and hand over the original error (it doesn't cross a coroutine boundary, so it isn't replaced by a copy)
            val result = withTimeoutOrNull(timeoutMs) {
                try {
                    SpeechEvent.Final(transcribe(wav))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ModelError) {
                    SpeechEvent.Failed(SpeechFailure.Provider(e))
                } catch (e: VoiceModelError) {
                    // The voice layer's own categories (local voice pack not installed, local recognition failed...) go to the UI as is, not wrapped as "couldn't parse the reply"
                    SpeechEvent.Failed(SpeechFailure.Provider(e))
                } catch (e: Exception) {
                    SpeechEvent.Failed(SpeechFailure.Provider(ModelError.BadResponse(e.message.orEmpty(), e)))
                }
            } ?: SpeechEvent.Failed(SpeechFailure.Network)
            out.finish(result)
        }
    }

    @Synchronized
    override fun cancel() {
        if (!out.cancel()) return
        levels?.cancel()
        work?.cancel()
        recorder.cancel()
    }

    companion object {
        /** A recording shorter than this is most likely accidental; treat it as not caught. */
        const val MIN_MS = 500

        /** Upper limit for waiting on provider transcription after release; a recording is at most 60 seconds and normally transcribes within a few seconds. */
        const val TRANSCRIBE_TIMEOUT_MS = 30_000L
    }
}
