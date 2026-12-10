// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.capsule

import com.wangzan101.mika.chat.ConversationStore
import com.wangzan101.mika.chat.CurrentChat

/**
 * Which conversation the card continues when the idle icon is tapped (pure logic): the one the user is in right now ([current], see [CurrentChat]; one spoken in from the capsule also counts, see [started]); with no record, it continues
 * the most recent one read by the caller ([recent], only present right after the process starts or when an old version left no record); with neither, it is a new conversation card.
 *
 * [title] gives the title of conversation [CurrentChat.Open.id] (named by the user or its first message), or null when there is none yet.
 */
object CapsuleIdle {
    fun chat(current: CurrentChat?, recent: CardView.Chat?, title: (String) -> String? = { null }): CardView.Chat = when (current) {
        null -> recent ?: CardView.Chat(null)
        CurrentChat.Fresh -> CardView.Chat(null, fresh = true)
        // Remember that it is "the one the user is in right now": an ended result still pending in another conversation does not take the card over (see [CapsuleCards.of])
        is CurrentChat.Open -> CardView.Chat(current.id, title = title(current.id), current = true)
    }

    /**
     * When a conversation [conversationId] is started or continued in the capsule, record it as the conversation the user is in right now: the next tap on the idle icon continues it,
     * instead of going back to the one last opened in the app. A failed write does not affect sending.
     */
    fun started(store: ConversationStore, conversationId: String) {
        runCatching { store.setCurrent(CurrentChat.Open(conversationId)) }
    }
}
