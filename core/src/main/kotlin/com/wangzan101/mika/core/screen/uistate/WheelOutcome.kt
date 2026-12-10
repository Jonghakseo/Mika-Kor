// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.uistate

/**
 * Result of turning a wheel to a value. [reached] got there; [value] the value shown right now (null if unreadable), [from] the one shown at the start; [attempts] how many moves were made
 * (typing, one scroll, one drag each count once); [method] the approach used last: text (typed directly), actions (accessibility scrolling), drag (dragging);
 * [error] the reason when it did not get there (ref_expired, not_a_wheel, unknown_value, at_end, not_moving, not_reached...), [hint] the port's additional note.
 */
data class WheelOutcome(
    val reached: Boolean,
    val value: String?,
    val from: String?,
    val attempts: Int,
    val method: String,
    val error: String? = null,
    val hint: String? = null,
)
