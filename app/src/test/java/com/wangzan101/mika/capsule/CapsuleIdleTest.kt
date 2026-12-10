// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.capsule

import com.wangzan101.mika.chat.ConversationStore
import com.wangzan101.mika.chat.CurrentChat
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Which conversation the card continues when the idle icon is tapped: the one the user is in inside the app ([CurrentChat]); with no record, the most recent one (the default the caller read);
 * a newly opened conversation with nothing said yet is a new-conversation card. Pure logic, no disk reads; only the [CapsuleIdle.started] case reads and writes conversation records in a temp directory.
 */
class CapsuleIdleTest {
    @get:Rule val tmp = TemporaryFolder()

    private val recent = CardView.Chat("c-old", title = "订票")

    @Test fun noRecordFallsBackToTheMostRecentConversation() {
        assertEquals(recent, CapsuleIdle.chat(null, recent))
        // No conversation at all: a new-conversation card
        assertEquals(CardView.Chat(null), CapsuleIdle.chat(null, null))
    }

    @Test fun aBrandNewConversationIsAFreshCard() {
        val card = CapsuleIdle.chat(CurrentChat.Fresh, recent)
        assertEquals(CardView.Chat(null, fresh = true), card)
        // No ID: the caller opens a new one when the user speaks in the card
        assertEquals(null, card.target)
    }

    @Test fun theConversationOnScreenWins() {
        val asked = mutableListOf<String>()
        val card = CapsuleIdle.chat(CurrentChat.Open("c-new"), recent) { id -> asked += id; "查快递" }
        assertEquals(CardView.Chat("c-new", title = "查快递", current = true), card)
        // Only its title is looked up: the default one's title is of no use
        assertEquals(listOf("c-new"), asked)
        // Records that it is "where the user is right now", so the card side does not let an old task push over it
        assertEquals(true, card.current)
    }

    /** A conversation without a title (it has an ID but no name yet) is still continued; the card just shows no title at the top. */
    @Test fun aConversationWithoutATitleIsStillContinued() {
        val card = CapsuleIdle.chat(CurrentChat.Open("c-new"), recent) { null }
        assertEquals(CardView.Chat("c-new", title = null, current = true), card)
        assertEquals("c-new", card.target)
    }

    /** A conversation started or continued in the capsule is recorded as the current conversation (reading and writing a real conversation directory): tapping the idle icon again continues it, not the one last opened in the app. */
    @Test fun aConversationStartedInTheCapsuleBecomesCurrent() {
        val dir = tmp.newFolder()
        val store = ConversationStore(dir)
        store.setCurrent(CurrentChat.Open("c-app"))
        CapsuleIdle.started(store, "c-capsule")
        assertEquals("c-capsule", CapsuleIdle.chat(store.currentChat(), recent).target)
        // Stored on disk: it is also what is read after a process restart
        assertEquals(CurrentChat.Open("c-capsule"), ConversationStore(dir).currentChat())
    }
}
