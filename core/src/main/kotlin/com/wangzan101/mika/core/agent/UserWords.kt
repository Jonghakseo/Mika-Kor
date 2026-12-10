// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.miniapp.PageValues
import com.wangzan101.mika.core.screen.user.UserScreenMessage
import com.wangzan101.mika.core.tool.ToolDispatcher

/**
 * The user's own words in a message (the same rule for the opening, steers, answers to follow-up questions, and the words the front desk checks when dispatching). The language hint and the answer's language check look only at what they typed this time ([typed]);
 * quotes in memories and skills, and the words the front desk checks when dispatching, also accept their quotes of what they said earlier ([said]); quotes of Mika's answers do not count.
 * Values a mini app page filled into the dispatch goal ([PageValues]) are always removed here, the same for every caller (in a task, the front desk, the quoted part of their own words).
 */
object UserWords {
    /**
     * [text] is the message with the screen description removed (see [UserScreenTurns]); then, in order, the browser page description ([ToolDispatcher.userWords]),
     * the leading quoted part ([QuoteMessage]) and the trailing attachment lines ([AttachmentLines]) are removed. The original words when none of these exist; empty when there is only a quote, only selected text, or only attachments.
     */
    fun typed(text: String, tools: ToolDispatcher): String = typed(tools.userWords(text))

    /** Besides [typed], when the quote is of the user's own earlier words, the quoted part counts too (the chat screen quotes what they typed then), placed first; when the quote is of Mika's answer, only [typed]. */
    fun said(text: String, tools: ToolDispatcher): String = said(tools.userWords(text))

    /**
     * The front desk's rule: the front desk has no tool dispatcher, so the screen description ([UserScreenMessage]) and the browser page description ([AttachedPage]) are removed first, then the same as [said].
     * Quoted Mika answers and attachment lines do not count as the user's words, and fail the front desk's check when dispatching.
     */
    fun saidToDesk(text: String): String = said(AttachedPage.words(UserScreenMessage.parse(text).words))

    /** [text] already has each capability's description removed. */
    private fun typed(text: String): String = AttachmentLines.words(QuoteMessage.words(PageValues.ownWords(text)))

    private fun said(text: String): String {
        val words = PageValues.ownWords(text)
        val own = QuoteMessage.parse(words).quote?.takeIf { it.from == QuoteMessage.From.You }?.text
        return listOfNotNull(own, typed(words)).filter { it.isNotBlank() }.joinToString("\n")
    }
}
