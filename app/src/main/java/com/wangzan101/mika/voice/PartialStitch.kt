// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice

import kotlin.math.abs
import kotlin.math.floor

/**
 * When an utterance runs long and the recognition service only decodes the most recent stretch (the decoding window), stitches successive partial results into the full text up to this moment. Pure logic.
 *
 * [carried] is the kept text, [tail] the stretch still changing; on screen the two are directly joined. When the window has moved on and a new result comes in:
 * 1. First find where the start of the new result falls in the shown text: compare only letters and digits (punctuation, spaces and case don't count),
 *    try the first [LOOK] characters of the new result at each position; the position with the most matches wins (a few characters may be rewritten); on a tie take the one closest to the time-based estimate;
 *    if fewer than half match, or fewer than 3, treat it as not found and fall back to the time-proportional estimate.
 * 2. In the overlapping stretch, the first [HOLD] characters keep what is shown: the start of the new result is the very front of the window, its preceding context is cut off, so it is the most likely to be decoded wrongly or repeated;
 *    the same stretch in the previous result still had context before it and is more trustworthy. Only after finding a spot where both have [RUN] identical characters in a row does it switch to the new result
 *    (the two may be offset by [SLACK] characters; never switch in the middle of an English word or number). If no match is found within [REACH] characters, replace everything from the window start with the new result.
 *
 * Only used for the preview while held; the final text does not go through here.
 */
internal class PartialStitch {
    /** Kept text: normally only appended to; when the new result doesn't match what is shown, or no identical spot is found in the overlap, it falls back to the window start. */
    var carried = ""
        private set

    /** The stretch still changing. */
    var tail = ""
        private set

    /** Position in [carried] + [tail] where the window start of the previous result falls. */
    private var anchor = 0
    private var lastStart = 0L
    private var lastDuration = 0L
    private var seen = false

    /** A new utterance (the previous one is settled as a whole): start over, not aligned with the previous one. */
    fun reset() {
        carried = ""; tail = ""; anchor = 0; lastStart = 0; lastDuration = 0; seen = false
    }

    /** One partial result [partial], its window from [startMs] to [durationMs] (if missing, reuse the previous one's); empty ones don't count. */
    fun feed(partial: String, startMs: Long?, durationMs: Long?) {
        if (partial.isEmpty()) return
        val start = startMs ?: lastStart
        if (seen && (start > lastStart || carried.isNotEmpty())) merge(partial, start)
        else { tail = partial; anchor = carried.length }
        seen = true
        lastStart = start
        lastDuration = durationMs ?: lastDuration
    }

    private fun merge(next: String, start: Long) {
        val shown = carried + tail
        val old = letters(shown)
        val new = letters(next)
        val from = old.indexOfFirst { it.index >= anchor }.let { if (it < 0) old.size else it }
        val span = lastDuration - lastStart
        val estimate = if (span > 0) from + (old.size - from) * ((start - lastStart).toDouble() / span) else from.toDouble()

        var at = -1
        var atScore = 0
        var atDistance = 0.0
        val look = minOf(LOOK, new.size)
        for (k in from until old.size) {
            val n = minOf(look, old.size - k)
            if (n < 2) break
            var score = 0
            for (i in 0 until n) if (old[k + i].char == new[i].char) score++
            if (score < minOf(3, n) || 2 * score < n) continue
            val distance = abs(k - estimate)
            if (at < 0 || score > atScore || (score == atScore && distance < atDistance)) { at = k; atScore = score; atDistance = distance }
        }
        if (at < 0) {
            // Doesn't match: estimate the window start in proportion to time
            val k = floor(estimate + 0.5).toInt().coerceIn(from, old.size)
            val cut = if (k < old.size) old[k].index else shown.length
            carried = shown.substring(0, cut); tail = next; anchor = cut
            return
        }
        val cut = old[at].index
        for (j in HOLD until HOLD + REACH) {
            for (shift in SHIFTS) {
                val i = at + j + shift
                if (i < at || i + RUN > old.size || j + RUN > new.size) continue
                if ((0 until RUN).any { old[i + it].char != new[j + it].char }) continue
                if (midWord(shown, old[i].index) || midWord(next, new[j].index)) continue
                carried = shown.substring(0, old[i].index); tail = next.substring(new[j].index); anchor = cut
                return
            }
        }
        carried = shown.substring(0, cut); tail = next; anchor = cut
    }

    private class Letter(val index: Int, val char: Char)

    private fun letters(text: String): List<Letter> =
        text.withIndex().filter { it.value.isLetterOrDigit() }.map { Letter(it.index, it.value.lowercaseChar()) }

    /** Whether [index] is in the middle of an English word or number (the previous character is also an English letter or digit). */
    private fun midWord(text: String, index: Int): Boolean = index > 0 && latin(text[index]) && latin(text[index - 1])

    private fun latin(c: Char) = c.code < 128 && c.isLetterOrDigit()

    companion object {
        /** This many characters from the start of the new result are used to find the position. */
        const val LOOK = 12

        /** This many characters at the start of the overlap keep what is shown. */
        const val HOLD = 8

        /** Look for a spot where both are identical within this many characters after that. */
        const val REACH = 12

        /** Switch only after this many identical characters in a row. */
        const val RUN = 2

        /** The two may be offset by at most this many characters. */
        const val SLACK = 2

        private val SHIFTS = (-SLACK..SLACK).sortedBy { abs(it) }
    }
}
