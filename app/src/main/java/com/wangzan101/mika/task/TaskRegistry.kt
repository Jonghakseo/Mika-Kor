// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.core.run.MemoryRunStore
import com.wangzan101.mika.core.run.RunId
import com.wangzan101.mika.core.run.RunPhase
import com.wangzan101.mika.core.run.RunStore
import com.wangzan101.mika.core.run.StoredRun
import com.wangzan101.mika.core.screen.uistate.AppWait

sealed interface StartResult<out R> {
    data class Started<R>(val run: R) : StartResult<R>
    /** Over the total task cap, queued at position [position]. */
    data class Queued<R>(val run: R, val position: Int) : StartResult<R>
    /** A channel message already registered is not executed again, including messages the server redelivers after a process restart. */
    data object DuplicateChannelMessage : StartResult<Nothing>
    /** This queued item has already been registered as a run; whether that run was later interrupted, cancelled or finished, it must not be executed again. */
    data object DuplicateFollowUp : StartResult<Nothing>
    /** This conversation already has a task (running or queued): per rule M1 it is not accepted, and the conversation queues it itself. */
    data object AlreadyRunningInConversation : StartResult<Nothing>
}

/**
 * Running tasks indexed by conversation, the total task cap, phone seats ([seats]) and global locks across tasks.
 * [limit] is only the total cap (a generous constant, see [TaskCapacity]); the number of tasks operating the phone at once is limited by seats, and chatting is not affected by it.
 * [create] builds the task object at registration; R is [TaskRun] in the product and a plain object in tests.
 */
class TaskCenter<R : Any>(
    private val limit: () -> ParallelLimit,
    private val conversationOf: (R) -> String,
    /** The task's unique ID (notification buttons carry it); two consecutive tasks in the same conversation have different IDs. */
    private val keyOf: (R) -> String,
    val store: RunStore = MemoryRunStore(),
    val resources: ResourceScheduler = ResourceScheduler(),
    /** Persistent queue of the next task for the same conversation; replaced by an in-memory implementation in tests. */
    val followUps: FollowUpQueue = FollowUpQueue(),
    /** The key used to serialize work in the same workspace; by default each conversation is isolated, and once a workspace resolver is passed in, conversations of the same project queue up and run serially. */
    private val workspaceOf: (R) -> String = conversationOf,
    private val resolveWorkspace: (String) -> String = { it },
    /** Number of phone seats, read fresh each time; called under the [PhoneSeats] lock, so it must be cheap and take no other locks. */
    seatCount: () -> Int = { 1 },
    private val create: (conversationId: String, goal: String) -> R,
) {
    private val running = mutableListOf<R>()
    private val queued = mutableListOf<R>()
    /** Slots for operating the phone at once, held by task ID ([keyOf]); released in [onEnded] when the task finishes. */
    val seats = PhoneSeats(seatCount)
    /** Callers still being migrated keep getting resources from here; actual ownership belongs to [resources]. */
    val clipLock get() = resources.clipboard
    val takeoverQueue get() = resources.takeoverQueue

    /**
     * [epoch] is the conversation's persistent generation at the moment of creation/enqueueing (the caller takes it from ConversationStore), stored along with the run ledger;
     * when the conversation is later deleted its generation goes up by one, so this run's write-back at the finish becomes stale and is not written back.
     */
    @Synchronized
    fun tryStart(conversationId: String, goal: String, queueInConversation: Boolean = false,
        channelPeer: ChannelPeer? = null, channelMessageId: String? = null,
        followUp: QueuedFollowUp? = null, epoch: Long = 0): StartResult<R> {
        if (channelMessageId != null) {
            val source = channelPeer?.withoutReplyReference()
            if (store.all().any {
                it.channelMessageId == channelMessageId && it.channelPeer?.withoutReplyReference() == source
            }) return StartResult.DuplicateChannelMessage
        }
        if (followUp != null && store.all().any { it.followUpId == followUp.id }) {
            followUps.remove(followUp.id)
            return StartResult.DuplicateFollowUp
        }
        val workspace = resolveWorkspace(conversationId)
        val sameConversation = byConversation(conversationId) != null
        if (sameConversation && !queueInConversation) {
            // Tapping send collided with a task finishing: put it back in the queue under the same lock, so the caller knows the next one is still queued
            followUp?.let { followUps.add(it) }
            return StartResult.AlreadyRunningInConversation
        }
        val sameWorkspaceActive = runs().any { workspaceOf(it) == workspace }
        val run = create(conversationId, goal)
        val record = StoredRun(RunId(keyOf(run)), conversationId, goal, RunPhase.Preparing,
            channelPeer = channelPeer, channelMessageId = channelMessageId, followUpId = followUp?.id, epoch = epoch)
        return if (!sameConversation && !sameWorkspaceActive && running.size < limit().max) {
            store.save(record)
            running += run
            StartResult.Started(run)
        } else {
            // The capacity queue also keeps the persistent queued item and only removes it at the actual markRunning; a process death leaves no unrecoverable gap.
            store.save(record.copy(phase = RunPhase.Queued))
            queued += run
            StartResult.Queued(run, queued.size)
        }
    }

    @Synchronized fun runs(): List<R> = running + queued
    @Synchronized fun running(): List<R> = running.toList()
    @Synchronized fun queued(): List<R> = queued.toList()
    @Synchronized fun isQueued(run: R): Boolean = queued.any { it === run }
    @Synchronized fun byConversation(id: String): R? = runs().firstOrNull { conversationOf(it) == id }
    @Synchronized fun byKey(key: String): R? = runs().firstOrNull { keyOf(it) == key }

    /**
     * Tasks holding or waiting for a phone seat (excluding [ignore]); ones that only chat and never touched the phone don't count.
     * The lock order is TaskCenter -> [PhoneSeats]; the seat side doesn't call back into here.
     */
    @Synchronized fun phoneUsers(ignore: R? = null): List<R> {
        val keys = seats.holders().toSet() + seats.waiting()
        return runs().filter { it !== ignore && keyOf(it) in keys }
    }

    /**
     * Task [owner] wants to open [pkg] on its own display: when nobody holds it, it holds it itself, or the holding task no longer uses it ([stillUsed] is false,
     * for example the app closed itself), take it and return true; otherwise another task is using it, so return false. Check and take happen under the same lock, so when two tasks open the same app at once only one succeeds.
     */
    @Synchronized
    fun reserve(pkg: String, owner: String, stillUsed: () -> Boolean): Boolean {
        return resources.reserveApp(pkg, owner, { byKey(it) != null }, stillUsed)
    }

    /** Whether task [owner] can take [pkg] right now (only checks, doesn't take; same rules as [reserve]). */
    @Synchronized
    fun appFree(pkg: String, owner: String, stillUsed: () -> Boolean): Boolean =
        resources.appFree(pkg, owner, { byKey(it) != null }, stillUsed)

    /**
     * Task [owner] waits for other tasks to release [pkg], for at most [timeoutMs] (see [ResourceScheduler.awaitApp]: tasks waiting on each other don't wait).
     * Waits suspended, without holding the lock here; whether a task is running is judged by the task list at the moment the wait starts.
     */
    suspend fun awaitApp(pkg: String, owner: String, timeoutMs: Long, free: suspend () -> Boolean): AppWait {
        val active = synchronized(this) { runs().map(keyOf).toSet() }
        return resources.awaitApp(pkg, owner, timeoutMs, { it in active }, free)
    }

    /** If still queued, remove it from the queue and return true (the caller records it as cancelled); if it has already started, return false and the task cancels itself. */
    @Synchronized
    fun cancelIfQueued(run: R): Boolean {
        if (queued.none { it === run }) return false
        val record = store.get(RunId(keyOf(run)))
        record?.let { store.save(it.copy(phase = RunPhase.Ended)) }
        record?.followUpId?.let(followUps::remove)
        return queued.removeAll { it === run }
    }

    /** A task ended (or was cancelled while queued); returns the tasks released from the queue as a result, which should start running. */
    @Synchronized
    fun onEnded(run: R): List<R> {
        if (queued.removeAll { it === run }) return emptyList()
        running.removeAll { it === run }
        resources.releaseOwner(keyOf(run))
        seats.release(keyOf(run))
        val started = mutableListOf<R>()
        while (queued.isNotEmpty() && running.size < limit().max) {
            val index = queued.indexOfFirst { candidate ->
                val conv = conversationOf(candidate)
                val ws = workspaceOf(candidate)
                running.none { conversationOf(it) == conv || workspaceOf(it) == ws } &&
                    queued.takeWhile { it !== candidate }.none {
                        conversationOf(it) == conv || workspaceOf(it) == ws
                    }
            }
            if (index < 0) break
            val next = queued.removeAt(index)
            running += next
            store.get(RunId(keyOf(next)))?.let { store.save(it.copy(phase = RunPhase.Preparing)) }
            started += next
        }
        return started
    }

    @Synchronized fun markRunning(run: R) {
        val record = store.get(RunId(keyOf(run)))
        record?.let { store.save(it.copy(phase = RunPhase.Running, roundInProgress = true)) }
        // Only at this point does the queued item's persistent lifecycle end; a crash before this is deduplicated by the run ledger and reported as interrupted.
        record?.followUpId?.let(followUps::remove)
    }

    /** The detailed record has been opened: the ledger only stores its ID, so after a process restart the events can be read to build the wrap-up note. */
    @Synchronized fun markRecord(run: R, recordId: String) {
        store.get(RunId(keyOf(run)))?.let { store.save(it.copy(recordId = recordId)) }
    }

    @Synchronized fun markResult(run: R, reply: String?, deliveryId: String? = null, successful: Boolean? = null) {
        store.get(RunId(keyOf(run)))?.let { store.save(it.copy(phase = RunPhase.Aftercare, reply = reply,
            deliveryId = deliveryId, runSucceeded = successful)) }
    }

    @Synchronized fun markDelivered(run: R) {
        store.get(RunId(keyOf(run)))?.let { store.save(it.copy(phase = RunPhase.Ended, roundInProgress = false)) }
    }

    /**
     * The user's own words received at the finish boundary that can no longer be injected into the original Run: if this conversation has no task at this moment, return true (the caller tries to start);
     * if it still has one, write to the persistent queue first and return false on success; on failure also return true, so the caller goes through the persistence retry with concurrency protection.
     * Check and keep happen under the same lock, so they can't slip past [onEnded].
     */
    @Synchronized fun deferOrStart(threadId: String, text: String, id: String, source: QueuedSource = QueuedSource.Fallback): Boolean {
        if (byConversation(threadId) == null) return true
        // On a write failure also hand it to startFollowUp for another try; tryStart blocks concurrency under the same lock, and an item not on disk is never reported as queued.
        return !followUps.add(QueuedFollowUp(id, threadId, text, System.currentTimeMillis(), source))
    }

    /** Before starting, make sure the queued item is persisted; a claimed item already in the ledger needs no rewrite. */
    @Synchronized fun persistFollowUp(item: QueuedFollowUp): Boolean {
        if (store.all().any { it.followUpId == item.id }) {
            followUps.remove(item.id)
            return true
        }
        return followUps.containsId(item.id) || followUps.add(item)
    }

    /** The next one for this conversation; only one, and only taken when its conversation has no task. */
    @Synchronized fun takeReady(conversationId: String? = null): List<QueuedFollowUp> {
        val started = store.all().mapNotNull { it.followUpId }.toSet()
        started.forEach(followUps::remove)
        return followUps.claimNext({ byConversation(it) == null }, conversationId) { it.id in started }
    }

    @Synchronized fun cancelFollowUp(id: String): Boolean = followUps.cancel(id) != null

}

/** Old name kept during the migration; existing callers and tests can move to TaskCenter gradually. */
typealias TaskRegistry<R> = TaskCenter<R>
