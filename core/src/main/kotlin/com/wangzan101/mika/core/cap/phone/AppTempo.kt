// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.phone

/**
 * Which pace an App is actually operated at in a task: the result resolved from the global level of "Operating pace" in settings and the per-app overrides
 * (see [OperatingPace] and the per-app list in the app settings). Kept separate from the two-state [com.wangzan101.mika.core.screen.uistate.PlacePace] in app knowledge:
 * knowledge only says "this App limits browsing speed" ([AppTempo.CAREFUL]) and has no "fast"; fast comes from the user's settings.
 */
enum class AppTempo {
    /** Fast: no dwelling between actions in this App, typing written at once, no screen cap. */
    FAST,
    /** Standard: a short dwell on the same screen, a bit longer on a screen change, typing in chunks. */
    NORMAL,
    /** Human-like / limits browsing speed: dwell longer, read by character count, type slower. */
    CAREFUL;

    companion object {
        /** The pace value in the app knowledge header (`careful`; missing or not recognized is [NORMAL]). */
        fun of(value: String?): AppTempo = if (value == "careful") CAREFUL else NORMAL
    }
}
