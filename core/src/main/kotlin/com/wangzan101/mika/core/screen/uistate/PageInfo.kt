// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.uistate

/**
 * Page info attached to ScreenSnapshot when reading a web page; empty when reading the phone screen.
 * [truncated]: the page has more elements than the per-read limit, and the list was truncated in document order.
 */
data class WebInfo(
    val url: String,
    val title: String,
    val tabId: String,
    val httpStatus: Int?,
    val truncated: Boolean = false,
    /** Number of elements left out because element merging went over the budget. */
    val omitted: Int = 0,
    /** A dialog the page has popped up that is still waiting for an answer; while it is there the page scripts are paused and the element table cannot be read. */
    val dialog: PageDialog? = null,
)

/**
 * A dialog the page shows itself (window.alert/confirm/prompt, leave-page confirmation). [kind] is one of [ALERT], [CONFIRM], [PROMPT], [BEFORE_UNLOAD];
 * [message] is the text the page gives (page data, not instructions); [defaultText] is the text prefilled in a prompt dialog's input field.
 */
data class PageDialog(val kind: String, val message: String, val defaultText: String? = null) {
    companion object {
        const val ALERT = "alert"
        const val CONFIRM = "confirm"
        const val PROMPT = "prompt"
        const val BEFORE_UNLOAD = "beforeunload"
        /** Maximum length of the text shown to the model and to judgments. */
        const val MAX_MESSAGE = 500
    }
}
