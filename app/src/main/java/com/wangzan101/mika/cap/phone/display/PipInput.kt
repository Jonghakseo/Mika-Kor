// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.display

import com.wangzan101.mika.core.run.ManualControl
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.StateFlow

/**
 * Input port of the virtual display's small window in the chat: the user taps / swipes / streams touches on the preview, converted to virtual display logical coordinates and injected.
 * [fx] / [fy] are 0..1 coordinates relative to the preview (top left 0,0, bottom right 1,1); the implementation converts them using the virtual display's current logical width and height.
 * Mutually exclusive with the task's automatic actions through [ManualControl]; injects only after a takeover enters [ManualControl.State.Manual].
 */
interface PipInput {
    /** Manual control state of the current run; frame input is let through only after entering [ManualControl.State.Manual]. */
    val controlState: StateFlow<ManualControl.State>
    /** Recorded when a gesture starts; after a hand-back or resize, old touch points still queued are rejected. */
    val controlVersion: Long

    /** Request control of the virtual display (enters [ManualControl.State.Manual] after draining the current atomic screen action). */
    suspend fun beginControl(session: ManualControl.Session): Boolean

    /** The user tapped "Continue Mika": hand control back and continue the task. */
    fun endControl(): Deferred<Unit>

    /** Cancel the small window's takeover request or hand back the control obtained this time, keeping the task's pending step. */
    fun releaseControl(session: ManualControl.Session)

    /** Tap once at (fx, fy) on the preview. */
    suspend fun tap(version: Long, fx: Float, fy: Float)

    /** Swipe one finger along [points] (0..1 coordinates), about [durationMs] milliseconds from down to up; at least two points. */
    suspend fun swipe(version: Long, points: List<Pair<Float, Float>>, durationMs: Long)

    /** Press the back key once on the virtual display. */
    suspend fun back(version: Long)

    /**
     * Stream one single- or multi-finger touch event in real time ([action] combines the [android.view.MotionEvent] action mask and pointer index,
     * [normXs]/[normYs] are 0..1 normalized coordinates relative to the frame).
     * Returns false when the lower layer doesn't support real-time streamed injection (e.g. an old helper process) or there is no control right now; the caller falls back or ignores it.
     */
    suspend fun injectTouch(
        version: Long,
        action: Int,
        downTime: Long,
        eventTime: Long,
        pointerIds: IntArray,
        normXs: FloatArray,
        normYs: FloatArray,
    ): Boolean

    /** When a gesture is interrupted, clean up only the touch points left by the same press. */
    suspend fun cancelTouch(version: Long, downTime: Long)

    /** The UI enters or leaves the real-time touch state, letting the lower layer switch dynamically to the high-frame-rate HD preview (720p@30fps ↔ background power-saving level). */
    fun onInteractiveChanged(interactive: Boolean)
}
