// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.a11y

import com.wangzan101.mika.cap.phone.display.FrameMath

/**
 * After an action, wait for the UI to settle before judging whether anything changed. Watching for event quiet alone is not enough: a slow page may not have started drawing when it goes quiet,
 * and would be misjudged as unchanged, so the model would tap again.
 *
 * - UI tree changed, the frame also differs from before the action, and two consecutive frames have settled: event quiet for [SETTLED_QUIET_MS] is judged as changed (the transition has finished drawing; no need to wait the full [QUIET_MS]).
 * - Accessibility events quiet for [QUIET_MS] and the UI tree changed: judged as changed immediately, without waiting for the frame to stop (video and livestream frames are always moving).
 * - Only the frame changed (custom-drawn UI): two consecutive frames must also be close before it is judged as changed, so a half-drawn transition is not taken as the result.
 * - Judging "unchanged" needs events quiet and the frame stable; until then keep waiting up to [CAP_MS].
 * - At [CAP_MS], whether or not events are still coming or the frame is still moving, conclude from the state at that moment:
 *   if the UI tree or the frame differs from before the action, it changed. Pages whose events never stop (progress bars, timers) cannot hold an action beyond the limit either.
 * - When a backup action [fallback] is given: if by [PROBE_MS] there is still no tree or frame change, and events are quiet and the frame stable (the first channel caused no reaction),
 *   run [fallback] once; if it was issued successfully, wait for a change for [CAP_MS] again from that moment, otherwise keep waiting out the original window.
 *
 * When only event quiet is missing, sleep for the remaining quiet time, so a normal page can return about [QUIET_MS] after its last event.
 * The clock, waiting and frame fetching are all injected by the caller, to make it testable on the JVM.
 */
internal object ChangeWait {
    const val POLL_MS = 150L
    const val QUIET_MS = 400L
    const val SETTLED_QUIET_MS = 200L
    const val PROBE_MS = 550L
    const val CAP_MS = 2_500L
    private const val MIN_SLEEP_MS = 10L

    /**
     * @param frame brightness grid of the current preview frame, null when there is no frame (then only the UI tree and event quiet are used)
     * @param quietForMs how long since the most recent UI event
     * @param treeChanged whether the UI tree fingerprint differs from before the action
     * @param beforeFrame brightness grid from before the action
     * @param fallback backup channel tried once when the first channel is still quiet with no change after [PROBE_MS]; returns true when the backup action was issued
     */
    suspend fun awaitStableChange(
        now: () -> Long,
        sleep: suspend (Long) -> Unit,
        frame: () -> IntArray?,
        quietForMs: () -> Long,
        treeChanged: () -> Boolean,
        beforeFrame: IntArray?,
        fallback: (suspend () -> Boolean)? = null,
    ): Boolean {
        val start = now()
        var deadline = start + CAP_MS
        val probeDeadline = start + PROBE_MS
        var probePending = fallback != null
        var prev = frame()
        var wait = POLL_MS
        while (true) {
            val wake = if (probePending) minOf(deadline, probeDeadline) else deadline
            sleep(minOf(wait, (wake - now()).coerceAtLeast(0)))
            val cur = frame()
            val quietFor = quietForMs()
            val quiet = quietFor >= QUIET_MS
            val treeDiff = treeChanged()
            if (quiet && treeDiff) return true
            val stable = if (prev == null || cur == null) prev == null && cur == null else !FrameMath.differs(prev, cur)
            val frameChanged = FrameMath.differs(beforeFrame, cur)
            // Both tree and frame changed, and the frame has settled: the transition has finished drawing, so a shorter quiet is enough
            if (treeDiff && frameChanged && stable && cur != null && quietFor >= SETTLED_QUIET_MS) return true
            if (quiet && stable && frameChanged) return true
            if (treeDiff || frameChanged) probePending = false
            if (probePending && now() >= probeDeadline) {
                probePending = false
                if (quiet && stable && fallback != null && fallback()) {
                    deadline = now() + CAP_MS
                    prev = frame()
                    wait = POLL_MS
                    continue
                }
            }
            if (now() >= deadline) return frameChanged || treeDiff
            // Still short of quiet: sleep until the nearest threshold (when the frame and tree have both changed, look at the short threshold first)
            val target = if (treeDiff && frameChanged && quietFor < SETTLED_QUIET_MS) SETTLED_QUIET_MS else QUIET_MS
            wait = if (quiet) POLL_MS else minOf(POLL_MS, target - quietFor).coerceAtLeast(MIN_SLEEP_MS)
            prev = cur
        }
    }
}
