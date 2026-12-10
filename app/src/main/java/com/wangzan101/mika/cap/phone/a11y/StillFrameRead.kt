// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.a11y

import com.wangzan101.mika.cap.phone.display.FrameMath

/**
 * What screen text recognition (OCR) requires of the image before and after. Self-drawn UIs send almost no accessibility events; "events quiet" does not mean drawing is done:
 * recognizing right after entering a page or while the keyboard rises gets a transition frame, or the image has already changed by the time recognition finishes and the result has to be thrown away.
 *
 * - Before recognizing, wait for the image to settle: two consecutive frames are close ([FrameMath.differs] is false), waiting at most [STILL_CAP_MS]; if some part keeps moving (animated avatars, the cursor), recognize anyway when time is up.
 * - If the whole page changed after recognizing ([FrameMath.pageChanged]): the text positions no longer match, so recognize again on the new page, at most [ATTEMPTS] times; local changes don't affect text positions, so the result is used.
 *
 * The clock, waiting and frame grabbing are injected by the caller, so that it can be tested on the JVM.
 */
internal object StillFrameRead {
    const val POLL_MS = 120L
    const val STILL_CAP_MS = 1_200L
    const val ATTEMPTS = 2

    /** [recognize] recognizes the current frame; when it gives null (no image), return null right away. Also returns null when the whole page changed every time. */
    suspend fun <T : Any> read(now: () -> Long, sleep: suspend (Long) -> Unit, frame: () -> IntArray?, recognize: suspend () -> T?): T? {
        repeat(ATTEMPTS) {
            awaitStill(now, sleep, frame)
            val before = frame()
            val result = recognize() ?: return null
            if (!FrameMath.pageChanged(before, frame())) return result
        }
        return null
    }

    /** Waits until two consecutive frames are close; returns false when still moving at the time limit. Does not wait when there is no image. */
    suspend fun awaitStill(now: () -> Long, sleep: suspend (Long) -> Unit, frame: () -> IntArray?): Boolean {
        val deadline = now() + STILL_CAP_MS
        var prev = frame() ?: return true
        while (true) {
            sleep(minOf(POLL_MS, (deadline - now()).coerceAtLeast(0)))
            val cur = frame() ?: return true
            if (!FrameMath.differs(prev, cur)) return true
            if (now() >= deadline) return false
            prev = cur
        }
    }
}
