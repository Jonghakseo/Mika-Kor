// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.uistate

/**
 * All thresholds for judging action effects, gathered in one place. They are all initial values set up front and need calibrating against runs recorded on real devices (screen and result before and after actions);
 * when changing them, look at the samples in ActionEffectTest and FrameDiffTest too. Coordinates are all normalized to 0–999.
 */
object EffectTuning {
    // ---- UI structure ----
    /** Clearly changed: at least this many changes... */
    const val MAJOR_MIN = 3
    /** ...and at least this fraction of the elements. */
    const val MAJOR_SHARE = 0.10
    /** Same input field with changed text: centers before and after no farther apart than this. */
    const val NEAR = 50
    /** Recognizing the same input field on read-back: centers no farther apart than this. */
    const val SAME_FIELD = 120
    /** When there are fewer informative elements than this (custom-drawn UI), a large-area frame change also counts as clearly changed. */
    const val FEW_ELEMENTS = 3

    // ---- Frame (supporting evidence; grid and thresholds in FrameTuning) ----
    /** How large an area around the touch point a coordinate action looks at (half width). */
    const val POINT_REGION = 60

    // ---- Waiting ----
    /** Upper limit for waiting for the screen to settle before judging the effect, when the port didn't wait for the screen during the action. */
    const val SETTLE_MS = 1_500L
    /** When nothing seems to have changed, wait this long and look again (the screen may update asynchronously). */
    const val RECHECK_MS = 700L
    /** Maximum time spent on the look before the action; if there's no time, judge only from the port's facts. */
    const val PROBE_MS = 1_000L
    /** Maximum extra time spent judging the effect after the action (waiting plus reading the screen); when it runs out, conclude from the facts at hand. */
    const val BUDGET_MS = 2_500L
}
