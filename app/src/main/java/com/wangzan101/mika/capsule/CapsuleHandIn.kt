// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.capsule

import com.wangzan101.mika.chat.UserScreenSend
import com.wangzan101.mika.core.screen.user.CapturedScreen
import kotlinx.coroutines.launch

/**
 * A message [words] handed in from elsewhere (default digital assistant) with the current screen [shot] (text only when absent): like "Send screen" on the capsule, it goes to the conversation of the card [expand] would open,
 * and when idle it continues the conversation the user is in right now (see [loadIdle]); afterwards the card follows that conversation to show the answer. When that card has no composer (needs you to take over or approve),
 * it goes into the conversation the idle card continues. It is sent even when the capsule is off (which item the card picks depends only on task state, not on whether the capsule is shown).
 * Not sent while Mika is paused or teaching: shows a hint and returns false; after sending, [sent] is called with who received the message. Call on the main thread; it runs in the capsule's coroutine (not interrupted when the assistant panel closes).
 */
internal fun CapsuleController.handIn(shot: CapturedScreen?, words: String, sent: (CardInputKind) -> Unit): Boolean {
    if (sendBlocked()) return false
    scope.launch {
        val chat = loadIdle()
        val card = CapsuleCards.of(model.cardRuns(), follow, chat)
        val input = card?.let(CapsuleCards::input)?.kind
        val (target, kind) = if (card != null && input != null) card to input else chat to CardInputKind.Start
        if (shot == null) {
            submit(target, kind, words, CapsuleCards.conversationOf(target))
            refresh()
            sent(kind)
            return@launch
        }
        UserScreenSend.send(
            context, scope, shot, words,
            conversationId = { CapsuleCards.conversationOf(target) ?: com.wangzan101.mika.chat.ConversationStore.shared(context).newConversation() },
            onExpired = {},
        ) { text, conversationId ->
            submit(target, kind, text, conversationId)
            refresh()
            sent(kind)
        }
    }
    return true
}
