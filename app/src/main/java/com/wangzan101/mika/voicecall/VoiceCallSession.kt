// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voicecall

import android.media.MediaRecorder
import com.wangzan101.mika.calls.CallInputPacer
import com.wangzan101.mika.calls.CallPlaybackQueue
import com.wangzan101.mika.calls.CallRealtimeSession
import com.wangzan101.mika.calls.VolcRealtimeEvent
import com.wangzan101.mika.calls.VolcRealtimeException
import com.wangzan101.mika.calls.VolcRealtimeProtocol
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Call state machine: an explicit enumeration, always in exactly one state, no combinations of booleans. */
sealed interface VoiceCallState {
    data object Connecting : VoiceCallState
    data object MicCheck : VoiceCallState
    data class Active(val startedAt: Long) : VoiceCallState
    /** [idleMinutes] only means something for [EndReason.Idle]: after how many quiet minutes it hung up. */
    data class Ended(val reason: EndReason, val idleMinutes: Int = 0) : VoiceCallState
    data class Failed(val error: VoiceCallError, val attempt: Int) : VoiceCallState
}

/**
 * Whose turn it is right now after connecting: listening (waiting for you to speak / you are speaking), thinking (you finished, waiting for the answer), speaking (Mika's voice is playing).
 * Only meaningful in [VoiceCallState.Active]; the call page shows "Listening / Thinking / Mika is talking" from it.
 */
enum class VoiceCallTurn { Listening, Thinking, Speaking }

/** [Idle]: nothing new in the call for a good while (nobody spoke, nothing typed, no task progress), so it hangs up automatically when the set duration is reached. */
enum class EndReason { Hangup, Notification, IncomingCall, Idle, Background;

    /** Wire value recorded in the call history ([com.wangzan101.mika.chat.ConversationCall.endReason]). */
    val wire: String get() = when (this) {
        Idle -> com.wangzan101.mika.chat.ConversationCall.END_IDLE
        Hangup -> com.wangzan101.mika.chat.ConversationCall.END_HANGUP
        else -> name.lowercase()
    }
}

enum class VoiceCallError { Auth, ConnectTimeout, Disconnected, RateLimited, Provider, MicSilent, AudioFocus, Playback, Busy }

/**
 * Orchestration of in-app real-time voice calls. The full chain of one connection: wait for foreground RESUMED -> telephony busy check -> audio focus -> connect the real-time session ->
 * microphone check (when VOICE_COMMUNICATION fails to initialize the orchestration layer falls back to MIC) -> start playback -> local two-note tone ->
 * cloud greeting (played only once per session) -> Active.
 *
 * After Active three paths run in parallel: event consumption (downstream audio goes into the [CallPlaybackQueue] capped at 20 seconds; barge-in voids the generation + hardware flush;
 * any front desk tool call carrying the user's original words first registers this turn's transcript, then goes through the safety gate), upstream capture (20ms frames paced on absolute deadlines), idle hang-up (no total duration limit, see [idleMs]).
 * A user interrupting only cuts off what the assistant is saying, and does not touch background tasks.
 * Cleanup is idempotent: hang-up/end/failure all go through finally to release focus, capture, playback and the real-time session; an external cancellation does not count as a failure.
 *
 * The safety gate ([requestGate]) is created per session and not reset across retries: a callId being single-use has to hold up against replays on reconnect.
 */
class VoiceCallSession(
    private val scope: CoroutineScope,
    private val audio: VoiceCallAudio,
    private val foregroundResumed: StateFlow<Boolean>,
    private val connect: suspend (attempt: Int) -> CallRealtimeSession,
    private val greeting: String,
    private val echoWindow: RingBuffer<String> = RingBuffer(ECHO_WINDOW_CAPACITY_CHARS),
    private val requestGate: VoiceCallRequest = VoiceCallRequest(echoWindow),
    /** Front desk tools called by the model (those with original words have passed the safety gate, and the words are replaced by this turn's transcript that was let through); the setup side executes them and returns the result with the same callId. */
    private val onDeskCall: (callId: String, name: String, args: JsonObject) -> Unit = { _, _, _ -> },
    /** When the session cannot take typed text (real-time sessions do not accept text), it is handed to the setup side to dispatch directly, and the result is shown locally. */
    private val onTypedText: (text: String) -> Unit = {},
    private val onUserTranscript: (text: String, isFinal: Boolean) -> Unit = { _, _ -> },
    private val onAssistantTranscript: (text: String, isFinal: Boolean) -> Unit = { _, _ -> },
    /** The assistant's text so far in this turn (accumulated piece by piece), for live display on the call page; settling still goes through [onAssistantTranscript]. */
    private val onAssistantDraft: (text: String) -> Unit = {},
    /**
     * How long the call can go without anything new before hanging up; null means no automatic hang-up. New content: you speaking (even halfway), typing, Mika speaking, task progress ([onActivity]).
     * [IDLE_WARNING_MS] before the deadline it first asks whether you are still there: a session that lets the model keep replying gets [idleCue] for the model to restate, one that cannot reads [idleLine] as is;
     * this reminder itself does not count as new content.
     */
    private val idleMs: Long? = DEFAULT_IDLE_MS,
    private val idleCue: String = "",
    private val idleLine: String = "",
    private val resumedTimeoutMs: Long = RESUMED_TIMEOUT_MS,
    private val micCheckTimeoutMs: Long = MIC_CHECK_TIMEOUT_MS,
    private val clockNanos: () -> Long = System::nanoTime,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    private val _state = MutableStateFlow<VoiceCallState>(VoiceCallState.Connecting)
    val state: StateFlow<VoiceCallState> = _state
    private val _micLevel = MutableStateFlow(0f)
    val micLevel: StateFlow<Float> = _micLevel
    private val _speakerLevel = MutableStateFlow(0f)
    val speakerLevel: StateFlow<Float> = _speakerLevel
    private val _turn = MutableStateFlow(VoiceCallTurn.Listening)
    val turn: StateFlow<VoiceCallTurn> = _turn
    private val _muted = MutableStateFlow(false)

    /** Mute: the microphone keeps capturing, but upstream sends silent frames instead (keeping the pace, so the server just takes it as you not speaking), and the level drops to zero. Kept across retries. */
    val muted: StateFlow<Boolean> = _muted

    /** Time (clockNanos) when cloud audio was last actually written to the playback track; after playback has stopped for a while the turn goes back to listening. */
    @Volatile private var lastSpokeNanos = 0L

    /** Time (clockNanos) of the last new content; idle timing counts from here. */
    @Volatile private var lastActivityNanos = 0L

    /** Already asked "are you still there" and no new activity from you or a task yet: Mika's own speech during this time does not restart the timer (it is reading the reminder). */
    @Volatile private var idleWarned = false

    private val lock = Any()
    private var runJob: Job? = null
    private var terminal = false
    private var retryScheduled = false
    private var greeted = false

    init {
        startAttempt(1)
    }

    fun hangup() = end(EndReason.Hangup)

    /** New content from outside the call (a dispatched task made progress): the idle timer starts over. */
    fun onActivity() = markActivity(fromMika = false)

    private fun markActivity(fromMika: Boolean) {
        if (fromMika && idleWarned) return
        if (!fromMika) idleWarned = false
        lastActivityNanos = clockNanos()
    }

    fun setMuted(muted: Boolean) {
        _muted.value = muted
        if (muted) _micLevel.value = 0f
    }

    /**
     * The reply is already shown locally (the result of a typed request only goes into the transcript/panel, and the cloud will not speak it): no playback will bring "Thinking" back to "Listening",
     * so the setup side tells the session after showing it. Nothing changes while speaking; after playback it returns to listening naturally.
     */
    fun onLocalReply() {
        _turn.compareAndSet(VoiceCallTurn.Thinking, VoiceCallTurn.Listening)
    }

    /** The session connected right now; null when not connected. */
    @Volatile private var live: CallRealtimeSession? = null

    /**
     * Text input of the call panel: typing goes the same way as speaking. It is registered in the transcript (as a question), and also registered as this turn's transcript (so later tool calls by the model based on it still go through the gate).
     * If the session can take text (standard mode) it is handed over as a sentence to reply to; if not (real-time mode), the text is recorded as the user's own original words,
     * and handed to [onTypedText] to dispatch directly. Accepted only in the Active state; blank text is ignored.
     */
    fun sendUserText(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        if (_state.value !is VoiceCallState.Active) return
        markActivity(fromMika = false)
        onUserTranscript(clean, true)
        _turn.value = VoiceCallTurn.Thinking
        requestGate.onUserTranscript(clean, fromProvider = false)
        if (live?.sendUserText(clean) == true) return
        requestGate.acceptTyped(clean)
        onTypedText(clean)
    }

    /**
     * Final state transition: calling again once in a final state is a no-op (idempotent cleanup). The only exception is Failed -> Ended:
     * when the user leaves after a failure without retrying, the call page wraps up, and the foreground service stops on it; once Ended is set, retry no longer works.
     */
    fun end(reason: EndReason) {
        val job = synchronized(lock) {
            if (terminal) {
                if (_state.value is VoiceCallState.Failed) _state.value = endedFor(reason)
                return
            }
            terminal = true
            _state.value = endedFor(reason)
            runJob
        }
        job?.cancel()
    }

    /**
     * Wait for the cleanup of the current attempt to finish (after hang-up there is still a finally path: closing the real-time session, stopping capture and playback).
     * Wait for it first when the page is destroyed, so the last transcript is not lost; must not be called in this session's own coroutine scope (it would wait for itself).
     */
    suspend fun awaitFinished() {
        val job = synchronized(lock) { runJob }
        job?.join()
    }

    /** Retry in place: only valid in the Failed state; attempt++ and then rerun the whole connection flow; the safety gate and echo window are not reset. */
    fun retry() {
        val oldJob: Job?
        val attempt: Int
        synchronized(lock) {
            val failed = _state.value as? VoiceCallState.Failed ?: return
            if (!terminal || retryScheduled) return
            retryScheduled = true
            oldJob = runJob
            attempt = failed.attempt
        }
        val job = scope.launch {
            oldJob?.join() // Wait for the previous attempt's cleanup to finish before taking the audio device again
            runAttempt(attempt + 1)
        }
        synchronized(lock) { runJob = job }
    }

    private fun startAttempt(attempt: Int) {
        val job = scope.launch { runAttempt(attempt) }
        synchronized(lock) { runJob = job }
    }

    private fun fail(error: VoiceCallError, attempt: Int) {
        val job = synchronized(lock) {
            if (terminal) return
            terminal = true
            _state.value = VoiceCallState.Failed(error, attempt)
            runJob
        }
        job?.cancel()
    }

    private suspend fun runAttempt(attempt: Int) {
        var realtime: CallRealtimeSession? = null
        try {
            synchronized(lock) {
                retryScheduled = false
                // Start race: when a final state has already been set by end/hangup, this attempt gives up right away
                if (terminal && _state.value !is VoiceCallState.Failed) return
                terminal = false
            }
            _state.value = VoiceCallState.Connecting
            _turn.value = VoiceCallTurn.Listening
            if (!awaitResumed()) {
                end(EndReason.Background)
                return
            }
            if (audio.isTelephonyBusy()) throw VoiceCallFailure(VoiceCallError.Busy)
            if (!audio.requestCallAudio()) throw VoiceCallFailure(VoiceCallError.AudioFocus)
            audio.onFocusLost = { fail(VoiceCallError.AudioFocus, attempt) }
            realtime = connect(attempt)
            _state.value = VoiceCallState.MicCheck
            startCaptureWithFallback()
            checkMic()
            if (!audio.startPlayback()) throw VoiceCallFailure(VoiceCallError.Playback)
            if (!realtime.setMuted(false)) throw VoiceCallFailure(VoiceCallError.Provider)
            playTone()
            greetOnce(realtime)
            _state.value = VoiceCallState.Active(nowMillis())
            live = realtime
            runActive(realtime)
        } catch (cancelled: CancellationException) {
            throw cancelled // An external cancellation is not a failure; the final state is decided by whoever cancelled
        } catch (failure: VoiceCallFailure) {
            fail(failure.error, attempt)
        } catch (error: VolcRealtimeException) {
            fail(error.kind.toVoiceCallError(), attempt)
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            fail(VoiceCallError.Provider, attempt)
        } finally {
            audio.onFocusLost = null
            live = null
            runCatching { realtime?.close() }
            audio.stopCapture()
            audio.stopPlayback()
            audio.abandonCallAudio()
            _micLevel.value = 0f
            _speakerLevel.value = 0f
        }
    }

    private suspend fun awaitResumed(): Boolean {
        if (foregroundResumed.value) return true
        return withTimeoutOrNull(resumedTimeoutMs) {
            foregroundResumed.first { it }
            true
        } ?: false
    }

    /** VOICE_COMMUNICATION triggers the platform AEC/NS; the fallback chain for initialization failure lives in the orchestration layer, not in the capture implementation. */
    private fun startCaptureWithFallback() {
        if (audio.startCapture(MediaRecorder.AudioSource.VOICE_COMMUNICATION)) return
        if (audio.startCapture(MediaRecorder.AudioSource.MIC)) return
        throw VoiceCallFailure(VoiceCallError.MicSilent)
    }

    /**
     * Microphone check: within the time limit a chunk of audio with sound must arrive, and the microphone must not be muted by the system.
     * Right after switching to call mode a lot of audio hardware first gives a few all-zero chunks (warm-up), so all-zero chunks are skipped, and it only fails when the whole window has no sound.
     */
    private suspend fun checkMic() {
        val heard = withTimeoutOrNull(micCheckTimeoutMs) {
            var chunk: ShortArray
            do {
                chunk = audio.captureChunks.receiveCatching().getOrNull()
                    ?: throw VoiceCallFailure(VoiceCallError.MicSilent)
                if (audio.micSilenced.value) throw VoiceCallFailure(VoiceCallError.MicSilent)
            } while (chunk.all { it == 0.toShort() })
            chunk
        } ?: throw VoiceCallFailure(VoiceCallError.MicSilent)
        _micLevel.value = levelOf(heard)
    }

    /** The tone is written straight to the playback track, not into the playback queue, and does not count toward the level. */
    private suspend fun playTone() {
        val tone = VoiceCallTone.connectTonePcm()
        try {
            audio.writePlayback(tone, tone.size)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            throw VoiceCallFailure(VoiceCallError.Playback)
        }
    }

    private fun greetOnce(realtime: CallRealtimeSession) {
        if (greeted || greeting.isBlank()) return
        if (!realtime.sendGreeting(greeting)) throw VoiceCallFailure(VoiceCallError.Provider)
        echoWindow.append(greeting) // The greeting is also something the assistant said, so it goes into the echo window
        greeted = true
    }

    private suspend fun runActive(realtime: CallRealtimeSession) {
        val queue = CallPlaybackQueue(realtime.playbackBufferBytes)
        try {
            coroutineScope {
                launch { writeLoop(queue) }
                launch { pumpMic(realtime) }
                launch { watchSpeaking() }
                idleMs?.let { limit -> launch { watchIdle(realtime, limit) } }
                // A system call (incoming/outgoing) would push our call out: poll the audio mode during the call, and if one comes in, end with "incoming call"
                launch {
                    while (true) {
                        delay(PHONE_CALL_POLL_MS)
                        if (audio.isTelephonyBusy()) {
                            end(EndReason.IncomingCall)
                            return@launch
                        }
                    }
                }
                readEvents(realtime, queue)
            }
        } finally {
            queue.close()
        }
    }

    /** Idle hang-up: ask once [IDLE_WARNING_MS] before, and hang up at the deadline if nothing happens; for durations under one minute the reminder comes at half. */
    private suspend fun watchIdle(realtime: CallRealtimeSession, limit: Long) {
        val warnAfter = (limit - IDLE_WARNING_MS).coerceAtLeast(limit / 2)
        idleWarned = false
        lastActivityNanos = clockNanos()
        while (true) {
            delay(IDLE_POLL_MS)
            val quietMs = (clockNanos() - lastActivityNanos) / 1_000_000L
            if (quietMs >= limit) {
                end(EndReason.Idle)
                return
            }
            if (quietMs >= warnAfter && !idleWarned) {
                idleWarned = true
                if (idleCue.isNotBlank() && realtime.sendCue(idleCue)) continue
                if (idleLine.isNotBlank() && realtime.sendNotice(idleLine)) echoWindow.append(idleLine)
            }
        }
    }

    private suspend fun readEvents(realtime: CallRealtimeSession, queue: CallPlaybackQueue): Unit = coroutineScope {
        // OpenAI generates this turn's transcript and the reply in parallel, so function_call may arrive first: hold it, and wait for the transcript to be registered (at most HELD_CALL_MS) before passing the gate
        val held = mutableListOf<VolcRealtimeEvent.FunctionCall>()
        var awaitingTranscript = false
        var holdTimer: Job? = null
        fun releaseHeld() = synchronized(held) {
            awaitingTranscript = false
            holdTimer?.cancel()
            holdTimer = null
            val calls = held.toList()
            held.clear()
            calls.forEach { handleFunctionCall(realtime, it) }
        }
        fun onFunctionCall(event: VolcRealtimeEvent.FunctionCall) = synchronized(held) {
            if (!awaitingTranscript) return@synchronized handleFunctionCall(realtime, event)
            held += event
            if (holdTimer == null) holdTimer = launch {
                delay(HELD_CALL_MS)
                releaseHeld()
            }
        }
        val assistantText = StringBuilder()
        fun flushAssistantText(final: Boolean) {
            if (assistantText.isEmpty()) return
            val text = assistantText.toString()
            assistantText.clear()
            echoWindow.append(text)
            onAssistantTranscript(text, final)
        }
        fun listen() {
            _turn.value = VoiceCallTurn.Listening
        }
        realtime.events.collect { event ->
            when (event) {
                is VolcRealtimeEvent.Audio -> {
                    markActivity(fromMika = true)
                    if (queue.offer(event.pcm) == null) throw VoiceCallFailure(VoiceCallError.Playback)
                }
                VolcRealtimeEvent.UserSpeaking, VolcRealtimeEvent.AssistantInterrupted -> {
                    if (event == VolcRealtimeEvent.UserSpeaking) markActivity(fromMika = false)
                    // The user spoke again: calls authorized by the previous sentence end here
                    if (event == VolcRealtimeEvent.UserSpeaking) {
                        releaseHeld()
                        requestGate.onUserTurnStart()
                        synchronized(held) { awaitingTranscript = true }
                    }
                    queue.invalidate()
                    audio.interruptPlayback()
                    _speakerLevel.value = 0f
                    flushAssistantText(final = false)
                    listen()
                }
                is VolcRealtimeEvent.UserTranscript -> {
                    markActivity(fromMika = false)
                    onUserTranscript(event.text, event.isFinal)
                    if (event.isFinal && event.isCurrentTurn) _turn.value = VoiceCallTurn.Thinking
                    if (event.isFinal) requestGate.onTranscriptionObserved()
                    // Register this turn's final+complete transcript first; only function_calls after that are eligible to pass the gate
                    if (event.isFinal && event.isCompleteFinal && event.isCurrentTurn && !event.hasUnresolvedPriorTurn) {
                        requestGate.onUserTranscript(event.text)
                    }
                    if (event.isFinal && event.isCurrentTurn) releaseHeld()
                }
                is VolcRealtimeEvent.AssistantTranscript -> {
                    markActivity(fromMika = true)
                    val room = MAX_ASSISTANT_TURN_CHARS - assistantText.length
                    if (room > 0) {
                        assistantText.append(event.delta.take(room))
                        onAssistantDraft(assistantText.toString())
                    }
                }
                VolcRealtimeEvent.AssistantTextEnded -> flushAssistantText(final = true)
                VolcRealtimeEvent.UserTranscriptionEmpty, VolcRealtimeEvent.UserTranscriptionFailed -> {
                    requestGate.onTranscriptionObserved()
                    releaseHeld()
                    listen()
                }
                is VolcRealtimeEvent.FunctionCall -> onFunctionCall(event)
                is VolcRealtimeEvent.Failed -> throw event.error
                VolcRealtimeEvent.Closed -> throw VolcRealtimeException(VolcRealtimeException.Kind.NETWORK)
                else -> Unit
            }
        }
        throw VolcRealtimeException(VolcRealtimeException.Kind.NETWORK)
    }

    /**
     * Front desk tools with original words (words) go through the safety gate first; the words let through have been checked to restate this turn's transcript, and are replaced by the whole sentence before handing over;
     * those without words are handed over anyway, and the front desk executor rejects them (all four tools require the words).
     */
    private fun handleFunctionCall(realtime: CallRealtimeSession, event: VolcRealtimeEvent.FunctionCall) {
        if (event.name !in VolcRealtimeProtocol.deskToolNames) return
        val words = event.arguments["words"] ?: return onDeskCall(event.callId, event.name, event.arguments)
        val utterance = (words as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        when (val decision = requestGate.offer(event.callId, utterance)) {
            is VoiceCallDecision.Accept ->
                onDeskCall(event.callId, event.name, JsonObject(event.arguments + ("words" to JsonPrimitive(decision.text))))
            VoiceCallDecision.Reject -> realtime.sendToolResult(event.callId, buildJsonObject {
                put("status", "rejected")
                put("reason", "words_not_verified")
                put("next", "Do not act on this. Only if the user says it again as a new utterance, call the tool once more with their words; the retry must use the new call_id.")
            })
        }
    }

    private suspend fun pumpMic(realtime: CallRealtimeSession) {
        val frameBytes = realtime.inputChunkBytes
        val pacer = CallInputPacer(frameBytes, realtime.inputSampleRate, nowNanos = clockNanos)
        val frame = ByteArray(frameBytes)
        var position = 0
        while (true) {
            val chunk = audio.captureChunks.receiveCatching().getOrNull()
                ?: throw VoiceCallFailure(VoiceCallError.MicSilent)
            val muted = _muted.value
            _micLevel.value = if (muted) 0f else levelOf(chunk)
            var index = 0
            while (index < chunk.size) {
                val count = minOf(chunk.size - index, (frameBytes - position) / 2)
                for (k in 0 until count) {
                    val sample = if (muted) 0 else chunk[index + k].toInt()
                    frame[position + 2 * k] = (sample and 0xFF).toByte()
                    frame[position + 2 * k + 1] = (sample shr 8 and 0xFF).toByte()
                }
                position += count * 2
                index += count
                if (position == frameBytes) {
                    if (!pacer.send { realtime.sendPcm16(frame) }) {
                        throw VolcRealtimeException(VolcRealtimeException.Kind.NETWORK)
                    }
                    position = 0
                }
            }
        }
    }

    /** After barge-in voids the generation, late chunks of the old generation are stopped by isCurrent before being written, and never reach the ear. */
    private suspend fun writeLoop(queue: CallPlaybackQueue) {
        val pcm = ByteArray(CallPlaybackQueue.WRITE_BYTES)
        while (true) {
            val block = queue.take(pcm) ?: break
            try {
                if (queue.isCurrent(block)) {
                    audio.writePlayback(pcm, block.byteCount)
                    _speakerLevel.value = levelOf(pcm, block.byteCount)
                    lastSpokeNanos = clockNanos()
                    markActivity(fromMika = true)
                    _turn.value = VoiceCallTurn.Speaking
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                throw VoiceCallFailure(VoiceCallError.Playback)
            } finally {
                queue.release(block)
            }
        }
    }

    /** When playback has stopped for [SPEAKING_IDLE_MS] with no new audio, this turn is taken as finished and the turn goes back to listening. */
    private suspend fun watchSpeaking() {
        while (true) {
            delay(TURN_POLL_MS)
            if (_turn.value == VoiceCallTurn.Speaking && clockNanos() - lastSpokeNanos >= SPEAKING_IDLE_MS * 1_000_000L) {
                _turn.value = VoiceCallTurn.Listening
                _speakerLevel.value = 0f
            }
        }
    }

    private fun levelOf(chunk: ShortArray): Float {
        if (chunk.isEmpty()) return 0f
        var sum = 0.0
        for (sample in chunk) sum += sample.toDouble() * sample
        return (sqrt(sum / chunk.size) / LEVEL_FULL_SCALE).coerceIn(0.0, 1.0).toFloat()
    }

    private fun levelOf(pcm: ByteArray, byteCount: Int): Float {
        val samples = byteCount / 2
        if (samples <= 0) return 0f
        var sum = 0.0
        for (i in 0 until samples) {
            val sample = ((pcm[2 * i].toInt() and 0xFF) or (pcm[2 * i + 1].toInt() shl 8)).toShort()
            sum += sample.toDouble() * sample
        }
        return (sqrt(sum / samples) / LEVEL_FULL_SCALE).coerceIn(0.0, 1.0).toFloat()
    }

    private fun endedFor(reason: EndReason) = VoiceCallState.Ended(
        reason,
        idleMinutes = if (reason == EndReason.Idle) idleMs?.let { ((it + 30_000L) / 60_000L).toInt().coerceAtLeast(1) } ?: 0 else 0,
    )

    private class VoiceCallFailure(val error: VoiceCallError) : Exception()

    companion object {
        /** By default hang up after 5 minutes of quiet. */
        const val DEFAULT_IDLE_MS = 5 * 60_000L
        /** How long before hanging up to first ask whether you are still there. */
        const val IDLE_WARNING_MS = 30_000L
        const val IDLE_POLL_MS = 1_000L
        const val RESUMED_TIMEOUT_MS = 3_000L
        const val MIC_CHECK_TIMEOUT_MS = 3_000L
        /** Interval for checking the system audio mode during a call: end as soon as possible when an incoming/outgoing call takes the call audio. */
        const val PHONE_CALL_POLL_MS = 1_000L
        /** How long playback must stop to count as this turn being finished. */
        const val SPEAKING_IDLE_MS = 700L
        const val TURN_POLL_MS = 100L
        /** When this turn's transcript has not arrived yet, a tool call is held at most this long before passing the gate. */
        const val HELD_CALL_MS = 3_000L
        private const val MAX_ASSISTANT_TURN_CHARS = 1_024
        private const val LEVEL_FULL_SCALE = 8_000.0
    }
}

private fun VolcRealtimeException.Kind.toVoiceCallError(): VoiceCallError = when (this) {
    VolcRealtimeException.Kind.AUTH -> VoiceCallError.Auth
    VolcRealtimeException.Kind.TIMEOUT -> VoiceCallError.ConnectTimeout
    VolcRealtimeException.Kind.RATE_LIMITED -> VoiceCallError.RateLimited
    VolcRealtimeException.Kind.NETWORK -> VoiceCallError.Disconnected
    VolcRealtimeException.Kind.PROTOCOL,
    VolcRealtimeException.Kind.PROVIDER,
    VolcRealtimeException.Kind.BACKPRESSURE,
    -> VoiceCallError.Provider
}
