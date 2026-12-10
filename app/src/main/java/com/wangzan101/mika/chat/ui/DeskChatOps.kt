// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat.ui

import com.wangzan101.mika.R
import com.wangzan101.mika.chat.BranchWorkspace
import com.wangzan101.mika.chat.RetryAttachmentStatus
import com.wangzan101.mika.chat.SharedFile
import com.wangzan101.mika.core.agent.DeskTurn
import com.wangzan101.mika.core.agent.Turn
import com.wangzan101.mika.core.agent.UserWords
import com.wangzan101.mika.core.frontdesk.DESK_RESULT_MAX_CHARS
import com.wangzan101.mika.core.frontdesk.DeskBrain
import com.wangzan101.mika.core.frontdesk.DeskEvent
import com.wangzan101.mika.core.frontdesk.DeskReport
import com.wangzan101.mika.core.frontdesk.DeskSurface
import com.wangzan101.mika.core.frontdesk.DeskToolExecutor
import com.wangzan101.mika.core.frontdesk.DeskTools
import com.wangzan101.mika.core.frontdesk.DeskWords
import com.wangzan101.mika.core.frontdesk.FrontDesk
import com.wangzan101.mika.core.frontdesk.ReplyContext
import com.wangzan101.mika.frontdesk.DeskNotifier
import com.wangzan101.mika.frontdesk.TaskOutput
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.settings.ModelChoice
import com.wangzan101.mika.settings.Problem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** The three things the chat screen needs to connect to the front desk, assembled by the app and replaced with fakes in tests. */
class DeskChatDeps(
    /** The resident front desk of this conversation; the first request reads the conversation record, so call it on io. */
    val desk: (conversationId: String) -> FrontDesk,
    /** Front desk tool executor for the chat screen; [DeskWords] is given by the chat screen (checks the text really is something the user typed in this conversation, and hands over the whole sentence it is in). */
    val executor: (conversationId: String, words: DeskWords) -> DeskToolExecutor,
    /**
     * Builds a new text front desk for this conversation with the model in the settings at this moment; null when no model is configured (sending is blocked and the user is guided to model settings).
     * A new one is built every turn (reply, report), so after the model is changed in settings, the next message uses the new one.
     */
    val brain: (conversationId: String, mainOverride: ModelChoice?) -> DeskBrain?,
    /** Titles a conversation that has no title and no saved turn yet from its first message (see [com.wangzan101.mika.chat.ConversationTitler.ensure]). */
    val title: suspend (conversationId: String, first: String) -> Unit = { _, _ -> },
)

/**
 * The layer between the chat screen and the front desk, following the conversation on screen: collects this conversation's task board (the cards and the "On it" bar follow it);
 * while the page is open it connects this conversation's front desk and background reports are spoken from here; when the page is not shown it does not connect, reports go to the catch-all (written back to the conversation, notification sent), and no extra throttling is done here.
 */
internal class ChatDesk(private val vm: ChatViewModel, private val session: ChatSession, private val deps: DeskChatDeps) {
    private val _ui = session._ui
    private val lines = HashMap<String, DeskChatOps>()
    private val shown = MutableStateFlow(false)
    private val children = ConcurrentHashMap<String, Boolean>()

    /** Whether the chat screen is on screen (the UI reports it by lifecycle); not shown by default, so all reports go to the catch-all. */
    fun pageShown(value: Boolean) {
        shown.value = value
    }

    /** The page is open and this conversation is the one on screen. */
    fun showing(conversationId: String) = shown.value && _ui.value.conversationId == conversationId

    /**
     * This conversation is handled by the front desk. Conversations of subtasks the front desk dispatched ([com.wangzan101.mika.chat.ConversationStore.deskParent]) do not get a front desk of their own:
     * text typed there still goes straight to its task as before (steer while running, answer while it waits for an answer, start a new one when idle). A new conversation without an ID yet is handled by the front desk.
     * Whether it is a child conversation is settled at dispatch, so it is recorded once.
     */
    fun handles(conversationId: String?): Boolean =
        conversationId == null || !children.getOrPut(conversationId) { vm.store.deskParent(conversationId) != null }

    /** The front desk entry point of this conversation; always the same one for the same conversation (it remembers what this conversation's front desk has said). */
    fun line(conversationId: String): DeskChatOps = synchronized(lines) {
        lines.getOrPut(conversationId) { DeskChatOps(conversationId, vm, session, deps, this) }
    }

    /** An option was tapped on the question card: the words go straight back to task [taskId] dispatched by the conversation on screen, without going through the front desk model. */
    fun answer(taskId: String, words: String) {
        val id = _ui.value.conversationId ?: return
        vm.scope.launch(vm.io) { deps.desk(id).answer(taskId, words) }
    }

    /** Stop was tapped on the progress bar or a question card: stop task [taskId] dispatched by the conversation on screen. */
    fun cancel(taskId: String) {
        val id = _ui.value.conversationId ?: return
        vm.scope.launch(vm.io) { deps.desk(id).cancel(taskId) }
    }

    /** Stop button of the composer: stops the front desk's unfinished reply in the conversation on screen, and every task it dispatched that is still running. */
    fun stopAll() {
        val id = _ui.value.conversationId ?: return
        line(id).stopReplies()
        _ui.value.deskTasks.forEach { cancel(it.taskId) }
    }

    fun start() {
        vm.scope.launch {
            combine(_ui.map { it.conversationId }.distinctUntilChanged(), shown) { id, s -> id to s }
                .distinctUntilChanged()
                .collectLatest { (id, s) -> if (id != null) follow(id, s) }
        }
        // The conversation was deleted: drop its front desk entry point too (the front desk itself is removed by the front desk registry; background tasks are not touched)
        vm.scope.launch { vm.store.deletions.collect { id -> synchronized(lines) { lines.remove(id) }; children.remove(id) } }
    }

    private suspend fun follow(id: String, attach: Boolean) = coroutineScope {
        // Conversations of subtasks get no front desk built and none connected
        if (!withContext(vm.io) { handles(id) }) return@coroutineScope
        val desk = withContext(vm.io) { deps.desk(id) }
        val surface = line(id)
        var handle: AutoCloseable? = null
        try {
            // Connect the front desk only while the page is open; do not grab it while another entry point (a call, for example) is connected, and reconnect once that one disconnects and it is free
            if (attach) launch { desk.attached.collect { if (it == null) handle = desk.attach(surface) } }
            // Watch it together with the UI state: when switching conversations rebuilds the UI the task board is cleared, so it must be restored even if the ID did not change
            combine(desk.active, _ui) { views, _ -> views }.collect { views ->
                _ui.update { if (it.conversationId == id && it.deskTasks != views) it.copy(deskTasks = views) else it }
            }
        } finally {
            handle?.close()
        }
    }
}

/**
 * The front desk of one conversation on the chat screen: text the user types goes to this conversation's text front desk, and its reply streams piece by piece into that question-and-answer ([Exchange.deskReply]);
 * dispatched tasks show as cards under the same turn ([Exchange.deskTasks]); each turn is saved as a turn with `status = desk`, carrying the tasks dispatched in that turn.
 * When there is a background change worth saying and the page is showing this conversation, the front desk says one line, saved as a `desk_report` row; when the page is not shown it returns false and leaves it to the catch-all.
 *
 * Replies and reports come one at a time (the next reply only after the previous one finishes): while the front desk is still replying the composer can still send, sent messages queue behind, and dispatches are not lost to talking over each other.
 * The user's own words the front desk hands to the background are checked: accepted only if the user said them in this conversation (this message or an earlier one, whole or a part), and the whole message is what goes to the background;
 * cancelling only accepts the message currently being replied to. A report turn is not started by the user, so the front desk's tools accept no user's own words at all (it can only tell the user things).
 *
 * The front desk follows the conversation: every turn builds a new front desk with the model at this moment, primed with the turns saved in this conversation (the same path as when a call opens),
 * so turns written in from a call, reports written by the catch-all while the page was not shown, and a model changed in settings are all accounted for by the next message; what was said in a call also counts as the user's own words.
 * A message with attachments does not go through the front desk model and is dispatched directly as a new task ([sendFiles]).
 */
internal class DeskChatOps(
    private val conversationId: String,
    private val vm: ChatViewModel,
    session: ChatSession,
    private val deps: DeskChatDeps,
    private val page: ChatDesk,
) : DeskSurface {
    private val _ui = session._ui
    private val turns = Mutex()
    private var executor: DeskToolExecutor? = null

    /** Executor for report turns: accepts no user's own words (see [DeskWords.None]). */
    private var reportExecutor: DeskToolExecutor? = null

    /** What the user said in this conversation: what was saved (reread before each turn, including what was said in calls) and what was sent since this opening. */
    private val said = CopyOnWriteArrayList<String>()

    /** The message the front desk is replying to right now (the part the user said); null when not replying. Cancelling only accepts this one. */
    @Volatile private var current: String? = null

    /** Unfinished replies (including reports and queued replies) and attachment dispatches; the composer's stop button stops them all. */
    private val replies = java.util.concurrent.ConcurrentHashMap.newKeySet<Job>()

    private class Stopped : CancellationException("Chat stopped")

    /** Stops the front desk work of this conversation without cancelling the resident front desk's report delivery loop. */
    fun stopReplies() { replies.toList().forEach { it.cancel(Stopped()) } }

    private fun <T : Job> tracked(job: T): T = job.also {
        replies += job
        job.invokeOnCompletion { replies -= job }
    }

    /** Attachments still being imported into the current conversation and not yet dispatched to a subtask also belong to this send. */
    fun trackAttachmentImport(job: Job) { tracked(job) }

    /** Whether this entry point has done the titling. */
    @Volatile private var named = false

    /** The chat screen's check of the user's own words for the executor: which message the user said contains it (the message being replied to first, then from newest to oldest, by [DeskWords.matches]); hands over that whole message. */
    private val words = object : DeskWords {
        override fun said(fragment: String): String? {
            current?.takeIf { DeskWords.matches(it, fragment) }?.let { return it }
            return said.lastOrNull { DeskWords.matches(it, fragment) }
        }

        override fun saidNow(fragment: String): String? = current?.takeIf { DeskWords.matches(it, fragment) }
    }

    /**
     * Hands [text] (with the quote already included) to the front desk: adds a user bubble and "Thinking" right away, and the reply streams in in the background.
     * Not sent when no model is configured: blocked in the UI with guidance to model settings, returns false.
     * The [beforeSend] of an edit-and-resend runs after the model for this send is found; if truncating the old turns fails, nothing is sent either.
     */
    fun send(
        text: String,
        editHistory: List<String> = emptyList(),
        beforeSend: (() -> Boolean)? = null,
    ): Boolean {
        val brain = deps.brain(conversationId, vm.effectiveMainModelChoice(conversationId))
        if (brain == null) {
            _ui.update { it.copy(blocked = listOf(Problem.NoModel)) }
            return false
        }
        if (beforeSend?.invoke() == false) return false
        remember(text)
        vm.flushPendingMainModel(conversationId)
        name(text)
        val runId = newRunId()
        val startedAt = vm.clock()
        val row = Exchange(
            text,
            emptyList(),
            ExchangeStatus.Working,
            live = true,
            runId = runId,
            startedAt = startedAt,
            deskReply = "",
            editHistory = editHistory,
        )
        _ui.update {
            if (it.conversationId != null && it.conversationId != conversationId) it
            else it.copy(conversationId = conversationId, exchanges = it.exchanges + row, blocked = null)
        }
        val job = vm.scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val replyContext = currentCoroutineContext()
            // Take a place in the queue in send order first; stop cancels only the reply, not the place waiting to be saved.
            withContext(NonCancellable) {
                turns.withLock {
                    var answering = false
                    try {
                        // The model still runs in the original cancellable context.
                        withContext(replyContext) {
                            answering = true
                            answer(brain, text, runId, startedAt)
                        }
                    } catch (e: CancellationException) {
                        if (!answering) {
                            persist(Turn(text, "", DeskTurn.STATUS, runId = runId, atMs = startedAt))
                        }
                        throw e
                    }
                }
            }
        }
        replies += job
        job.invokeOnCompletion { cause ->
            replies -= job
            // A message stopped while queued, before its reply started: this turn is wrapped up too instead of spinning forever
            if (cause != null) update(runId) { if (it.status == ExchangeStatus.Working) it.copy(status = ExchangeStatus.Done(it.deskReply.orEmpty(), null)) else it }
        }
        return true
    }

    /**
     * A message sent with attachments: [goal] is [text] plus the file lines, and the files are already in this conversation's workspace (the bubble and "ask again" look there).
     * It does not go through the front desk model (the front desk tools take no files) and is dispatched directly as a new background task: the files are copied into its child conversation and the card shows under this turn.
     * Same whether or not a task is running; the composer does not become busy because of it. [title] is the title on the card.
     */
    fun sendFiles(text: String, goal: String, files: List<Pair<String, Long>>, title: String, editHistory: List<String> = emptyList()) {
        val typed = remember(text)
        vm.flushPendingMainModel(conversationId)
        name(text)
        val runId = newRunId()
        val startedAt = vm.clock()
        val row = Exchange(goal, emptyList(), ExchangeStatus.Working, live = true, runId = runId, startedAt = startedAt, deskReply = "",
            editHistory = editHistory)
        _ui.update {
            if (it.conversationId != null && it.conversationId != conversationId) it
            else it.copy(conversationId = conversationId, exchanges = it.exchanges + row, blocked = null)
        }
        // Enter the protection of finally before send returns, so tapping stop right after still saves the user's message.
        tracked(vm.scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var tasks = emptyList<String>()
            var failure: String? = null
            try {
                currentCoroutineContext().ensureActive()
                val result = try {
                    executor(words).dispatchWithFiles(typed, title) { child -> copyFiles(child, files)?.let { ChatReduce.withAttachments(text, it) } }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                val status = result?.string("status")
                val taskId = result?.string("task_id")?.takeIf { status == "started" || status == "queued" }
                failure = if (taskId == null) result?.string("reason") ?: status ?: "dispatch_error" else null
                tasks = listOfNotNull(taskId)
            } finally {
                withContext(NonCancellable) {
                    update(runId) { it.copy(deskTasks = tasks, status = failure?.let(ExchangeStatus::Failed) ?: ExchangeStatus.Done("", null)) }
                    // Stopping attachment preparation must wrap up too; task IDs already dispatched must not be lost while waiting for the reply lock.
                    turns.withLock { persist(Turn(goal, "", DeskTurn.STATUS, note = failure, runId = runId, atMs = startedAt, deskTasks = tasks)) }
                }
            }
        })
    }

    /**
     * Copies files from this conversation's workspace into the workspace of child conversation [child]; if any one fails to copy, nothing is dispatched (returns null).
     * These files were accepted at import under the per-file limit, so the total allowance is at least the sum of their sizes at import; when that sum is below the default total, the remaining allowance still goes to copying the other past attachments.
     */
    private suspend fun copyFiles(child: String, files: List<Pair<String, Long>>): List<Pair<String, Long>>? {
        val workspace = vm.branchWorkspace ?: return null
        val maxBytes = maxOf(BranchWorkspace.DEFAULT_MAX_BYTES, files.sumOf { it.second })
        val copied = workspace.copyInboxForRetry(conversationId, child, files.map { it.first }, maxBytes)
        if (copied.size != files.size || copied.any { it.status != RetryAttachmentStatus.COPIED || it.sizeBytes == null }) return null
        return copied.map { it.path to it.sizeBytes!! }
    }

    /**
     * Says a report line while the page is showing this conversation. Start, queueing and progress are visible live in the progress bar, and needing you has a question card in the conversation, so none of these get a line;
     * when done, the background's full result text is written as a report row without the front desk model retelling it; when it did not get done, the front desk says it (reason and next step), written as a report row.
     * Returns false (leaving it to the catch-all) when the page is not shown, no model is configured, or the front desk said nothing; when the front desk fails to speak, the row is removed and the error thrown, also leaving it to the catch-all.
     * The stop button stops only the line the front desk is saying: a partly spoken line is written down, and one with no word spoken goes to the catch-all; the result text of a finished task skips the model and is not cancelled by stop.
     */
    override suspend fun deliver(report: DeskReport): Boolean {
        if (!page.showing(conversationId)) return false
        when (val event = report.event) {
            is DeskEvent.Started, is DeskEvent.Queued, is DeskEvent.Progress,
            is DeskEvent.NeedsAnswer, is DeskEvent.NeedsAction -> return true
            // Being stopped while waiting for the reply lock would put the result neither in the conversation nor in the catch-all, so it does not go into [replies]
            is DeskEvent.Succeeded -> return turns.withLock { result(event.taskId, DeskNotifier.rowText(report).orEmpty()) }
            else -> Unit
        }
        return supervisorScope {
            var kept = false
            // A single report is cancelled on its own, without also stopping FrontDesk's resident delivery coroutine.
            val reply = tracked(async(start = CoroutineStart.LAZY) { notice(report) { kept = true } })
            try {
                reply.await()
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
                if (e is Stopped) kept else throw e
            }
        }
    }

    /** When a task did not get done or was cancelled, the front desk says one line; when stopped, a partly spoken line is written down and [kept] is called. */
    private suspend fun notice(report: DeskReport, kept: () -> Unit): Boolean {
        val brain = deps.brain(conversationId, vm.effectiveMainModelChoice(conversationId)) ?: return false
        return turns.withLock {
            if (!page.showing(conversationId)) return@withLock false
            val taskId = report.event.taskId
            val runId = newRunId()
            val startedAt = vm.clock()
            _ui.update {
                if (it.conversationId != conversationId) it
                else it.copy(exchanges = it.exchanges + Exchange("", emptyList(), ExchangeStatus.Working, live = true, runId = runId,
                    startedAt = startedAt, deskReply = "", deskTasks = listOf(taskId)))
            }
            val reply = StringBuilder()
            val tasks = mutableListOf(taskId)
            try {
                prepare(brain)
                withContext(vm.store.meter(conversationId)) {
                    brain.notice(noticeText(report), context(runId, reply, tasks, executor(DeskWords.None)))
                }
            } catch (e: CancellationException) {
                val text = reply.toString()
                if (e is Stopped && text.isNotBlank()) {
                    withContext(NonCancellable) {
                        update(runId) { it.copy(deskReply = text, status = ExchangeStatus.Done(text, null)) }
                        persist(Turn("", text, DeskTurn.REPORT_STATUS, runId = runId, atMs = startedAt, deskTasks = tasks))
                    }
                    kept()
                } else remove(runId)
                throw e
            } catch (e: Throwable) {
                remove(runId)
                throw e
            }
            val text = reply.toString()
            if (text.isBlank() && tasks.size == 1) {
                remove(runId)
                return@withLock false
            }
            kept()
            withContext(NonCancellable) {
                val output = taskOutput(taskId)
                update(runId) { it.copy(deskReply = text, status = ExchangeStatus.Done(text, null), files = output.files, miniapps = output.miniapps,
                    photos = output.photos, videos = output.videos) }
                autoRead(runId)
                persist(Turn("", text, DeskTurn.REPORT_STATUS, runId = runId, atMs = startedAt, deskTasks = tasks, miniapps = output.miniapps,
                    photos = output.photos, videos = output.videos), output.files)
            }
            true
        }
    }

    /** Writes the result text of a finished task as a report row (not written if the page switched away; returns false to leave it to the catch-all). */
    private suspend fun result(taskId: String, text: String): Boolean {
        if (!page.showing(conversationId) || text.isBlank()) return false
        val runId = newRunId()
        val at = vm.clock()
        _ui.update {
            if (it.conversationId != conversationId) it
            else it.copy(exchanges = it.exchanges + Exchange("", emptyList(), ExchangeStatus.Done(text, null), live = true, runId = runId,
                startedAt = at, deskReply = text, deskTasks = listOf(taskId)))
        }
        autoRead(runId)
        withContext(NonCancellable) {
            // File cards, mini app cards, photos and videos are added afterwards: reading the child conversation goes through IO, so it must not hold up the result text, and it is not lost on stop
            val output = taskOutput(taskId)
            if (output != TaskOutput()) update(runId) {
                it.copy(files = output.files, miniapps = output.miniapps, photos = output.photos, videos = output.videos)
            }
            persist(Turn("", text, DeskTurn.REPORT_STATUS, runId = runId, atMs = at, deskTasks = listOf(taskId), miniapps = output.miniapps,
                photos = output.photos, videos = output.videos), output.files)
        }
        return true
    }

    private suspend fun answer(brain: DeskBrain, text: String, runId: String, startedAt: Long) {
        val reply = StringBuilder()
        val tasks = mutableListOf<String>()
        var failure: String? = null
        try {
            prepare(brain)
            current = UserWords.saidToDesk(text).ifBlank { null }
            withContext(vm.store.meter(conversationId)) {
                brain.reply(text, context(runId, reply, tasks, executor(words)))
            }
        } catch (e: CancellationException) {
            current = null
            // Stopped: keep what was already said and wrap up this turn
            val spoken = reply.toString()
            update(runId) { it.copy(deskReply = spoken, status = ExchangeStatus.Done(spoken, null)) }
            // Dispatched tasks must be recorded in this turn so they can be picked up again the next time the conversation opens
            withContext(NonCancellable) { persist(Turn(text, reply.toString(), DeskTurn.STATUS, runId = runId, atMs = startedAt, deskTasks = tasks)) }
            throw e
        } catch (e: Exception) {
            failure = (e as? com.wangzan101.mika.core.model.ModelError)?.let { com.wangzan101.mika.core.agent.FailureTexts.text(com.wangzan101.mika.core.agent.FailureCode.of(it)) }
                ?: e.message ?: e::class.simpleName ?: "error"
        }
        current = null
        val spoken = reply.toString()
        update(runId) {
            it.copy(deskReply = spoken, status = failure?.let(ExchangeStatus::Failed) ?: ExchangeStatus.Done(spoken, null))
        }
        autoRead(runId)
        persist(Turn(text, spoken, DeskTurn.STATUS, note = failure, runId = runId, atMs = startedAt, deskTasks = tasks))
    }

    private fun context(runId: String, reply: StringBuilder, tasks: MutableList<String>, exec: DeskToolExecutor) = object : ReplyContext {
        override suspend fun say(delta: String) {
            reply.append(delta)
            val now = reply.toString()
            update(runId) { it.copy(deskReply = now) }
        }

        override suspend fun callTool(name: String, arguments: JsonObject): JsonObject {
            val result = exec.execute(name, arguments)
            val status = result.string("status")
            val taskId = result.string("task_id")
            if (name == DeskTools.DISPATCH && taskId != null && (status == "started" || status == "queued")) {
                tasks += taskId
                update(runId) { it.copy(deskTasks = it.deskTasks + taskId) }
            } else if (name != DeskTools.DISPATCH && status == "ok") {
                toolLabel(name, arguments.string("task_id"))?.let { label -> update(runId) { it.copy(deskTool = label) } }
            }
            return result
        }
    }

    /**
     * Before each reply or report turn: reread the turns saved in this conversation (including ones written by other entry points), prime the front desk newly built for this turn with them, and record what the user said in them.
     */
    private suspend fun prepare(brain: DeskBrain) {
        val prior = withContext(vm.io) { runCatching { vm.store.turns(conversationId) }.getOrDefault(emptyList()) }
        said.addAllAbsent(prior.map { UserWords.saidToDesk(it.userText) }.filter { it.isNotBlank() })
        brain.seed(prior)
    }

    /** Tool executor sharing the ledger with the front desk: [check] is [words] for a turn the user started, or [DeskWords.None] for a report turn; each is built once. */
    private suspend fun executor(check: DeskWords): DeskToolExecutor {
        val report = check === DeskWords.None
        synchronized(this) { if (report) reportExecutor else executor }?.let { return it }
        val made = withContext(vm.io) { deps.executor(conversationId, check) }
        return synchronized(this) {
            if (report) reportExecutor ?: made.also { reportExecutor = it } else executor ?: made.also { executor = it }
        }
    }

    /**
     * Records what the user said themselves in this message ([UserWords.saidToDesk]): quoted Mika answers, screen and page notes and attachment lines are not recorded,
     * and dispatches the front desk bases on them do not pass the check. Returns the recorded part (may be empty).
     */
    private fun remember(text: String): String =
        UserWords.saidToDesk(text).also { if (it.isNotBlank()) said += it }

    /** A report for the front desk: carries the task ID (it needs it to keep replying or adding to the task), followed by this change of that task. */
    private fun noticeText(report: DeskReport) =
        "task_id ${report.event.taskId} · " + tr(R.string.desk_report_line, report.title, DeskNotifier.line(report.event).take(DESK_RESULT_MAX_CHARS))

    /** The small label on that row after the front desk added to, replied to or cancelled an existing task. */
    private fun toolLabel(name: String, taskId: String?): String? {
        val title = _ui.value.deskTasks.firstOrNull { it.taskId == taskId }?.title.orEmpty()
        return when (name) {
            DeskTools.ADD -> tr(R.string.desk_tool_added, title)
            DeskTools.ANSWER -> tr(R.string.desk_tool_answered, title)
            DeskTools.CANCEL -> tr(R.string.desk_tool_cancelled, title)
            else -> null
        }
    }

    private fun update(runId: String, change: (Exchange) -> Exchange) = _ui.update { ui ->
        if (ui.conversationId != conversationId) ui
        else ui.copy(exchanges = ui.exchanges.map { if (it.runId == runId) change(it) else it })
    }

    /**
     * A turn that finished speaking normally is read aloud automatically per the setting; a stopped one is not (a turn stopped on the task path is Cancelled and is not read either).
     * A turn that only dispatched tasks and said nothing is not read: the migrated read-aloud entry point resolves the read-aloud model even for empty text, and reports an error when that fails.
     * Reports wrap up on a background thread; the dedupe key is read and written in [ChatViewModel.scope], as on the task path, so switch back there to do it.
     */
    private fun autoRead(runId: String) {
        vm.scope.launch {
            val ui = _ui.value
            if (ui.conversationId != conversationId) return@launch
            ui.exchanges.firstOrNull { it.runId == runId && !it.deskReply.isNullOrBlank() }?.let(vm.live::maybeAutoRead)
        }
    }

    private fun remove(runId: String) = _ui.update { ui ->
        if (ui.conversationId != conversationId) ui else ui.copy(exchanges = ui.exchanges.filterNot { it.runId == runId })
    }

    /**
     * The first message sent from this entry point: asks the model to title the conversation (ensure itself skips conversations that already have a title or saved turns).
     * It runs in parallel with the reply, and "no saved turns yet" is checked before this turn is saved; tried only once, later messages do not title it.
     */
    private fun name(first: String) {
        if (named) return
        named = true
        vm.scope.launch(vm.io) {
            try {
                deps.title(conversationId, first)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // If no title comes out, record nothing; the UI keeps using the first message as before
            }
        }
    }

    private suspend fun persist(turn: Turn, files: List<SharedFile> = emptyList()) {
        withContext(vm.io) { runCatching { vm.store.append(conversationId, turn, files) } }
    }

    /** Files and mini apps of the latest turn of background task [taskId] (its child conversation): the report row shows file cards and mini app cards with it, the same as seen in the child conversation. */
    private suspend fun taskOutput(taskId: String): TaskOutput =
        withContext(vm.io) { DeskNotifier.taskOutput(vm.store, taskId) }

    private fun newRunId() = DeskTurn.RUN_PREFIX + UUID.randomUUID()

    private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull

    companion object {
        /** ID prefix of a front desk turn (see [DeskTurn.RUN_PREFIX]): only used to recognize the turn; there is no run record to view. */
        const val RUN_PREFIX = DeskTurn.RUN_PREFIX
    }
}
