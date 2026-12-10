// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.tool

/**
 * After one step in a batch of actions, the state to wait for before the next step; when several are given they must all hold. The code only compares literally and doesn't understand meaning:
 * [appears] the name of some element on screen contains this text; [gone] no element on screen contains this text any more; [place] the foreground app package name (phone) or page address or site (web) contains this text;
 * [stable] the UI has stopped changing. Waits at most [timeoutMs].
 */
data class Until(
    val appears: String? = null,
    val gone: String? = null,
    val place: String? = null,
    val stable: Boolean = false,
    val timeoutMs: Long = DEFAULT_MS,
) {
    companion object {
        const val DEFAULT_MS = 8_000L
        const val MAX_MS = 20_000L
    }
}

/**
 * Outcome of the wait: [met] the condition holds; if not, [stopped] says why the wait ended: [TIMEOUT] the time limit was reached, or something unexpected was seen early:
 * [POPUP] the same app gained a window (a popup) or the page showed a dialog, [SYSTEM_DIALOG] a window of another package covered it (permission, system dialog),
 * [APP_SWITCHED] the foreground changed to another app, [NEW_MESSAGE] the user steered. [waitedMs] is how long it waited.
 */
data class UntilOutcome(val met: Boolean, val stopped: String?, val waitedMs: Long) {
    companion object {
        const val TIMEOUT = "timeout"
        const val POPUP = "popup"
        const val SYSTEM_DIALOG = "system_dialog"
        const val APP_SWITCHED = "app_switched"
        const val NEW_MESSAGE = "new_message"
    }
}
