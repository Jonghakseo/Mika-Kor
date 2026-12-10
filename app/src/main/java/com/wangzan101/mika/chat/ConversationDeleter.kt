// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.CoroutineContext

/**
 * What deleting a conversation also affects: whether a task is running or queued (it will be stopped), how many scheduled tasks are bound to it (they are kept),
 * and, when it is a front desk conversation, how many child conversations its dispatches opened (they are kept and return to the conversation list after the delete).
 */
data class DeleteImpact(val runningTask: Boolean, val schedules: Int, val keptChildren: Int = 0)

/** Progress of a batch delete: [total] in all, [done] processed so far, of which [failed] were not deleted. */
data class DeleteBatch(val total: Int, val done: Int, val failed: Int) {
    /** All have been processed (whether or not they succeeded). */
    val finished: Boolean get() = done >= total
}

/**
 * Delete a conversation: stop its running and queued tasks and wait for them to wrap up (the turn stored during wrap-up is also deleted),
 * then delete the conversation record, then clean up its workspace (attachments, screens the user sent, files the task wrote).
 * Scheduled tasks have their own management page and are not deleted with the conversation history; the next trigger leaves a result again under the original conversation ID.
 * Run records (used for run statistics) are global and are not deleted.
 */
class ConversationDeleter(
    private val store: ConversationStore,
    /** Conversations with a task running or queued. */
    private val active: StateFlow<List<String>>,
    /** Stop all running and queued tasks of this conversation. */
    private val cancelTasks: (conversationId: String) -> Unit,
    /** IDs of the scheduled tasks bound to this conversation; only used for the notice before deleting, the plans themselves are kept. */
    private val schedulesOf: (conversationId: String) -> List<String>,
    /** Delete this conversation's workspace. */
    private val deleteWorkspace: suspend (conversationId: String) -> Unit,
    /** After stopping the task, wait at most this long for it to wrap up; after that, delete anyway. */
    private val stopWaitMs: Long = 15_000,
    /** Where scheduled tasks and conversation records are read and written. */
    private val io: CoroutineContext = Dispatchers.IO,
    private val forgetRemoteTasks: (String) -> Unit = {},
    private val isSharedWorkspace: (String) -> Boolean = { store.projectId(it) != null },
    private val onDeleted: suspend (String) -> Unit = {},
) {
    fun impact(conversationId: String): DeleteImpact =
        DeleteImpact(conversationId in active.value, runCatching { schedulesOf(conversationId).size }.getOrDefault(0),
            runCatching { store.deskChildren(conversationId).size }.getOrDefault(0))

    suspend fun delete(conversationId: String) {
        if (conversationId in active.value) {
            cancelTasks(conversationId)
            withTimeoutOrNull(stopWaitMs) { active.first { conversationId !in it } }
        }
        val sharedWorkspace = withContext(io) {
            val shared = isSharedWorkspace(conversationId)
            forgetRemoteTasks(conversationId)
            store.delete(conversationId)
            shared
        }
        // Only clean up standalone attachments after history is removed; shared project workspaces stay intact.
        if (!sharedWorkspace) {
            try { deleteWorkspace(conversationId) } catch (e: CancellationException) { throw e } catch (e: Exception) { }
        }
        try { onDeleted(conversationId) } catch (e: CancellationException) { throw e } catch (e: Exception) { }
    }
}
