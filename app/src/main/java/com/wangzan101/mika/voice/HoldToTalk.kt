// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * State machine for hold to talk: from press, slide up to cancel or send directly, release, time-limit wrap-up, and session events, works out what the UI should show at this moment.
 * Touches neither the UI nor gestures; shared by the chat input bar and the floating capsule. The caller opens the session and hands it in ([press]),
 * the caller receives events and forwards them ([onEvent]), and the caller calls [tick] periodically while held (timing, wrap-up at [maxMs]; no wrap-up when the session is unlimited).
 * If the session ends on its own while the finger is still down (the phone's built-in recognition finishes a segment and does not restart, or fails midway after hearing text): the result is kept,
 * and handled by where the finger is when it lifts: dropped if it is on cancel, otherwise handed over. This way text is never sent when the user wants to cancel.
 * Called on one thread only (the main thread).
 */
class HoldToTalk(private val clock: () -> Long, private val maxMs: Long = 60_000, private val minMs: Long = 500) {
    sealed interface State {
        data object Idle : State

        /**
         * Held (or just released, while the phone's built-in recognition is still wrapping up): [stable] is the settled text, [tail] the last few characters that may still change.
         * [ended]: the finger is still down but the session has already ended; the result is kept until release.
         * [sendArmed]: the finger is on "Let go to send" (in the composer's "Listening" card); on release the text is sent directly, not put in the composer.
         * [unlimited]: no limit this time (see [SpeechSession.unlimited]), no countdown.
         */
        data class Listening(
            val stable: String,
            val tail: String,
            val level: Float,
            val elapsedMs: Long,
            val cancelArmed: Boolean,
            val live: Boolean,
            val ended: Boolean = false,
            val sendArmed: Boolean = false,
            val unlimited: Boolean = false,
        ) : State

        /** Provider: converting to text after release. */
        data object Converting : State

        /** The UI takes this to fill the composer (sends it directly when [send]), then calls [reset]. */
        data class Done(val text: String, val send: Boolean = false) : State

        /** null = didn't catch that (nothing recognized, or pressed too briefly). */
        data class Problem(val why: SpeechFailure?) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private var session: SpeechSession? = null
    private var startedAt = 0L
    /** Already released (or time is up) and handed to the session to wrap up; later releases or time-outs do not call it again. */
    private var released = false
    /** A result the session already gave while the finger was still down (Done or Problem(null)), handed over on release. */
    private var pending: State? = null
    /** The finger was on "Let go to send" at release: the final result that arrives afterwards is sent directly. */
    private var sendOnFinal = false

    fun press(session: SpeechSession) {
        // The previous segment is not finished yet (rare, e.g. it is still converting): the user pressed again, so the previous segment is dropped
        this.session?.cancel()
        this.session = session
        startedAt = clock()
        released = false
        pending = null
        sendOnFinal = false
        _state.value = State.Listening("", "", 0f, 0, cancelArmed = false, live = session.live, unlimited = session.unlimited)
    }

    /** The finger moved up [upPx] from where it pressed; beyond [thresholdPx] it is "Let go to cancel", moving back restores it. */
    fun drag(upPx: Float, thresholdPx: Float) = armCancel(upPx > thresholdPx)

    /** Whether the finger is on "Cancel" right now; for the floating capsule the drop point is not a slide-up distance, so the capsule tells this directly. */
    fun armCancel(armed: Boolean) = aim(cancel = armed, send = false)

    /** Where the finger is right now: cancel, send directly, or neither (release fills the composer). The two are never both true; cancel wins. */
    fun aim(cancel: Boolean, send: Boolean) {
        val s = _state.value as? State.Listening ?: return
        if (released) return
        val sending = send && !cancel
        if (cancel != s.cancelArmed || sending != s.sendArmed) _state.value = s.copy(cancelArmed = cancel, sendArmed = sending)
    }

    fun release() {
        val s = _state.value as? State.Listening ?: return
        if (released) return
        val early = pending
        val current = session
        if (current == null && early == null) return
        when {
            s.cancelArmed -> {
                current?.cancel()
                session = null
                pending = null
                _state.value = State.Idle
            }
            // A press this short is most likely accidental: don't convert (a provider would also use up quota), treat it as not caught
            clock() - startedAt < minMs -> {
                current?.cancel()
                session = null
                pending = null
                _state.value = State.Problem(null)
            }
            // The session ended while the finger was still down: only now hand over the kept result
            early != null -> {
                pending = null
                _state.value = if (early is State.Done) early.copy(send = s.sendArmed) else early
            }
            current != null -> {
                released = true
                sendOnFinal = s.sendArmed
                current.release()
                // Provider: the recorder takes a moment to stop before the Converting event arrives; show converting right at release so the composer does not flash back to the placeholder first
                if (!s.live) _state.value = State.Converting
            }
        }
    }

    /** Called periodically while held: updates the elapsed time; at [maxMs] it is handled as a release. Recording stops on its own at the limit without notice, so without a wrap-up the text would be lost. */
    fun tick() {
        val s = _state.value as? State.Listening ?: return
        if (released || (session == null && pending == null)) return
        val elapsed = clock() - startedAt
        if (!s.unlimited && elapsed >= maxMs) {
            _state.value = s.copy(elapsedMs = maxMs)
            release()
        } else if (elapsed != s.elapsedMs) {
            _state.value = s.copy(elapsedMs = elapsed)
        }
    }

    fun onEvent(e: SpeechEvent) {
        if (session == null) return
        val now = _state.value
        when (e) {
            // After converting starts, a provider engine may deliver one late level: only accept it while listening
            is SpeechEvent.Level -> if (now is State.Listening) _state.value = now.copy(level = e.value)
            is SpeechEvent.Partial -> if (now is State.Listening) _state.value = now.copy(stable = e.stable, tail = e.tail)
            SpeechEvent.Converting -> _state.value = State.Converting
            is SpeechEvent.Final -> {
                session = null
                val text = e.text.trim()
                val result = if (text.isEmpty()) State.Problem(null) else State.Done(text, send = released && sendOnFinal)
                if (released || now !is State.Listening) {
                    _state.value = result
                } else {
                    // Finger still down: keep it for now, the UI keeps showing the heard text as before; on release, drop it if on cancel, otherwise hand it over
                    pending = result
                    _state.value = now.copy(stable = text, tail = "", level = 0f, ended = true)
                }
            }
            is SpeechEvent.Failed -> {
                session = null
                val result = State.Problem(e.why)
                // An error need not wait for release (holding longer won't produce text); only when the finger is on cancel keep it first, and if released on cancel don't show the notice
                if (!released && now is State.Listening && now.cancelArmed) {
                    pending = result
                    _state.value = now.copy(level = 0f, ended = true)
                } else {
                    _state.value = result
                }
            }
        }
    }

    /** Leaving the page, rotating the screen, App going to the background: drop this segment and return to idle. Safe to call repeatedly. */
    fun dispose() {
        session?.cancel()
        session = null
        released = false
        pending = null
        sendOnFinal = false
        _state.value = State.Idle
    }

    /** Returns to idle after the UI has used [State.Done]/[State.Problem]; does nothing while still listening or converting. */
    fun reset() {
        val s = _state.value
        if (s is State.Done || s is State.Problem) _state.value = State.Idle
    }

    companion object {
        /**
         * Appends the spoken text after the text already in the composer: if the characters on both sides are CJK characters or full-width punctuation they join directly,
         * otherwise a space goes between them (not added if the existing text ends with whitespace).
         */
        fun join(existing: String, spoken: String): String {
            if (existing.isEmpty()) return spoken
            if (spoken.isEmpty()) return existing
            val left = existing.last()
            if (left.isWhitespace()) return existing + spoken
            return if (isCjk(left) && isCjk(spoken.first())) existing + spoken else "$existing $spoken"
        }

        private fun isCjk(ch: Char): Boolean {
            val block = Character.UnicodeBlock.of(ch)
            if (block == Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION ||
                block == Character.UnicodeBlock.HALFWIDTH_AND_FULLWIDTH_FORMS
            ) return true
            return when (Character.UnicodeScript.of(ch.code)) {
                Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA,
                Character.UnicodeScript.HANGUL, Character.UnicodeScript.BOPOMOFO -> true
                else -> false
            }
        }
    }
}
