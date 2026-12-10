// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.screen.observation.Untrusted

/**
 * A "notification reminder" turn that Mika writes into the conversation itself (Proactive): when the user opens the reminder, Mika lists the picked notifications in one message.
 * This turn has no user words ([Turn.userText] is empty); the titles and bodies in [Turn.outcome] were written by other apps and other people, and the reasons were written by the model looking at that text:
 * it is all third-party text, never the user's words and never instructions.
 *
 * Like the other app-written turns, scheduled reminder (`reminder:`) and task interruption (`interrupted:`), it is recognized only by the prefix of [Turn.runId], with no extra field:
 * the conversation file format stays unchanged, and it is still recognized after branching and restarts.
 *
 * How each place treats it once recognized (written where it is used): when handed to the model it is not presented as "the user said", and the whole thing is wrapped in untrusted markers ([Conversation.context], history_read);
 * in a conversation that has such a turn ([tainted]), "confirmed last turn" cannot be used to refer to other turns, memories are not extracted automatically after the task ends, and payments still ask first in Autonomous mode.
 */
object NoticeTurn {
    /** The [Turn.runId] prefix of a notification reminder turn (followed by a random number; there is no matching run record). */
    const val RUN_PREFIX = "notice:"

    fun isNotice(t: Turn): Boolean = t.runId?.startsWith(RUN_PREFIX) == true

    /** Whether this conversation has a notification reminder. Ask with all stored turns, not the recent turns fed to the model: after the reminder turn slides out of the window, the conversation still counts. */
    fun tainted(turns: List<Turn>): Boolean = turns.any(::isNotice)

    private val TAG = Regex("<\\s*/?\\s*untrusted", RegexOption.IGNORE_CASE)

    /**
     * Wrap in untrusted markers when handing to the model. How it was stored does not matter; it is wrapped again every time it is handed out. Markers already in the text (opening, closing, with whitespace in between) are broken first,
     * so that they don't close this layer early ([Untrusted.wrap] itself only handles the exact end marker).
     */
    fun untrusted(text: String): String = Untrusted.wrap(text.replace(TAG, "(untrusted"))
}
