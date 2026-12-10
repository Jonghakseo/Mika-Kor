// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.setup

import com.wangzan101.mika.R
import org.junit.Assert.assertEquals
import org.junit.Test

class ShellGrantHintsTest {
    /** Pick the hint that names the switch by manufacturer or brand (case-insensitive); unrecognized or unreadable values get the generic hint. */
    @Test
    fun picksTheVendorHintByManufacturerOrBrandAndFallsBackToGeneric() {
        assertEquals(R.string.rec_hint_oplus, ShellGrantHints.hintFor("OnePlus", "OnePlus"))
        assertEquals(R.string.rec_hint_oplus, ShellGrantHints.hintFor("OPPO", "OPPO"))
        assertEquals(R.string.rec_hint_oplus, ShellGrantHints.hintFor("realme", "realme"))
        assertEquals(R.string.rec_hint_xiaomi, ShellGrantHints.hintFor("Xiaomi", "Redmi"))
        assertEquals(R.string.rec_hint_xiaomi, ShellGrantHints.hintFor("unknown", "POCO"))
        assertEquals(R.string.rec_hint_generic, ShellGrantHints.hintFor("Google", "google"))
        assertEquals(R.string.rec_hint_generic, ShellGrantHints.hintFor(null, null))
    }
}
