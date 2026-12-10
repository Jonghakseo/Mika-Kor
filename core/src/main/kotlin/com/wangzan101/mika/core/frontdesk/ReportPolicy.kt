// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.frontdesk

import com.wangzan101.mika.core.agent.TaskState

/**
 * Which task events the front desk speaks up about: start, queued, needing the user to answer or act, and finishing are always said (a start right at dispatch is not reported, [FrontDesk] filters it out); a cancel by the user is not said;
 * progress is not said within [progressQuietMs] of the last report on the same task, to avoid going on and on; when the user asks about progress the front desk answers from the task board, not through this gate.
 * [shouldReport] returning true counts as reported this time, and the timer restarts from this moment.
 */
class ReportPolicy(private val clock: () -> Long, private val progressQuietMs: Long = 90_000) {
    private val lastReportAt = HashMap<String, Long>()

    @Synchronized
    fun shouldReport(event: DeskEvent): Boolean {
        val report = when (event) {
            // Same as saysEnding: a cancel by the user is not said
            is DeskEvent.Cancelled -> false
            is DeskEvent.Progress -> quietPassed(event.taskId)
            else -> true
        }
        when (event) {
            is DeskEvent.Succeeded, is DeskEvent.Failed, is DeskEvent.Cancelled -> forget(event.taskId)
            else -> if (report) lastReportAt[event.taskId] = clock()
        }
        return report
    }

    private fun quietPassed(taskId: String): Boolean {
        val last = lastReportAt[taskId] ?: return true
        return clock() - last >= progressQuietMs
    }

    /** A finished task will have no more progress, so its record is cleared. */
    private fun forget(taskId: String) {
        lastReportAt -= taskId
    }

    companion object {
        /**
         * When no entry point is attached (nobody is looking at this conversation) and the report can only take the catch-all path, whether this one is sent as a notification: finished ones and unmet preconditions are sent;
         * start, queued and progress are not, so the user is not disturbed (which lines are written into the conversation is up to the catch-all). Ones needing the user to answer, confirm or take over are also only written back to the conversation: the task itself sends the "Needs you" notification with a reply box and
         * confirm and take-over buttons, and the front desk sending one too would make two for the same thing; precondition tasks do not send their own notice, so the front desk sends it.
         */
        fun notifies(event: DeskEvent): Boolean = when (event) {
            is DeskEvent.Started, is DeskEvent.Queued, is DeskEvent.Progress -> false
            is DeskEvent.NeedsAnswer -> false
            is DeskEvent.NeedsAction -> event.kind == ActionKind.Prerequisite
            is DeskEvent.Succeeded, is DeskEvent.Failed, is DeskEvent.Cancelled -> true
        }

        /** When a task the front desk follows finishes with [end], whether the front desk says this outcome: a cancel by the user is not said, everything else is (consistent with [shouldReport]). */
        fun saysEnding(end: TaskState.Terminal): Boolean = end != TaskState.Cancelled
    }
}
