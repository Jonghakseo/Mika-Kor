// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voicecall

import com.wangzan101.mika.core.frontdesk.DeskWords

/** Echo window capacity: only this many characters the assistant said most recently are kept; older content no longer takes part in echo detection. */
const val ECHO_WINDOW_CAPACITY_CHARS = 500

/**
 * Safety gate for executing voice requests: the user's original words (words) the model passes when calling front desk tools in a call must pass these rules before execution is allowed.
 *
 * ① No transcript for this turn -> Reject (exception: in this call the server has never returned any transcription result, for example a compatible service without transcription, and the user has spoken;
 * with no transcript to check against, the words given by the model are accepted, so tools are not blocked by the gate forever); ② callId already seen (including replays across turns) -> Reject;
 * ③ utterance is not restating this turn's transcript ([DeskWords.matches]: rewording is tolerated, since the real-time model hears the audio, not that transcript, so number formats,
 * omitted words, punctuation and language variants will differ; adding long passages the user did not say, or talking about something else, is rejected) -> Reject;
 * ④ Most of this turn's whole transcript is what the assistant just said in the echo window (playback fed back as a user transcript) -> Reject. Judged on the whole sentence, not on the fragment the model picked:
 * a user answering by picking an option from the question just read ("七点还是八点?" (seven or eight?) -> "七点吧" (seven then)) is not an echo; a sentence that is too short (under
 * [ECHO_MIN_CHARS] characters) cannot be told apart as echo or a short answer, and does not count either;
 * ⑤ Passed -> Accept (the user's whole original sentence). What goes to the background is always the whole sentence; the model's fragment is only used for checking, so dropping a negation or changing a condition cannot change what the user meant.
 * One sentence can ask for several things: letting a call through does not consume the transcript, every call in the same turn carries the whole sentence, and which part each one handles is stated by the front desk's title and notes;
 * when the user speaks in the next turn ([onUserTurnStart]) or a new transcript is registered, the previous turn's transcript is void.
 *
 * It is also this call's check of original words for the front desk executor ([DeskWords]): when passing the gate the words are already replaced by the whole sentence, and at execution it is checked again that it was let through.
 *
 * @param echoWindow ring buffer of what the assistant has said, capacity [ECHO_WINDOW_CAPACITY_CHARS] characters.
 */
class VoiceCallRequest(
    private val echoWindow: RingBuffer<String> = RingBuffer(ECHO_WINDOW_CAPACITY_CHARS),
) : DeskWords {
    /** A callId that has been offered is void at once: even if it was rejected then, later replays with the same callId are always Reject. */
    private val seenCallIds = mutableSetOf<String>()

    /** The user transcript of this turn, only the latest one kept; void when the user speaks in the next turn. */
    private var currentTranscript: String? = null

    /** The server has returned transcription results in this call (with text, empty or failed all count): if so, it is transcribing, and a turn without a transcript is rejected. */
    private var transcribing = false

    /** The user has spoken (the server has reported speech start). */
    private var userSpoke = false

    /** Original words recently let through (transcripts that passed the gate, text the user typed), checked against when the front desk executes a tool; only the latest [ACCEPTED_KEPT] are kept. */
    private val accepted = ArrayDeque<String>()

    /** Returned as is when this sentence is the user's original words recently let through (already the whole sentence when passing the gate). */
    @Synchronized
    override fun said(fragment: String): String? = fragment.takeIf { it in accepted }

    /** Cancellation only accepts the sentence let through most recently: what the user says now, not something earlier. */
    @Synchronized
    override fun saidNow(fragment: String): String? = fragment.takeIf { it == accepted.lastOrNull() }

    /** Text the user typed is their own statement anyway (the gate guards against the model forging words), so record it directly as original words let through. */
    @Synchronized
    fun acceptTyped(text: String) {
        remember(text)
    }

    private fun remember(text: String) {
        if (accepted.lastOrNull() == text) return
        accepted.addLast(text)
        while (accepted.size > ACCEPTED_KEPT) accepted.removeFirst()
    }

    /** The user spoke again: the previous turn's transcript can no longer authorize any call. */
    @Synchronized
    fun onUserTurnStart() {
        currentTranscript = null
        userSpoke = true
    }

    /** The server returned one transcription result (final, empty and failed all count). */
    @Synchronized
    fun onTranscriptionObserved() {
        transcribing = true
    }

    /** Register the final+complete user transcript of this turn; a new turn overwrites the old transcript. [fromProvider] false means text the user typed, which does not show the server is transcribing. */
    @Synchronized
    fun onUserTranscript(text: String, fromProvider: Boolean = true) {
        currentTranscript = text
        if (fromProvider) transcribing = true
    }

    @Synchronized
    fun offer(callId: String, utterance: String): VoiceCallDecision {
        if (!seenCallIds.add(callId)) return VoiceCallDecision.Reject
        // When the server has never returned a transcript there is nothing to check against, and the words given by the model are the only record of this turn
        val transcript = currentTranscript
            ?: utterance.takeIf { !transcribing && userSpoke && it.isNotBlank() }
            ?: return VoiceCallDecision.Reject
        if (!DeskWords.matches(transcript, utterance)) return VoiceCallDecision.Reject
        val normalizedTranscript = normalizeForMatch(transcript)
        val echo = normalizeForMatch(echoWindow.snapshot().joinToString(""))
        if (isMostlyEcho(normalizedTranscript, echo)) return VoiceCallDecision.Reject
        remember(transcript)
        return VoiceCallDecision.Accept(transcript)
    }

    private companion object {
        const val ACCEPTED_KEPT = 16
    }
}

sealed interface VoiceCallDecision {
    /** Let through, carrying the original (not normalized) whole user transcript of this turn. */
    data class Accept(val text: String) : VoiceCallDecision

    data object Reject : VoiceCallDecision
}

/** Normalization, the same as for checking original words ([DeskWords.normalize]). */
private fun normalizeForMatch(text: String): String = DeskWords.normalize(text)

/** A sentence needs at least this many characters (after normalization) to possibly be judged an echo. */
private const val ECHO_MIN_CHARS = 4

/** When the echo covers this share of a sentence, the sentence is taken as playback fed back. */
private const val ECHO_COVER_RATIO = 0.8

/** In the normalized whole sentence [turn], the longest common contiguous run with the echo [echo] covers most of the sentence (and the run is not too short). */
private fun isMostlyEcho(turn: String, echo: String): Boolean {
    if (turn.length < ECHO_MIN_CHARS || echo.isEmpty()) return false
    val covered = longestCommonRun(turn, echo)
    return covered >= ECHO_MIN_CHARS && covered >= turn.length * ECHO_COVER_RATIO
}

/** Length of the longest common contiguous substring of two strings (dynamic programming rolled row by row). */
private fun longestCommonRun(a: String, b: String): Int {
    var best = 0
    var previous = IntArray(b.length + 1)
    for (i in 1..a.length) {
        val row = IntArray(b.length + 1)
        for (j in 1..b.length) {
            if (a[i - 1] == b[j - 1]) {
                row[j] = previous[j - 1] + 1
                if (row[j] > best) best = row[j]
            }
        }
        previous = row
    }
    return best
}

/**
 * Ring buffer with capacity counted in characters: appended item by item, and when the total characters exceed [capacityChars] whole items are dropped starting with the oldest;
 * a single item over capacity keeps only its most recent tail.
 */
class RingBuffer<T : CharSequence>(private val capacityChars: Int) {
    init {
        require(capacityChars > 0) { "capacityChars must be positive" }
    }

    private val entries = ArrayDeque<T>()
    private var totalChars = 0

    @Synchronized
    fun append(item: T) {
        if (item.isEmpty()) return
        if (item.length >= capacityChars) {
            @Suppress("UNCHECKED_CAST")
            val tail = item.subSequence(item.length - capacityChars, item.length) as T
            entries.clear()
            entries.addLast(tail)
            totalChars = tail.length
            return
        }
        entries.addLast(item)
        totalChars += item.length
        while (totalChars > capacityChars) {
            totalChars -= entries.removeFirst().length
        }
    }

    @Synchronized
    fun snapshot(): List<T> = entries.toList()
}
