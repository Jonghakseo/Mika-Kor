// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.miniapp

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The natively recorded "user just tapped the page": valid for about 2 seconds, and one tap lets through only one dispatch. */
class PageTouchTest {
    private var now = 10_000L
    private val touch = PageTouch { now }

    @Test fun neverTouchedIsNoTouch() {
        assertFalse(touch.takeTouch())
    }

    @Test fun freshTouchCountsOnce() {
        touch.touched()
        now += 1_500
        assertTrue(touch.takeTouch())
        // The same tap cannot dispatch twice (a page script firing repeatedly to exploit it)
        assertFalse(touch.takeTouch())
    }

    @Test fun staleTouchDoesNotCount() {
        touch.touched()
        now += PageTouch.WINDOW_MS + 1
        assertFalse(touch.takeTouch())
        // An expired one is taken too; only another tap counts
        touch.touched()
        assertTrue(touch.takeTouch())
    }

    @Test fun latestTouchWins() {
        touch.touched()
        now += 5_000
        touch.touched()
        now += 100
        assertTrue(touch.takeTouch())
    }
}
