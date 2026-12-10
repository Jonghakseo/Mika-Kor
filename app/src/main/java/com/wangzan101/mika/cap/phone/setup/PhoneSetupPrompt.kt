// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.setup

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Raise a hand when a task needs the phone but the built-in helper isn't running: the chat screen puts an "Open Settings" line under that turn.
 * Web and file tasks never get here. [com.wangzan101.mika.cap.phone.PhoneServices] builds one instance, shared by tasks and the chat screen.
 */
class PhoneSetupPrompt(context: Context) {
    /** The run that found the phone not ready: its conversation and (when a run record could be opened) its ID; the chat screen uses these to attach the hint under that turn. */
    data class Need(val conversationId: String?, val runId: String?)

    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val _needed = MutableStateFlow<Need?>(null)
    val needed: StateFlow<Need?> = _needed.asStateFlow()

    fun request(conversationId: String?, runId: String?) {
        _needed.value = Need(conversationId, runId)
    }

    fun clear() {
        _needed.value = null
    }

    /** Open the setup guide automatically on first launch; once seen (completed or "Not now" tapped), don't open it automatically again. */
    fun guideSeen(): Boolean = prefs.getBoolean(SEEN, false)

    fun markGuideSeen() {
        prefs.edit().putBoolean(SEEN, true).apply()
    }

    private companion object {
        const val PREFS = "phone_setup"
        const val SEEN = "guide_seen"
    }
}
