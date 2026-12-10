// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voicecall

/** Which conversation a call is attached to: every opening has to land on the same one, so what was said in earlier calls carries on. */
object VoiceCallConversation {
    /**
     * [showing] is the conversation open in the chat page right now. A task conversation dispatched by the front desk (one for which [parentOf] returns a front desk conversation) does not take the call; it goes back to its front desk conversation;
     * when the chat page is a blank new chat, [claim] takes one (and the chat page also stays on it), so the next opening is still that one, instead of opening a new one every time.
     */
    fun pick(showing: String?, parentOf: (String) -> String?, claim: () -> String): String =
        showing?.let { parentOf(it) ?: it } ?: claim()
}
