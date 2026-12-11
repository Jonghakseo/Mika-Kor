// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.run

/** Minimal persisted record of run state. After a run is interrupted, only report it and allow a rerun; never resume from the middle of a screen. */
data class StoredRun(
    val id: RunId,
    val threadId: String,
    val goal: String,
    val phase: RunPhase,
    val reply: String? = null,
    val deliveryId: String? = null,
    val roundInProgress: Boolean = false,
    val triggerWindowKey: String? = null,
    val runSucceeded: Boolean? = null,
    /** Reply address and inbound ID of a task not from this phone; old records without them are still recovered as local tasks. */
    val channelPeer: ChannelPeer? = null,
    val channelMessageId: String? = null,
    /** The original words shown to people and recorded in the conversation; the [goal] of a condition-check run is a generated check goal, so the condition text the user wrote is stored here. */
    val userText: String? = null,
    /** ID of the persisted queue item; on recovery it prevents an already registered run from being queued and executed again. */
    val followUpId: String? = null,
    /** ID of the detailed run record; after the process is interrupted it is only read to produce a wrap-up note, and tool calls are not replayed from it. */
    val recordId: String? = null,
    /**
     * The persisted epoch of this conversation when the run was created (queued) (see the epoch of ConversationStore in the app module).
     * Each time the conversation is deleted the epoch goes up by one, and it is checked on writes at finish and recovery: the turn written by a stale run doesn't write the deleted conversation back.
     * Old records don't have it and are treated as 0 (a conversation never deleted is 0 too).
     */
    val epoch: Long = 0,
)

interface RunStore {
    fun save(record: StoredRun)
    fun get(id: RunId): StoredRun?
    fun all(): List<StoredRun>

    /**
     * On a process restart or when the task service is destroyed, mark each one as interrupted; tool calls must not be silently run again. [live] holds runs still running at this moment, which are left alone.
     * Scheduled runs that never started ([neverStartedScheduled]) are left alone too: they did nothing, and the scheduler side dispatches them again for the original time slot or reports "didn't start".
     * Both moments (restart aftercare, task service destroyed) go through here, so the rule is written only in this one place.
     */
    fun interruptUnfinished(live: Set<RunId> = emptySet()): List<StoredRun> {
        val interrupted = all().filter {
            it.phase != RunPhase.Ended && it.phase != RunPhase.Interrupted && it.id !in live && !it.neverStartedScheduled
        }
        interrupted.forEach { save(it.copy(phase = RunPhase.Interrupted)) }
        return interrupted
    }
}

/**
 * This time the scheduled task was only put in the queue and never started running; the process was reclaimed or restarted before it began.
 * It did nothing: on restart it does not count as "interrupted", no "result needs checking" prompt is shown, and the scheduler side dispatches it again for the original time slot.
 */
val StoredRun.neverStartedScheduled: Boolean
    get() = phase == RunPhase.Queued && triggerWindowKey != null

class MemoryRunStore : RunStore {
    private val records = linkedMapOf<RunId, StoredRun>()
    @Synchronized override fun save(record: StoredRun) { records[record.id] = record }
    @Synchronized override fun get(id: RunId): StoredRun? = records[id]
    @Synchronized override fun all(): List<StoredRun> = records.values.toList()
}
