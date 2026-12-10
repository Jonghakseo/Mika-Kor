// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice

/**
 * For speaking without holding a finger down (tap once to start, such as "Talk" in the capsule arc, "Talk" in screen reading, or tapping the mic in the assistant panel), decides from the volume whether the user has finished.
 * The phone's built-in recognition segments speech itself and gives the result when done; local voice packs, provider whole-recording transcription and streaming recognition never stop on their own, so without this layer they would record until the limit.
 *
 * Feed it the level of [SpeechEvent.Level] (0..1, same scale as the waveform). After speech has been heard (level reaches [speechLevel]),
 * staying below [quietLevel] for [silenceMs] in a row counts as finished; if no speech is ever heard, it also stops after [noSpeechMs] (what is handed over is empty, and the UI says it didn't catch that).
 * Main thread only.
 */
class SpeechEndDetector(
    private val speechLevel: Float = SPEECH_LEVEL,
    private val quietLevel: Float = QUIET_LEVEL,
    private val silenceMs: Long = SILENCE_MS,
    private val noSpeechMs: Long = NO_SPEECH_MS,
) {
    private var startedAt = -1L
    private var heard = false
    private var quietSince = -1L

    /** Receives one level; returns true when the utterance is finished and it is time to wrap up. */
    fun onLevel(level: Float, now: Long): Boolean {
        if (startedAt < 0) startedAt = now
        if (level >= speechLevel) {
            heard = true
            quietSince = -1L
            return false
        }
        if (!heard) return now - startedAt >= noSpeechMs
        if (level >= quietLevel) {
            quietSince = -1L
            return false
        }
        if (quietSince < 0) quietSince = now
        return now - quietSince >= silenceMs
    }

    companion object {
        const val SPEECH_LEVEL = 0.08f
        const val QUIET_LEVEL = 0.05f
        const val SILENCE_MS = 1_500L
        const val NO_SPEECH_MS = 8_000L
    }
}
