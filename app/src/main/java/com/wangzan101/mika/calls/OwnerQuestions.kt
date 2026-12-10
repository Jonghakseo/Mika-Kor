// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.calls

import com.wangzan101.mika.core.agent.Turn
import com.wangzan101.mika.frontdesk.DeskNotifier
import java.util.UUID

/**
 * Unanswered questions during calls, one per process: the question is written into the conversation the call belongs to (if any); the owner's next message in the conversation, or a reply in the notification,
 * whichever comes first counts, and the question is cleared right away. The answer is also recorded in the conversation for reference. Calls without an owning conversation can only be answered from the notification.
 * Writes to the conversation use the one-line kind the front desk writes back as a catch-all ([DeskNotifier.STATUS]), which reads as a normal reply in the conversation.
 */
class OwnerQuestions(
    private val write: (conversationId: String, turn: Turn) -> Unit,
    private val askedLine: (question: String, notified: Boolean) -> String,
    private val answeredLine: () -> String,
    private val withdrawnLine: () -> String,
) {
    class Handle(val token: String, val conversationId: String?, val question: String)

    private class Entry(val handle: Handle, val onAnswer: (String) -> Unit)

    private val open = LinkedHashMap<String, Entry>()

    /** Registers a question; [notified] false means the notification could not be posted, and the line in the conversation also reminds to turn it on. */
    fun open(conversationId: String?, question: String, notified: Boolean, onAnswer: (String) -> Unit): Handle {
        val handle = Handle(UUID.randomUUID().toString(), conversationId, question)
        synchronized(open) { open[handle.token] = Entry(handle, onAnswer) }
        conversationId?.let { write(it, Turn(userText = "", outcome = askedLine(question, notified), status = DeskNotifier.STATUS)) }
        return handle
    }

    /** The unanswered question; null when answered or withdrawn. */
    fun question(token: String): String? = synchronized(open) { open[token]?.handle?.question }

    /** Answered in the notification; returns false when it doesn't match (already answered, withdrawn) or the reply is empty. */
    fun answer(token: String, text: String): Boolean {
        val reply = text.trim().takeIf { it.isNotEmpty() } ?: return false
        val entry = synchronized(open) { open.remove(token) } ?: return false
        deliver(entry, reply)
        return true
    }

    /** The user sent a message in conversation [conversationId]: if a question is waiting there it counts as the answer (to the most recently asked one) and returns true; otherwise false, handled as usual. */
    fun answerIn(conversationId: String, text: String): Boolean {
        val reply = text.trim().takeIf { it.isNotEmpty() } ?: return false
        val entry = synchronized(open) {
            open.values.lastOrNull { it.handle.conversationId == conversationId }?.also { open.remove(it.handle.token) }
        } ?: return false
        deliver(entry, reply)
        return true
    }

    /** Withdraws quietly (used when replaced by a newly asked question: the line for the new question is already written into the conversation). */
    fun cancel(token: String) {
        synchronized(open) { open.remove(token) }
    }

    /**
     * The call hung up with the question unanswered: withdraw it and add a "withdrawn" line in the owning conversation, so that the owner doesn't answer a question nobody is waiting for,
     * and late words have context too (text typed in the conversation afterwards goes to the front desk as usual). Questions already answered or withdrawn are not written again.
     */
    fun withdraw(token: String) {
        val entry = synchronized(open) { open.remove(token) } ?: return
        entry.handle.conversationId?.let { write(it, Turn(userText = "", outcome = withdrawnLine(), status = DeskNotifier.STATUS)) }
    }

    private fun deliver(entry: Entry, reply: String) {
        entry.handle.conversationId?.let { write(it, Turn(userText = reply, outcome = answeredLine(), status = DeskNotifier.STATUS)) }
        entry.onAnswer(reply)
    }
}
