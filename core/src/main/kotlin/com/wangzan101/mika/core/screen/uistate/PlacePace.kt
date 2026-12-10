// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.uistate

/** What `pace` in site knowledge or app knowledge says this website or app requires about browsing speed (pacing inside apps: see [com.wangzan101.mika.core.cap.phone.AppPacing]). */
enum class PlacePace {
    /** Nothing special said. */
    NORMAL,
    /** This website or app limits browsing speed (viewing too fast or too much gets blocked): stay longer on each page, and view fewer pages and screens in one task. */
    CAREFUL;

    companion object {
        /** The value in the site knowledge header (`careful`; null when not written). */
        fun of(value: String?): PlacePace = if (value == "careful") CAREFUL else NORMAL
    }
}
