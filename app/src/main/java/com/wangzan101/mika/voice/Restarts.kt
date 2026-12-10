// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice

/**
 * While held, when the recognition service ends a segment without hearing any text (no match, no speech, empty result): whether to restart, and after how long.
 * A normal empty segment (the user pauses for a few seconds) restarts immediately; some services return empty again right after restarting, so after several quick empties in a row wait a while before restarting,
 * and after too many, stop restarting and wrap up with what was heard, so the main thread doesn't spin in a start, error, start loop. Pure logic; the caller supplies the time.
 */
class Restarts {
    sealed interface Decision {
        data class Restart(val delayMs: Long) : Decision
        data object GiveUp : Decision
    }

    private var quick = 0
    private var last = Long.MIN_VALUE

    /** Another empty segment; [now] is the current time (ms, monotonic clock). */
    fun onEmpty(now: Long): Decision {
        quick = if (last != Long.MIN_VALUE && now - last <= WINDOW_MS) quick + 1 else 1
        last = now
        return when {
            quick > MAX_QUICK -> Decision.GiveUp
            quick > QUICK -> Decision.Restart(BACKOFF_MS)
            else -> Decision.Restart(0)
        }
    }

    /** Heard text: reset the count. */
    fun onSpeech() {
        quick = 0
        last = Long.MIN_VALUE
    }

    companion object {
        /** Within this long of the previous empty segment counts as "empty again quickly". */
        const val WINDOW_MS = 2_000L
        /** After this many quick empties in a row, start waiting a while before restarting. */
        const val QUICK = 3
        /** After more than this many quick empties in a row, stop restarting. */
        const val MAX_QUICK = 8
        const val BACKOFF_MS = 250L
    }
}
