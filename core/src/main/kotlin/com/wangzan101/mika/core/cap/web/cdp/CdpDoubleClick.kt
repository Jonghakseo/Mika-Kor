// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.web.cdp

import com.wangzan101.mika.core.screen.uistate.DOUBLE_TAP_GAP_MS
import kotlinx.coroutines.delay

/**
 * Double click: press and release twice on the same point, the second with clickCount 2; the page receives click, click, dblclick (as with a real person's double click).
 * The two are [gapMs] apart, within the browser's double-click time limit.
 */
suspend fun InputTrack.mouseDoubleClick(x: Double, y: Double, gapMs: Long = DOUBLE_TAP_GAP_MS) {
    mouse("mouseMoved", x, y, "none", 0, 0)
    mouse("mousePressed", x, y, "left", 1, 1)
    mouse("mouseReleased", x, y, "left", 0, 1)
    delay(gapMs)
    mouse("mousePressed", x, y, "left", 1, 2)
    mouse("mouseReleased", x, y, "left", 0, 2)
}
