// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

/**
 * Turns the front desk writes into the conversation (when chat or calls go through the front desk): the front desk's own reply, not the result of a background task.
 * - [STATUS]: the user said something and the front desk replied (it may have dispatched a task along the way; dispatched tasks are recorded in [Turn.deskTasks]);
 * - [REPORT_STATUS]: a background task changed and the front desk said a report (no words from the user).
 * Both are normal replies, not "not done"; given to the model as what the front desk replied (see [Conversation.context]).
 */
object DeskTurn {
    const val STATUS = "desk"
    const val REPORT_STATUS = "desk_report"

    /** [Turn.runId] prefix of a front desk turn on the chat screen: only used to recognize the turn (matching the one in the UI with the stored one); there is no matching run record. */
    const val RUN_PREFIX = "desk:"

    fun isDesk(t: Turn): Boolean = t.status == STATUS || t.status == REPORT_STATUS

    /** The reason recorded when the front desk failed to reply and failed to dispatch in this turn ([Turn.note]); null when it replied normally. */
    fun failure(t: Turn): String? = t.note?.takeIf { t.status == STATUS }
}
