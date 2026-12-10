// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

/**
 * What the picture-in-picture small window shows on a web page (pure logic; [TaskRun] updates by it every half second).
 *
 * The small window's frame comes from the current tab attached to the web display. When only reading a page in a temporary background tab (`web_read_page` with an address),
 * there is no tab on the web display and the drawing is just a white area: this does not count as being on a web page, the small window does not appear, and the floating capsule shows as a conversation card;
 * as soon as a visible page opens it shows as usual. While the page is in the user's hands (takeover) it still counts as on a web page, but no frame is shown.
 */
enum class WebPreview(val open: Boolean) {
    /** Not on a web page: does not count as on a web page, the frame stays as is (it was already cleared when the screen changed). */
    Off(false),

    /** On a web page but with no visible tab (only reading in a temporary background tab): does not count as on a web page; clear the frame. */
    NoPage(false),

    /** On a web page, with the page in the user's hands: counts as on a web page, no frame shown. */
    Hidden(true),

    /** On a web page with a visible page: show the latest frame. */
    Frames(true);

    companion object {
        fun of(onWeb: Boolean, hasTab: Boolean, handedOver: Boolean): WebPreview = when {
            !onWeb -> Off
            !hasTab -> NoPage
            handedOver -> Hidden
            else -> Frames
        }
    }
}
