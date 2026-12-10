// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.trigger

/** Plan management for the user on this phone; the host is responsible for persistence and for setting the alarms again. */
interface ScheduleAdmin {
    fun list(threadId: String): List<TriggerDefinition>
    fun setEnabled(threadId: String, id: String, enabled: Boolean): Boolean
    fun remove(threadId: String, id: String): Boolean
    fun reschedule(threadId: String, id: String, atMs: Long): Boolean
    fun runNow(threadId: String, id: String): Boolean
    /** Saves the same plan after a full edit; the host checks the current ownership again and keeps the latest execution ledger. */
    fun edit(threadId: String, id: String, change: (TriggerDefinition) -> TriggerDefinition): EditedSchedule? = null
}

data class EditedSchedule(val plan: TriggerDefinition, val scheduled: Scheduled)

/**
 * What happened after a scheduled task was saved: [onTime] false means the system has not granted exact alarms (at the due time it may be late or not start at all);
 * in that case [userNotified] says whether a prompt to turn it on was actually sent to the user this time.
 */
data class Scheduled(val onTime: Boolean, val userNotified: Boolean = false)
