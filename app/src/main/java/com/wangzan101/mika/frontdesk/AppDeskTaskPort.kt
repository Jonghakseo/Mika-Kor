// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.frontdesk

import com.wangzan101.mika.chat.ConversationStore
import com.wangzan101.mika.core.agent.AttachmentLines
import com.wangzan101.mika.core.agent.FailKind
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.agent.Turn
import com.wangzan101.mika.core.frontdesk.DeskTaskPort
import com.wangzan101.mika.core.frontdesk.DispatchOutcome
import com.wangzan101.mika.core.model.takeWhole
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The note the front desk adds for the background is at most this many characters, truncated beyond that (the note is only a supplement and should not run much longer than the user's own words). */
const val DESK_NOTE_MAX_CHARS = 1_000

/** Front desk attachments carried into the child conversation are listed under this line in the note. */
internal const val CARRIED_FILES = "用户之前在对话里发过的文件,已放进工作区:"

/** A dispatched task not yet registered in the task service after this long (service not up, blocked) is treated as not started. */
const val DESK_START_TIMEOUT_MS = 60_000L

/** A background task running or queued, as the port sees it; in the product it wraps [com.wangzan101.mika.task.TaskRun]. */
interface DeskRun {
    val conversationId: String
    /** This run's ID in the task service; runs started one after another in the same child conversation each have a different one. */
    val key: String
    val state: StateFlow<TaskState>

    /** Add a message from the user; returns true when the task accepted it. */
    fun steer(words: String): Boolean
    fun answer(words: String)
    fun cancel()
}

/**
 * The front desk's task port: each job opens a new child conversation (under the front desk conversation) and hands the user's own words and the front desk note separately to the task service;
 * the task ID is the child conversation ID. A new child conversation never has a task, so the service starts it as a new task or queues it, and the note is not dropped as a steer.
 *
 * The task service registers tasks asynchronously, so the state of each job is held separately here: Idle at first, following the task's state once registered, stopping when it finishes;
 * if it is never registered within [startTimeoutMs], it is recorded as not started. For child conversations picked up again when a conversation is reopened, those whose task is still there follow it; those whose task is gone get a terminal state from the outcome recorded in the child conversation's last turn,
 * and those without even a recorded outcome (the process died midway) are recorded as interrupted ([interrupted]) right away, without waiting for registration and without taking a parallel slot.
 *
 * [runs]/[current] are the tasks currently running and queued in the task service (queued ones in order), [start] hands to the task service, [parallelLimit] is how many can run at once right now (the total task limit, not the number of phone seats).
 */
class AppDeskTaskPort(
    private val conversations: ConversationStore,
    private val runs: Flow<List<DeskRun>>,
    private val current: () -> List<DeskRun>,
    private val start: (words: String, conversationId: String, brief: String?) -> Unit,
    private val parallelLimit: () -> Int,
    private val scope: CoroutineScope,
    private val notStarted: () -> String,
    private val interrupted: () -> String,
    private val startTimeoutMs: Long = DESK_START_TIMEOUT_MS,
    /** Copy the files the user sent in the front desk conversation's workspace into the child conversation; returns the placed (sandbox path, byte count). */
    private val carryFiles: (parent: String, child: String) -> List<Pair<String, Long>> = { _, _ -> emptyList() },
    /** The project the front desk conversation belongs to (bound, or chosen in the draft); the child conversation joins the same project and uses the same shared workspace. */
    private val projectOf: (conversation: String) -> String? = conversations::projectId,
) : DeskTaskPort {
    /** [adopted]: not dispatched here, but picked up again when a conversation was reopened; whether it is in the service depends only on the service's copy, and it is not treated as a just-dispatched placeholder. */
    private class Followed(val state: MutableStateFlow<TaskState>, val queuedAt: Int?, val adopted: Boolean = false) {
        /** Already seen in the task service. */
        @Volatile var seen = false
        /** Which run is followed (only known after it registers in the task service); runs started later in the child conversation are not it. */
        @Volatile var runKey: String? = null
    }

    private val followed = HashMap<String, Followed>()

    /** Files the user sent earlier in the front desk conversation are also put into the child conversation and listed after the note, so the background task can open them directly. */
    override fun dispatch(words: String, note: String, parentConversation: String): DispatchOutcome {
        val child = openChild(parentConversation)
        val files = runCatching { carryFiles(parentConversation, child) }.getOrDefault(emptyList())
        return startIn(child, words, note, files)
    }

    /** While files are being put into the child conversation's workspace this lock is not held (copying may take a while); only once they are in place does it start or queue according to the parallel situation at that moment. */
    override suspend fun dispatchWithFiles(parentConversation: String, prepare: suspend (child: String) -> String?): DispatchOutcome {
        val child = openChild(parentConversation)
        val words = try {
            prepare(child)
        } catch (e: CancellationException) {
            runCatching { conversations.delete(child) }
            throw e
        } catch (e: Exception) {
            runCatching { conversations.delete(child) }
            return DispatchOutcome.Failed(e.message ?: e::class.simpleName ?: "prepare_failed")
        }
        if (words.isNullOrBlank()) {
            runCatching { conversations.delete(child) }
            return DispatchOutcome.Failed("files_not_ready")
        }
        return startIn(child, words, "")
    }

    /**
     * Open a new child conversation under the front desk conversation [parentConversation]. When the front desk conversation is in a project, the child is bound to that project too (as with branches),
     * so the task runs in the project's shared workspace and the parent conversation sees changed files directly; then the two attachment-copy paths have the same source and target workspace, so they only check and don't copy.
     */
    private fun openChild(parentConversation: String): String =
        conversations.newConversation().also { child ->
            conversations.setDeskParent(child, parentConversation)
            runCatching { projectOf(parentConversation) }.getOrNull()?.let { conversations.setProject(child, it) }
        }

    /** Start (or queue) this job in child conversation [child]; delete the child conversation if it was not handed to the task service. */
    @Synchronized
    private fun startIn(child: String, words: String, note: String, files: List<Pair<String, Long>> = emptyList()): DispatchOutcome {
        val outcome = predict(child)
        val entry = Followed(MutableStateFlow(TaskState.Idle), (outcome as? DispatchOutcome.Queued)?.position)
        followed[child] = entry
        try {
            val carried = if (files.isEmpty()) "" else AttachmentLines.composeBytes(CARRIED_FILES, files)
            start(words, child, listOf(note.trim().takeWhole(DESK_NOTE_MAX_CHARS), carried).filter { it.isNotBlank() }.joinToString("\n\n").ifBlank { null })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            followed.remove(child)
            runCatching { conversations.delete(child) }
            return DispatchOutcome.Failed(e.message ?: e::class.simpleName ?: "start_failed")
        }
        mirror(child, entry)
        return outcome
    }

    /** Predict by the task service's rules: if the running ones (including those just dispatched here and not yet registered) are below the limit, start; otherwise queue after those already queued. */
    private fun predict(child: String): DispatchOutcome {
        val live = current()
        val unseen = followed.values.filter { !it.adopted && !it.seen && it.state.value !is TaskState.Terminal }
        val running = live.count { !it.queued() && it.state.value !is TaskState.Terminal } + unseen.count { it.queuedAt == null }
        val queued = live.count { it.queued() } + unseen.count { it.queuedAt != null }
        return if (running < parallelLimit().coerceAtLeast(1)) DispatchOutcome.Started(child)
        else DispatchOutcome.Queued(child, queued + 1)
    }

    @Synchronized
    override fun state(taskId: String): StateFlow<TaskState>? {
        followed[taskId]?.let { return it.state.asStateFlow() }
        // Not dispatched here: only accept child conversations under some front desk conversation (picked up again when a conversation is reopened).
        if (conversations.deskParent(taskId) == null) return null
        val live = current().firstOrNull { it.conversationId == taskId }
        val initial = live?.state?.value ?: ended(taskId) ?: TaskState.Failed(interrupted(), FailKind.Interrupted)
        val entry = Followed(MutableStateFlow(initial), null, adopted = true)
        entry.runKey = live?.key
        followed[taskId] = entry
        if (initial !is TaskState.Terminal) mirror(taskId, entry, live)
        return entry.state.asStateFlow()
    }

    @Synchronized
    override fun followedTaskOf(runKey: String): String? = followed.entries.firstOrNull { it.value.runKey == runKey }?.key

    override fun queuePosition(taskId: String): Int? {
        val live = current()
        val run = live.firstOrNull { it.conversationId == taskId }
        if (run != null) {
            if (!run.queued()) return null
            return live.filter { it.queued() }.indexOfFirst { it.conversationId == taskId } + 1
        }
        val entry = synchronized(this) { followed[taskId] } ?: return null
        return entry.queuedAt?.takeIf { !entry.seen && entry.state.value !is TaskState.Terminal }
    }

    override fun steer(taskId: String, words: String): Boolean {
        val run = live(taskId) ?: return false
        if (run.state.value !is TaskState.Running) return false
        return run.steer(words)
    }

    override fun answer(taskId: String, words: String): Boolean {
        val run = live(taskId) ?: return false
        if (run.state.value !is TaskState.WaitingInput) return false
        run.answer(words)
        return true
    }

    override fun cancel(taskId: String): Boolean {
        val run = live(taskId) ?: return false
        if (run.state.value is TaskState.Terminal) return false
        run.cancel()
        return true
    }

    @Synchronized
    private fun live(taskId: String): DeskRun? {
        val entry = followed[taskId] ?: return null
        if (entry.state.value is TaskState.Terminal) return null
        val runKey = entry.runKey ?: return null
        return current().firstOrNull { it.conversationId == taskId && it.key == runKey }
    }

    /** Wait for the task to register in the service, then follow its state, stopping when it finishes; if it never registers, use the outcome recorded in the child conversation, and record it as not started if there is none. */
    private fun mirror(child: String, entry: Followed, adoptedRun: DeskRun? = null) {
        scope.launch {
            val run = adoptedRun ?: withTimeoutOrNull(startTimeoutMs) {
                runs.mapNotNull { list -> list.firstOrNull { it.conversationId == child } }.first()
            }
            if (run == null) {
                entry.state.value = ended(child) ?: TaskState.Failed(notStarted(), FailKind.Environment)
                return@launch
            }
            entry.runKey = run.key
            entry.seen = true
            run.state.transformWhile { emit(it); it !is TaskState.Terminal }.collect { entry.state.value = it }
        }
    }

    /** The outcome recorded in the child conversation's last turn; null when no turn has been recorded yet. Turns don't store the failure source, so failures are always recorded as runtime environment. */
    private fun ended(child: String): TaskState.Terminal? {
        val last: Turn = conversations.turns(child).lastOrNull { it.userText.isNotBlank() } ?: return null
        return when (last.status) {
            "succeeded" -> TaskState.Succeeded(last.outcome)
            "unverified" -> TaskState.Succeeded(last.outcome, verified = false, note = last.note)
            "cancelled" -> TaskState.Cancelled
            else -> TaskState.Failed(last.outcome, FailKind.Environment)
        }
    }

    private fun DeskRun.queued(): Boolean = (state.value as? TaskState.Held)?.reason?.queued == true
}
