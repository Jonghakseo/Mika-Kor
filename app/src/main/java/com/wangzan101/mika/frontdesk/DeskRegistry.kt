// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.frontdesk

import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.chat.AndroidBranchWorkspace
import com.wangzan101.mika.chat.ConversationStore
import com.wangzan101.mika.chat.RetryAttachmentStatus
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.frontdesk.DESK_LINE_MAX_CHARS
import com.wangzan101.mika.core.frontdesk.DeskBackground
import com.wangzan101.mika.core.frontdesk.DeskLedger
import com.wangzan101.mika.core.frontdesk.DeskSink
import com.wangzan101.mika.core.frontdesk.DeskTaskEntry
import com.wangzan101.mika.core.frontdesk.DeskTaskPort
import com.wangzan101.mika.core.frontdesk.DeskToolExecutor
import com.wangzan101.mika.core.frontdesk.DeskWords
import com.wangzan101.mika.core.frontdesk.FrontDesk
import com.wangzan101.mika.core.frontdesk.ReportPolicy
import com.wangzan101.mika.core.frontdesk.deskBackground
import com.wangzan101.mika.core.model.takeWhole
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.miniapp.MiniApps
import com.wangzan101.mika.task.SteerNote
import com.wangzan101.mika.task.SteerState
import com.wangzan101.mika.task.TaskRun
import com.wangzan101.mika.task.TaskService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.coroutines.CoroutineContext

/** Copies the files in inbox/ of the workspace of front desk conversation [parent] into child conversation [child], and returns what was copied as (sandbox path, byte count). */
internal suspend fun carryInboxFiles(workspace: AndroidBranchWorkspace, parent: String, child: String): List<Pair<String, Long>> =
    workspace.copyWholeInbox(parent, child)
        .filter { it.status == RetryAttachmentStatus.COPIED && it.sizeBytes != null }
        .map { it.path to it.sizeBytes!! }

/**
 * One resident front desk per conversation, built lazily by conversation ID: when it is built, it picks up the tasks dispatched earlier from the `deskTasks` recorded in the conversation.
 * Each entry point (chat screen, voice call...) gets the same front desk from here, plus its tool executor and the background before each model call; when the conversation is deleted, its front desk is shut down with it.
 * Each front desk runs in its own [SupervisorJob] scope, so an error in one front desk's coroutine does not affect the others.
 */
class DeskRegistry(
    private val conversations: ConversationStore,
    private val tasks: DeskTaskPort,
    private val sink: DeskSink,
    private val memory: suspend (String) -> String?,
    /** The user's mini apps, one line each with name and use (ordered by the user's message); null when there are none or the master switch is off. */
    private val miniApps: suspend (String) -> String? = { null },
    private val clock: () -> Long = System::currentTimeMillis,
    context: CoroutineContext = Dispatchers.Default,
) {
    constructor(app: MikaApp) : this(app, CoroutineScope(SupervisorJob() + Dispatchers.Default))

    private constructor(app: MikaApp, scope: CoroutineScope) : this(
        app.conversations,
        AppDeskTaskPort(
            app.conversations,
            app.taskState.runs.map { list -> list.map { TaskRunDesk(app, it) } },
            { app.taskState.runs.value.map { TaskRunDesk(app, it) } },
            { words, child, brief -> TaskService.start(app, words, child, brief = brief) },
            // Cap on total tasks: set by device when the process starts, and the task service publishes it again each time it decides to start or queue, so both sides look at the same number (phone seats count separately).
            { app.taskState.parallelLimit.value.max },
            scope,
            { tr(R.string.desk_task_not_started) },
            { tr(R.string.task_interrupted) },
            carryFiles = { parent, child -> runBlocking { carryInboxFiles(AndroidBranchWorkspace(app), parent, child) } },
            projectOf = app.workspaceResolver::projectIdOf,
        ),
        DeskNotifier(app.conversations) { DeskNotifier.post(app, it) },
        AppDeskMemory(
            { app.memory.settings().switches.value.useMemory },
            { app.memory.store().let { it.reloadIfNeeded(); it.items.value } },
        )::recall,
        miniApps = { said -> withContext(Dispatchers.IO) { MiniApps.get(app).deskIndex(said) } },
    )

    private val root = SupervisorJob()
    private val scope = CoroutineScope(root + context)

    private class Desk(val desk: FrontDesk, val ledger: DeskLedger, val scope: CoroutineScope)

    private val desks = HashMap<String, Desk>()

    init {
        scope.launch { conversations.deletions.collect(::forget) }
    }

    /** This conversation's front desk; built the first time it is asked for, picking up the tasks recorded in the conversation. */
    fun desk(conversationId: String): FrontDesk = entry(conversationId).desk

    /**
     * Front desk tool executor for one entry point: it shares the ledger with the front desk, and tasks it dispatches are handed to the front desk to follow.
     * [words] is given by the entry point (it checks that a passage really is something the user said in this entry point and returns the whole sentence it is in).
     */
    fun executor(conversationId: String, words: DeskWords): DeskToolExecutor {
        val entry = entry(conversationId)
        return DeskToolExecutor(tasks, entry.ledger, words, clock, conversationId) { entry.desk.track(it.taskId, it.title) }
    }

    /** The background prepared for the front desk before each model call: this conversation's task board, memories relevant to this message, and the user's mini apps. */
    fun background(conversationId: String): DeskBackground =
        deskBackground({ desk(conversationId).active.value }, memory, miniApps)

    /**
     * When run [runKey] finishes with [end], whether some front desk is following this run right now and will tell this outcome (in the chat when the page is open,
     * through a catch-all notification when it isn't). If so, the front desk is the only voice and the task no longer posts its own "Task done".
     * Does not count: another run started directly in the child conversation (the port isn't following it), the front desk conversation deleted (front desk shut down), not picked up again after a process restart,
     * cancelled by the user (the front desk says nothing), not finished yet.
     */
    fun reportsEnding(runKey: String, end: TaskState): Boolean {
        if (end !is TaskState.Terminal || !ReportPolicy.saysEnding(end)) return false
        val taskId = tasks.followedTaskOf(runKey) ?: return false
        return synchronized(desks) { desks.values.any { it.desk.tracks(taskId) } }
    }

    /** The conversation was deleted: shut down its front desk (background tasks are not touched). */
    fun forget(conversationId: String) {
        val removed = synchronized(desks) { desks.remove(conversationId) } ?: return
        removed.scope.cancel()
    }

    private fun entry(conversationId: String): Desk {
        synchronized(desks) { desks[conversationId]?.let { return it } }
        val restored = restoredEntries(conversationId)
        val entry = synchronized(desks) {
            // When two entry points ask at the same time, only the one put in first is kept.
            desks[conversationId]?.let { return it }
            val deskScope = CoroutineScope(scope.coroutineContext + SupervisorJob(root))
            val ledger = DeskLedger()
            Desk(FrontDesk(conversationId, deskScope, tasks, ledger, ReportPolicy(clock), sink, clock), ledger, deskScope)
                .also { desks[conversationId] = it }
        }
        // Picking up reads child conversations, so it does not hold this lock; picking up can be repeated, and the entry point that got the front desk first is not affected.
        entry.desk.restore(restored)
        return entry
    }

    /**
     * Tasks dispatched by the front desk as recorded in the conversation (in order of first appearance). The title is the child conversation's title, or else its first message,
     * or else what the user said in the turn that dispatched it; the user's own words are the child conversation's first message.
     */
    private fun restoredEntries(conversationId: String): List<DeskTaskEntry> {
        val firstSeen = LinkedHashMap<String, com.wangzan101.mika.core.agent.Turn>()
        for (turn in conversations.turns(conversationId)) for (id in turn.deskTasks) firstSeen.putIfAbsent(id, turn)
        return firstSeen.map { (child, parentTurn) ->
            val first = conversations.turns(child).firstOrNull()
            val words = first?.userText.orEmpty()
            val title = (conversations.title(child) ?: words.ifBlank { parentTurn.userText }).takeWhole(DESK_LINE_MAX_CHARS)
            DeskTaskEntry(child, title, words, first?.atMs ?: parentTurn.atMs ?: 0L)
        }
    }

}

/**
 * Adds a message to a running task through local steering: it counts as accepted when the inbox takes it (brought along on the next step) or it is turned into the next thing after the task finishes;
 * it counts as not accepted only when the task has stopped, the message was dropped, or it was never recorded. Remote append is not used: that path requires the task to carry an external MCP ID, which subtasks dispatched by the front desk do not have.
 */
internal fun steerLocally(words: String, steer: (text: String, messageId: String) -> Unit, notes: () -> List<SteerNote>): Boolean {
    val id = UUID.randomUUID().toString()
    steer(words, id)
    return when (notes().firstOrNull { it.id == id }?.state) {
        null, SteerState.Cancelled, SteerState.Withdrawn -> false
        else -> true
    }
}

/** A task in the task service, for the front desk port. */
private class TaskRunDesk(private val app: MikaApp, private val run: TaskRun) : DeskRun {
    override val conversationId: String get() = run.conversationId
    override val key: String get() = run.key
    override val state: StateFlow<TaskState> get() = run.state
    override fun steer(words: String): Boolean = steerLocally(words, run::steer) { run.steers.value }
    override fun answer(words: String) = TaskService.answer(app, words, run.key)
    override fun cancel() = TaskService.cancel(app, run.key)
}
