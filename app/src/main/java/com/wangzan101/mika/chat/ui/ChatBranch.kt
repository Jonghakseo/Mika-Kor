// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat.ui

import com.wangzan101.mika.core.agent.QuoteMessage
import com.wangzan101.mika.core.agent.AttachedPage
import com.wangzan101.mika.core.miniapp.PageValues
import com.wangzan101.mika.core.screen.user.UserScreenMessage

/**
 * Whether turn [turn] (from 0) can be a branch point at this moment: the turn is in range, the turn has ended, and the conversation is not blocked ([blocked]: a task running or queued,
 * being deleted, composer busy, and so on, computed by the caller). Whether the menu shows "Branch from here" and whether a tap acts on it both depend only on this.
 */
internal fun canBranchAt(exchanges: List<Exchange>, turn: Int, blocked: Boolean): Boolean =
    !blocked && turn in exchanges.indices && exchanges[turn].status.branchable

/** Whether turn [turn] can "Ask again from here" at this moment, and also whether it can be edited in place and resent after editing: it can branch ([canBranchAt]) and what the user said in this turn is not empty. The menu and the action both depend only on this. */
internal fun canRetryAt(exchanges: List<Exchange>, turn: Int, blocked: Boolean): Boolean =
    canBranchAt(exchanges, turn, blocked) && exchanges[turn].goal.isNotBlank()

/** The turn number in the message key `<prefix><turn>`; null when the message is not of this kind. */
private fun turnOf(key: String, prefix: String): Int? =
    if (key.startsWith(prefix)) key.removePrefix(prefix).toIntOrNull() else null

/**
 * Whether the long-pressed message can be a branch point: returns the turn only for Mika's answer (`r<turn>`) when [canBranchAt] holds, otherwise null.
 * The user's messages, steer messages, status cards and progress lines do not count.
 */
internal fun branchableTurn(exchanges: List<Exchange>, key: String, blocked: Boolean): Int? =
    turnOf(key, "r")?.takeIf { canBranchAt(exchanges, it, blocked) }

/** The turn has ended (success, failure and being stopped all count); running, needs you and queued do not count. */
internal val ExchangeStatus.branchable: Boolean
    get() = when (this) {
        is ExchangeStatus.Done, is ExchangeStatus.Failed, is ExchangeStatus.Cancelled -> true
        else -> false
    }

/** Result of "Ask again from here": the new conversation ID, the prefilled text, and whether the original message had attachments/screens that need to be added again. */
data class BranchRetry(
    val conversationId: String,
    val prefill: String,
    val needsReattach: Boolean,
    val failures: List<com.wangzan101.mika.chat.RetryAttachmentResult> = emptyList(),
    val screenNeedsReattach: Boolean = false,
)

/**
 * Which of the user's own long-pressed messages can "Ask again from here": returns the turn for `u<turn>` when [canRetryAt] holds, otherwise null.
 * Steer messages (`m…`), answers and status cards do not count.
 */
internal fun retryableTurn(exchanges: List<Exchange>, key: String, blocked: Boolean): Int? =
    turnOf(key, "u")?.takeIf { canRetryAt(exchanges, it, blocked) }

/** The text of the original message that can be asked again: web page description, quote, attachment lines and screen lines removed; empty when only attachments/screens were sent. */
internal fun retryText(raw: String): String =
    UserScreenMessage.parse(AttachmentMessage.parse(QuoteMessage.words(AttachedPage.words(PageValues.plain(raw)))).words).words.trim()

/** The original message carried attachments or screens: they are not brought along automatically when asking again, so the UI uses this to prompt adding them again. */
internal fun needsReattach(raw: String): Boolean {
    val attached = AttachmentMessage.parse(QuoteMessage.words(AttachedPage.words(raw)))
    return attached.hasAttachments || UserScreenMessage.parse(attached.words).hasScreen
}

/**
 * Decomposes a sent user message `goal` into its editable text + quote and any attached
 * web-page / attachment / screen metadata that must be preserved across in-place edits.
 */
internal data class EditableMessageParts(
    val page: AttachedPage.Page?,
    val quote: QuoteMessage.Quote?,
    val files: List<Pair<String, String>>,
    val screens: List<String>,
    val words: String,
) {
    val hasNonTextPayload: Boolean
        get() = page != null || files.isNotEmpty() || screens.isNotEmpty()

    fun canSave(newWords: String): Boolean = newWords.trim().isNotEmpty() || hasNonTextPayload

    /** The edited text is put back together with the web page, quote, attachments and screens as they were; the edited text has the mini app page value markers removed, the same as when sending from the composer (see [PageValues]). */
    fun compose(newWords: String, newQuote: QuoteMessage.Quote?): String {
        var body = screens.foldRight(PageValues.plain(newWords).trim()) { id, acc -> UserScreenMessage.compose(id, acc) }
        if (files.isNotEmpty()) body = com.wangzan101.mika.core.agent.AttachmentLines.compose(body, files)
        body = QuoteMessage.compose(newQuote, body)
        if (page != null) body = AttachedPage.compose(page, body)
        return body
    }

    /** This message without the attachment lines (when resending, attachments go through send-with-attachments separately, which joins the file lines back on). */
    fun withoutFiles(): String = copy(files = emptyList()).compose(words, quote)

    companion object {
        fun canSave(rawGoal: String, newWords: String): Boolean = parse(rawGoal).canSave(newWords)

        fun parse(raw: String): EditableMessageParts {
            val paged = AttachedPage.parse(raw)
            val quoted = QuoteMessage.parse(paged.words)
            val attached = com.wangzan101.mika.core.agent.AttachmentLines.parse(quoted.words)
            val screened = UserScreenMessage.parse(attached.words)
            return EditableMessageParts(
                page = paged.page,
                quote = quoted.quote,
                files = attached.files,
                screens = screened.screens,
                words = PageValues.plain(screened.words),
            )
        }
    }
}
