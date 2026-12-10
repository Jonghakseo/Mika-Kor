// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.frontdesk

import com.wangzan101.mika.core.agent.TaskState

/** A change in a background task worth the front desk knowing about; [taskId] is the ID of this task. */
sealed interface DeskEvent {
    val taskId: String

    /** Started (including when its turn in the queue came). */
    data class Started(override val taskId: String) : DeskEvent
    /** Queued behind others; [position] starts from 1 and says how many are ahead. */
    data class Queued(override val taskId: String, val position: Int) : DeskEvent
    /** One sentence on what it is doing, with details stripped and truncated. */
    data class Progress(override val taskId: String, val line: String) : DeskEvent
    /** The task is asking the user a question; when [options] is not empty, these are the choices. */
    data class NeedsAnswer(override val taskId: String, val prompt: String, val options: List<String>?) : DeskEvent
    /** The user has to act on the phone (confirm, take over, satisfy a prerequisite). */
    data class NeedsAction(override val taskId: String, val kind: ActionKind) : DeskEvent
    /** The background has wrapped up and given an answer; [answer] is the full original text (cut to within [DESK_RESULT_MAX_CHARS] characters separately when handed to the model or read aloud). */
    data class Succeeded(override val taskId: String, val answer: String) : DeskEvent
    data class Failed(override val taskId: String, val reason: String) : DeskEvent
    data class Cancelled(override val taskId: String) : DeskEvent
}

/** The kinds of things the user has to act on: approve an irreversible operation, take over the phone, satisfy a prerequisite. */
enum class ActionKind { Confirm, Takeover, Prerequisite }

object DeskEvents {
    /**
     * Classifies the change of a task's state from [previous] to [next] as a front desk event; null when nothing changed or the front desk does not need to know about this change.
     * [previous] null means this task is seen for the first time. Queueing is not judged from the state: the queue position is only known at dispatch, so the dispatcher gives [DeskEvent.Queued].
     */
    fun classify(taskId: String, previous: TaskState?, next: TaskState): DeskEvent? {
        if (previous == next) return null
        return when (next) {
            TaskState.Idle -> null
            is TaskState.Running -> when {
                previous == null || previous == TaskState.Idle || (previous is TaskState.Held && previous.reason.queued) ->
                    DeskEvent.Started(taskId)
                previous is TaskState.Running -> progressLine(previous.narration, next.narration)?.let { DeskEvent.Progress(taskId, it) }
                else -> null
            }
            is TaskState.WaitingInput -> DeskEvent.NeedsAnswer(taskId, next.prompt, next.options)
            is TaskState.WaitingConfirmation -> DeskEvent.NeedsAction(taskId, ActionKind.Confirm)
            is TaskState.WaitingTakeover -> DeskEvent.NeedsAction(taskId, ActionKind.Takeover)
            is TaskState.Held -> if (next.reason.needsYou) DeskEvent.NeedsAction(taskId, ActionKind.Prerequisite) else null
            is TaskState.Succeeded -> DeskEvent.Succeeded(taskId, next.answer)
            is TaskState.Failed -> DeskEvent.Failed(taskId, next.reason)
            TaskState.Cancelled -> DeskEvent.Cancelled(taskId)
        }
    }

    /** Counts as new progress only when the cleaned progress text is non-empty and differs from the previous cleaned line (differing only in coordinates or quoted details does not count as a change). */
    private fun progressLine(before: String?, after: String?): String? {
        val line = deskLine(after) ?: return null
        return line.takeIf { it != deskLine(before) }
    }
}
