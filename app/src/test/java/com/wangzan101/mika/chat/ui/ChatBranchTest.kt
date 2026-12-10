// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat.ui

import com.wangzan101.mika.core.agent.AttachedPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.wangzan101.mika.settings.ui.models.Page

/** Which message can be branched with a long press: only finished answers, and only while no task is running in this conversation. */
class ChatBranchTest {
    private fun exchange(status: ExchangeStatus) = Exchange("问", emptyList(), status, live = false)

    @Test fun aFinishedAnswerCanBranch() {
        val exchanges = listOf(exchange(ExchangeStatus.Done("答", null)), exchange(ExchangeStatus.Working))
        assertEquals(0, branchableTurn(exchanges, "r0", blocked = false))
    }

    @Test fun failedAndCancelledTurnsCanBranch() {
        assertEquals(0, branchableTurn(listOf(exchange(ExchangeStatus.Failed("出错"))), "r0", blocked = false))
        assertEquals(0, branchableTurn(listOf(exchange(ExchangeStatus.Cancelled())), "r0", blocked = false))
    }

    @Test fun userMessagesSteersAndStatusCardsCannotBranch() {
        val exchanges = listOf(exchange(ExchangeStatus.Done("答", null)))
        assertNull(branchableTurn(exchanges, "u0", blocked = false))
        assertNull(branchableTurn(exchanges, "m0-steer", blocked = false))
        assertNull(branchableTurn(exchanges, "selectable-answer", blocked = false))
        assertNull(branchableTurn(exchanges, "r", blocked = false))
        assertNull(branchableTurn(exchanges, "r9", blocked = false))
    }

    @Test fun unfinishedTurnsCannotBranch() {
        assertNull(branchableTurn(listOf(exchange(ExchangeStatus.Working)), "r0", blocked = false))
        assertNull(branchableTurn(listOf(exchange(ExchangeStatus.WaitingUnlock)), "r0", blocked = false))
        assertNull(branchableTurn(listOf(exchange(ExchangeStatus.Queued("排队"))), "r0", blocked = false))
        assertNull(branchableTurn(listOf(exchange(ExchangeStatus.NeedsInput("问", null))), "r0", blocked = false))
        assertNull(branchableTurn(listOf(exchange(ExchangeStatus.Paused("稍等"))), "r0", blocked = false))
        assertNull(branchableTurn(listOf(exchange(ExchangeStatus.NeedsTakeover("付款", "请接管"))), "r0", blocked = false))
    }

    @Test fun aConversationWithARunningTaskCannotBranch() {
        val exchanges = listOf(exchange(ExchangeStatus.Done("答", null)))
        assertNull(branchableTurn(exchanges, "r0", blocked = true))
    }

    @Test fun onlyUserMessagesCanRetry() {
        val exchanges = listOf(exchange(ExchangeStatus.Done("答", null)))
        assertEquals(0, retryableTurn(exchanges, "u0", blocked = false))
        assertNull(retryableTurn(exchanges, "r0", blocked = false))
        assertNull(retryableTurn(exchanges, "m0-steer", blocked = false))
        assertNull(retryableTurn(exchanges, "u1", blocked = false))
        assertNull(retryableTurn(exchanges, "u", blocked = false))
        assertNull(retryableTurn(exchanges, "u0", blocked = true))
        assertNull(retryableTurn(listOf(exchange(ExchangeStatus.Done("答", null)).copy(goal = " ")), "u0", blocked = false))
    }

    /** While this turn has not ended, the user's message cannot be re-asked either: the menu does not show it, consistent with the check after tapping. */
    @Test fun unfinishedTurnsCannotRetry() {
        listOf(
            ExchangeStatus.Working, ExchangeStatus.WaitingUnlock, ExchangeStatus.Queued("排队"),
            ExchangeStatus.NeedsInput("问", null), ExchangeStatus.Paused("稍等"), ExchangeStatus.NeedsTakeover("付款", "请接管"),
        ).forEach { status ->
            val exchanges = listOf(exchange(status))
            assertNull(retryableTurn(exchanges, "u0", blocked = false))
            assertFalse(canRetryAt(exchanges, 0, blocked = false))
        }
        assertEquals(0, retryableTurn(listOf(exchange(ExchangeStatus.Failed("出错"))), "u0", blocked = false))
        assertEquals(0, retryableTurn(listOf(exchange(ExchangeStatus.Cancelled())), "u0", blocked = false))
    }

    /** The key check used by the menu and the turn check used by the action are the same one: if it shows, it can be done; if it cannot be done, it does not show. */
    @Test fun menuAndActionAgree() {
        val statuses = listOf(ExchangeStatus.Done("答", null), ExchangeStatus.Working, ExchangeStatus.Queued("排队"), ExchangeStatus.Cancelled())
        for (status in statuses) for (blocked in listOf(true, false)) for (goal in listOf("问", " ")) {
            val exchanges = listOf(exchange(status).copy(goal = goal))
            assertEquals(canBranchAt(exchanges, 0, blocked), branchableTurn(exchanges, "r0", blocked) != null)
            assertEquals(canRetryAt(exchanges, 0, blocked), retryableTurn(exchanges, "u0", blocked) != null)
        }
    }

    @Test fun retryTextKeepsOnlyWhatTheUserWrote() {
        assertEquals("帮我改一下", retryText("帮我改一下"))
        assertEquals(
            "帮我改一下",
            retryText("> [Quoting your earlier reply]\n> 之前的话\n\n帮我改一下"),
        )
        assertEquals("", retryText("附件:/workspace/inbox/a.pdf(1 KB)"))
        assertEquals("", retryText("[[screen:s1]]"))
        val page = AttachedPage.compose(AttachedPage.Page("https://a.example/", "页", "选中的字"), "帮我改一下")
        assertEquals("帮我改一下", retryText(page))
        // Dispatched from a mini app page: when re-asking, the composer gets the original text, without the pair of invisible markers around the value (otherwise deleting text takes an extra keypress)
        assertEquals("查 牛奶", retryText("查 " + com.wangzan101.mika.core.miniapp.PageValues.mark("牛奶")))
        assertFalse(needsReattach(page))
        assertTrue(needsReattach("[[screen:s1]]\n帮我看看"))
        assertTrue(needsReattach("看这个\n附件:/workspace/inbox/a.pdf(1 KB)"))
        assertFalse(needsReattach("只是文字"))
    }

    @Test fun editableMessagePartsRoundTripsMetadataWhenEditingWordsAndQuote() {
        val page = AttachedPage.Page("https://example.com/doc", "Docs", "selected")
        val quote = com.wangzan101.mika.core.agent.QuoteMessage.Quote(
            com.wangzan101.mika.core.agent.QuoteMessage.From.Mika,
            "earlier answer",
        )
        val inner = com.wangzan101.mika.core.agent.AttachmentLines.compose(
            com.wangzan101.mika.core.screen.user.UserScreenMessage.compose("s1", "old question"),
            listOf("/workspace/inbox/a.pdf" to "2 KB"),
        )
        val raw = AttachedPage.compose(page, com.wangzan101.mika.core.agent.QuoteMessage.compose(quote, inner))

        val parts = EditableMessageParts.parse(raw)
        assertEquals(page, parts.page)
        assertEquals(quote, parts.quote)
        assertEquals(listOf("/workspace/inbox/a.pdf" to "2 KB"), parts.files)
        assertEquals(listOf("s1"), parts.screens)
        assertEquals("old question", parts.words)
        assertTrue(parts.canSave(""))

        val recomposed = parts.compose("updated question", null)
        val reparsed = EditableMessageParts.parse(recomposed)
        assertEquals(page, reparsed.page)
        assertNull(reparsed.quote)
        assertEquals(listOf("/workspace/inbox/a.pdf" to "2 KB"), reparsed.files)
        assertEquals(listOf("s1"), reparsed.screens)
        assertEquals("updated question", reparsed.words)

        // This message without its attachment lines: page, quote and screen are all there; the file lines are reattached separately by sending with attachments
        val bare = EditableMessageParts.parse(parts.withoutFiles())
        assertEquals(page, bare.page)
        assertEquals(quote, bare.quote)
        assertTrue(bare.files.isEmpty())
        assertEquals(listOf("s1"), bare.screens)
        assertEquals("old question", bare.words)

        val plainParts = EditableMessageParts.parse("plain text")
        assertFalse(plainParts.canSave("   "))
        assertTrue(plainParts.canSave("new text"))
    }
}
