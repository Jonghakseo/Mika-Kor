// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.browser.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** The conversation name ([pageAskTitle]) in the line at the top when continuing an "Ask about this page" chat. */
class PageAskTitleTest {
    @Test fun shortTitlesStayAsTheyAre() {
        assertEquals("这一页讲了什么", pageAskTitle("这一页讲了什么"))
        assertEquals("", pageAskTitle(null))
        assertEquals("字".repeat(16), pageAskTitle("字".repeat(16)))
    }

    @Test fun aLongTitleIsCutToSixteenUnits() {
        assertEquals("字".repeat(16), pageAskTitle("字".repeat(20)))
    }

    // An emoji takes two units: when the cut falls in its middle, do not keep half of it (half a character in the UI); step back one
    @Test fun aTitleIsNotCutInsideAnEmoji() {
        assertEquals("字".repeat(15), pageAskTitle("字".repeat(15) + "🎉后面还有"))
        // When the emoji falls entirely within the limit it is kept as usual
        assertEquals("字".repeat(14) + "🎉", pageAskTitle("字".repeat(14) + "🎉后面还有"))
    }
}
