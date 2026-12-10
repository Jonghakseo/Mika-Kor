// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.proactive

import com.wangzan101.mika.core.general.NOTICES_READ
import com.wangzan101.mika.core.learn.memory.TaskMemory
import com.wangzan101.mika.core.learn.memory.TaskMemoryRecorder
import com.wangzan101.mika.core.run.record.RunEvent

/**
 * Whether a run read notifications, and if it did, what stays in the cross-conversation summary. Pure functions.
 *
 * "Read" means the notification text reached the model: this run called notices_read, or this conversation has the notice hint turn
 * ([com.wangzan101.mika.core.agent.NoticeTurn]; the hint's text is right there in the context). Merely starting work with the "from notifications" digest
 * ([ObservedContext]) does not count; otherwise almost every task would count at the non-conservative levels, and summaries would in effect be turned off.
 */
object NoticeRuns {
    /** [noticeTurnInContext]: this conversation has the notice hint turn. */
    fun readNotices(events: List<RunEvent>, noticeTurnInContext: Boolean): Boolean =
        noticeTurnInContext || events.any { it is RunEvent.Activity && it.label == NOTICES_READ }

    /**
     * How this run's cross-conversation summary (the one [TaskMemoryRecorder.record] records) should be stored: for runs that read notifications, the conclusion keeps only the outcome word,
     * not the text of the answer or reasons: the answer most likely restates notification content, and later tasks can find the summary in searches, when it can no longer be seen that it came from notifications.
     * The goal (the user's own words) and the steps are kept as usual: the notification-reading step records no target and produces none of the text that was read.
     */
    fun summary(task: TaskMemory, events: List<RunEvent>, noticeTurnInContext: Boolean): TaskMemory =
        if (readNotices(events, noticeTurnInContext)) task.copy(conclusion = TaskMemoryRecorder.outcome(events)) else task
}
