// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat.ui
import com.wangzan101.mika.core.miniapp.PageValues
import com.wangzan101.mika.chat.RetryAttachmentStatus
import com.wangzan101.mika.chat.CurrentChat
import com.wangzan101.mika.chat.ConversationStore
import com.wangzan101.mika.cap.sandbox.ImportResult
import com.wangzan101.mika.cap.sandbox.AttachmentFailure
import com.wangzan101.mika.core.agent.QuoteMessage
import com.wangzan101.mika.settings.Prerequisites
import com.wangzan101.mika.settings.Problem
import com.wangzan101.mika.task.SteerNote
import com.wangzan101.mika.task.SteerState
import com.wangzan101.mika.task.unconsumed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import com.wangzan101.mika.chat.ui.ChatReduce.state
import com.wangzan101.mika.chat.ui.ChatReduce.withAttachments

/** Sending: hand to the front desk, answer, start a task with attachments, quote; the queue bar, task buttons such as stop and takeover, and picture-in-picture. */
internal class ChatSendOps(private val vm: ChatViewModel, private val session: ChatSession) {
    private val _ui = session._ui
    private val libraryImports = session.libraryImports
    private var sharedDraftSerial by session::sharedDraftSerial
    private val _deleted = session._deleted
    private var liveIndex by session::liveIndex
    private var lingerJob by session::lingerJob
    private var screenSeen by session::screenSeen
    private var pipClosed by session::pipClosed
    private val scope = vm.scope
    private val actions = vm.actions
    private val store = vm.store
    private val activeConversations = vm.activeConversations
    private val importAttachments = vm.importAttachments
    private val clock = vm.clock
    private val branchWorkspace = vm.branchWorkspace
    private val sharedDrafts = vm.sharedDrafts
    private val teaching = vm.teaching
    private val paused = vm.paused
    private val onTeachingBlocked = vm.onTeachingBlocked
    private val projectStore = vm.projectStore
    private val workspaceResolver = vm.workspaceResolver

    /** "Quote" chosen after long-pressing a message: the quoted content goes above the composer and is sent with the next message (new task, steer and answer all carry it). Empty content isn't quoted. */
    fun quote(from: QuoteMessage.From, text: String) {
        val t = text.trim()
        if (t.isNotEmpty()) {
            session.draftConversation()
            _ui.update { it.copy(quote = QuoteMessage.Quote(from, t)) }
        }
    }

    fun clearQuote() = _ui.update { it.copy(quote = null) }

    /**
     * Send what's in the composer; a quote is written in front of the words (see [QuoteMessage]) and cleared after sending. Returns false when nothing was sent (conditions not met).
     * Destination, in order: when a call is waiting for the owner's reply, hand it to the call; when a task is waiting for an answer, it is the answer; with attachments, dispatch a new task the front desk follows (without going through the front desk model);
     * everything else goes to this conversation's front desk (it can still be sent while the front desk is replying, without becoming "task running"). Never sent while learning from the user or while the user has paused Mika.
     * Conversations of subtasks dispatched by the front desk don't go through the front desk (see [ChatDesk.handles]): while a task runs this message steers it, when idle a new one starts, with attachments it starts with the new task.
     */
    fun send(text: String, check: Prerequisites.Check): Boolean {
        val ui = _ui.value
        if (ui.editing != null) return false
        if (paused()) {
            vm.onPausedBlocked()
            return false
        }
        if (teaching()) {
            onTeachingBlocked()
            return false
        }
        if (ui.importing) return false
        // Text in the composer (typed, spoken, pasted): strip the mini app page value markers, see PageValues
        val routed = route(PageValues.plain(text).trim(), ui, check)
        if (routed == Routed.Sent) {
            _ui.value.conversationId?.let(vm::flushPendingMainModel)
            clearSent(ui, text)
        }
        return routed != Routed.NotSent
    }

    private enum class Routed { NotSent, Sent, Importing }

    private fun withConversationMainModel(check: Prerequisites.Check): Prerequisites.Check {
        if (Problem.NoModel !in check.problems) return check
        val choice = vm.effectiveMainModelChoice(_ui.value.conversationId)
        if (vm.mainModels?.usable(choice) == null) return check
        return Prerequisites.Check(check.problems.filterNot { it == Problem.NoModel })
    }

    private fun route(words: String, ui: ChatUi, check: Prerequisites.Check): Routed {
        val goal = QuoteMessage.compose(ui.quote, words)
        val desk = vm.deskFor(ui.conversationId)
        // A call is waiting for the owner's reply: this message is the reply, handed to the call (which records it in this conversation); with attachments it still goes to the call first, and the attachments stay in the composer
        if (words.isNotEmpty() && ui.conversationId?.let { vm.ownerAnswer(it, goal) } == true) return Routed.Sent
        // The task is waiting for an answer: this message is the answer
        if (words.isNotEmpty() && ui.composer == ComposerMode.Answer) {
            act { actions.answerIn(it, goal) }
            return Routed.Sent
        }
        // Only "no main model" can be made up for by this conversation's effective choice; other preconditions are kept as is.
        val check = withConversationMainModel(check)
        // With attachments: copy them into this conversation's workspace first, then dispatch a new task the front desk follows (the files are copied into the child conversation with it), whether a task is running or not;
        // without the front desk, start directly with a new task as before, and don't send while a task is running
        if (ui.attachments.isNotEmpty()) {
            if (desk == null && ui.composer != ComposerMode.Idle) return Routed.NotSent
            return if (sendWithAttachments(goal, ui.attachments, check)) Routed.Importing else Routed.NotSent
        }
        // Not sent when there is only a quote and no words
        if (words.isEmpty()) return Routed.NotSent
        if (!check.canStartTask) {
            _ui.update { it.copy(blocked = check.blockers) }
            return Routed.NotSent
        }
        val id = ui.conversationId ?: store.newConversation()
        if (ui.conversationId == null) vm.bindPendingMainModel(id)
        val accepted = deliver(id, goal, ui.composer)
        if (!accepted && desk != null && ui.conversationId == null) {
            vm.unbindPendingMainModel(id)
            vm.refreshMainModel()
        }
        return if (accepted) Routed.Sent else Routed.NotSent
    }

    /**
     * Hand off a message [goal] without new attachments (shared by composer send and resend after edit): with the front desk attached, give it to the front desk;
     * without the front desk, steer the task if one is running (don't start another), start a new task when idle. [editHistory] is this message's versions before the edit when resending after an edit.
     * A resend's [beforeSend] truncates the old turns only after the entry point confirms it accepts this message.
     */
    private fun deliver(
        id: String,
        goal: String,
        composer: ComposerMode,
        editHistory: List<String> = emptyList(),
        beforeSend: (() -> Boolean)? = null,
    ): Boolean {
        val desk = vm.deskFor(id)
        if (desk != null) {
            claim(id)
            return desk.line(id).send(goal, editHistory, beforeSend)
        }
        if (composer == ComposerMode.Busy && beforeSend == null) return steer(id, goal)
        if (composer != ComposerMode.Idle || beforeSend?.invoke() == false) return false
        begin(goal, id, editHistory = editHistory)
        return true
    }

    /**
     * Steer the task running in this conversation: attach it under the question in progress (shown as "pending delivery" first) and hand it to the service.
     */
    private fun steer(id: String, text: String): Boolean {
        if (liveIndex !in _ui.value.exchanges.indices) return false
        val note = SteerNote(java.util.UUID.randomUUID().toString(), text, SteerState.Pending)
        _ui.update { ui ->
            if (liveIndex !in ui.exchanges.indices) return@update ui
            val exchanges = ui.exchanges.toMutableList()
            exchanges[liveIndex] = exchanges[liveIndex].let { it.copy(steers = it.steers + note) }
            ui.copy(exchanges = exchanges)
        }
        actions.steer(id, note.id, text)
        return true
    }

    /** Sent: clear this message and the quote from the composer; a system share draft is dropped entirely if it has no attachments, otherwise only its text is cleared. */
    private fun clearSent(ui: ChatUi, text: String) {
        val shared = ui.sharedDraft
        if (shared != null) {
            if (shared.attachments.isEmpty()) {
                vm.drafting.discardSharedDraft(shared)
            } else {
                val textCleared = shared.copy(text = "")
                sharedDrafts?.save(textCleared)
                _ui.update { if (it.sharedDraft == shared) it.copy(sharedDraft = textCleared) else it }
            }
        }
        _ui.update {
            it.copy(input = if (it.input == text) "" else it.input, quote = null)
        }
    }

    /** This conversation's ID is now fixed: bind the project chosen for the draft, and tell the floating capsule we are in this conversation now (a new conversation only gets an ID at this moment). */
    private fun claim(id: String) {
        val boundProject = (_ui.value.projectId ?: store.projectId(id))?.takeIf { projectStore == null || projectStore.get(it) != null }
        if (boundProject != null && store.projectId(id) != boundProject) {
            runCatching { store.setProject(id, boundProject) }
        }
        workspaceResolver?.setDraftProject(id, null)
        session.markCurrent(CurrentChat.Open(id))
    }

    /**
     * Send with attachments: first copy the attachments into inbox/ of the conversation workspace (meanwhile "adding" shows above the composer);
     * after all are copied, write each attachment as a line "附件:<path>(<size>)" (Attachment:) after the words, and hand it to the front desk to dispatch as a new task
     * (see [DeskChatOps.sendFiles]); without the front desk, start the task in this conversation as before.
     * If some attachments weren't accepted, keep the draft and list the failures, for the user to retry or remove them before sending.
     * If the conversation changed or another task started during copying, don't send (the copied files stay in the original conversation's workspace).
     * Resend after edit ([fromDraft] false) takes the same path: the attachments are files already in this conversation's workspace, and the draft in the composer isn't touched;
     * it leaves the [commit] that truncates old turns to this function: done only once sending is certain (all attachments accepted, still in this conversation); returning false means don't send.
     */
    private fun sendWithAttachments(
        text: String,
        items: List<PendingAttachment>,
        check: Prerequisites.Check,
        fromDraft: Boolean = true,
        editHistory: List<String> = emptyList(),
        commit: () -> Boolean = { true },
    ): Boolean {
        if (!check.canStartTask) {
            _ui.update { it.copy(blocked = check.blockers) }
            return false
        }
        val id = session.draftConversation()
        val submitted = _ui.value.draft()
        val serialBefore = sharedDraftSerial
        val importingFileNames = if (fromDraft) submitted.sharedDraft?.attachments?.map { it.fileName }.orEmpty() else emptyList()
        sharedDrafts?.setImporting(importingFileNames, true)
        val importedUris = items.map { it.uri }.distinct()
        importedUris.forEach { uri -> libraryImports[uri] = (libraryImports[uri] ?: 0) + 1 }
        _ui.update { it.copy(importing = true, rejectedAttachments = emptyList(), overLimit = 0) }
        val desk = vm.deskFor(id)
        val preparing = scope.launch(start = if (desk != null) CoroutineStart.UNDISPATCHED else CoroutineStart.DEFAULT) {
            val r = try {
                val workspaceItems = items.filter { it.workspacePath != null }
                val checks = if (workspaceItems.all { it.workspaceConversationId == id }) {
                    branchWorkspace?.checkInboxAttachments(id, workspaceItems.map { it.workspacePath!! }).orEmpty()
                } else emptyList()
                if (workspaceItems.isEmpty()) {
                    importAttachments(id, items.map { it.uri })
                } else if (checks.size != workspaceItems.size || checks.any { it.status != RetryAttachmentStatus.COPIED || it.sizeBytes == null }) {
                    ImportResult(emptyList(), workspaceItems.map { it.name })
                } else {
                    var checked = 0
                    val added = mutableListOf<Pair<String, Long>>()
                    val rejected = mutableListOf<String>()
                    val failures = mutableListOf<AttachmentFailure>()
                    for (item in items) {
                        if (item.workspacePath != null) {
                            val result = checks[checked++]
                            added += result.path to result.sizeBytes!!
                        } else {
                            val result = importAttachments(id, listOf(item.uri))
                            added += result.added
                            rejected += result.rejected
                            failures += result.failures
                        }
                    }
                    ImportResult(added, rejected, failures)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ImportResult(emptyList(), items.map { it.name })
            } finally {
                sharedDrafts?.setImporting(importingFileNames, false)
                importedUris.forEach { uri ->
                    val count = (libraryImports[uri] ?: 1) - 1
                    if (count == 0) libraryImports.remove(uri) else libraryImports[uri] = count
                }
                session.updateDraft(id) { it.copy(importing = false) }
                session.releaseUnusedLibraryCopies()
            }
            session.updateDraft(id) { it.copy(importing = false, rejected = r.failures) }
            if (r.rejected.isNotEmpty()) return@launch
            val goal = withAttachments(text, r.added)
            val now = _ui.value
            if (goal.isEmpty() || now.conversationId != id || id in _deleted.value) return@launch
            // When handing to the front desk, it doesn't matter whether a task is running; without the front desk, as before: if another task started during copying, don't send, and keep the draft and attachments
            val accepted = desk != null || now.composer == ComposerMode.Idle
            // A resend after edit truncates the old turns only here, and the composer draft from before the edit is put back in that step too: read the current attachments after it is done
            if (accepted && !commit()) return@launch
            val currentAttachments = _ui.value.attachments
            val draftReplaced = !fromDraft || sharedDraftSerial != serialBefore
            val keepNewerAttachments = draftReplaced || currentAttachments != submitted.attachments
            if (accepted && desk != null) {
                if (!keepNewerAttachments) vm.drafting.discardSharedDraft()
                claim(id)
                desk.line(id).sendFiles(text, goal, r.added, deskTitle(text, items), editHistory)
            } else if (accepted) {
                begin(goal, id, clearDraftAttachments = !keepNewerAttachments, editHistory = editHistory)
            }
            if (accepted) {
                vm.flushPendingMainModel(id)
                if (!draftReplaced) vm.drafting.discardSharedDraft()
                _ui.update {
                    it.copy(
                        input = if (!draftReplaced && it.input == submitted.input) "" else it.input,
                        quote = if (!draftReplaced && it.quote == submitted.quote) null else it.quote,
                        attachments = if (keepNewerAttachments) currentAttachments else emptyList(),
                    )
                }
                session.releaseUnusedLibraryCopies()
            }
        }
        desk?.line(id)?.trackAttachmentImport(preparing)
        return true
    }

    /** Title on the task card of the task with attachments: the user's words (without the quote); when only files were sent, the file names. */
    private fun deskTitle(text: String, items: List<PendingAttachment>): String =
        QuoteMessage.words(text).trim().ifBlank { items.joinToString("、") { it.name } }

    /** Start a new task [goal] in conversation [id]: add a question and answer to the UI and hand it to the service. */
    private fun begin(
        goal: String,
        id: String,
        clearDraftAttachments: Boolean = true,
        editHistory: List<String> = emptyList(),
    ) {
        lingerJob?.cancel()
        // Once the task has really started, the draft attachments are in the workspace and the private staging copies can be cleared.
        if (clearDraftAttachments) vm.drafting.discardSharedDraft()
        claim(id)
        // When the previous task wraps up it removes the display before reporting the end, so what is read here is the state before the new task starts;
        // in parallel it is the display of another conversation's task, and the new task has no display yet
        // A new message must not inherit the previous run's display; once this run's display is really built, screenOpen opens the small window.
        screenSeen = false
        pipClosed = false
        _ui.update {
            liveIndex = it.exchanges.size
            val nextAttachments = if (clearDraftAttachments) emptyList() else it.attachments
            it.copy(
                conversationId = id,
                exchanges = it.exchanges + Exchange(
                    goal,
                    emptyList(),
                    ExchangeStatus.Working,
                    live = true,
                    startedAt = clock(),
                    editHistory = editHistory,
                ),
                blocked = null,
                attachments = nextAttachments,
                pip = session.gated(PipUi(visible = true)),
                composer = ComposerMode.Busy,
                // If this message was optimistically shown on the queue bar and has now started, it must not show as a row any more
                queued = it.queued.filterNot { q -> q.text == goal },
            )
        }
        // Hand it to the service directly even when it is busy (another conversation's task is running)
        actions.start(goal, id)
    }

    /** When no task is running, start the first queued one ("Start now" on the queue bar). */
    fun startQueued() {
        val id = _ui.value.conversationId ?: return
        actions.drainFollowUps(id)
    }

    /** Cancel a persisted queued item that hasn't started; returns false if its turn has already come. */
    fun cancelQueued(id: String): Boolean {
        val conversationId = _ui.value.conversationId ?: return false
        if (!actions.cancelFollowUp(conversationId, id)) return false
        _ui.update { it.copy(queued = it.queued.filterNot { q -> q.id == id }) }
        return true
    }

    /**
     * Take back a queued item: cancel it first, and only on success put the text back in the composer (quotes parsed as before). Items with screen/page markers can only be cancelled, not edited.
     */
    fun editQueued(id: String): String? {
        val ui = _ui.value
        if (ui.input.isNotBlank() || ui.quote != null || ui.attachments.isNotEmpty() || ui.importing) return null
        val item = ui.queued.firstOrNull { it.id == id } ?: return null
        if (!editableSteer(item.text)) return null
        if (!cancelQueued(id)) return null
        val parsed = QuoteMessage.parse(item.text)
        _ui.update { it.copy(input = parsed.words, quote = parsed.quote) }
        return parsed.words
    }

    fun withdrawSteer(messageId: String): Boolean {
        val ui = _ui.value
        val id = ui.conversationId ?: return false
        val note = ui.exchanges.getOrNull(liveIndex)?.steers?.firstOrNull { it.id == messageId } ?: return false
        if (!note.state.unconsumed || note.remote) return false
        if (!actions.withdrawSteer(id, messageId)) return false
        _ui.update { now -> now.copy(exchanges = now.exchanges.map { ex ->
            ex.copy(steers = ex.steers.map { if (it.id == messageId) it.copy(state = SteerState.Withdrawn) else it })
        }) }
        return true
    }

    fun editSteer(messageId: String): String? {
        val ui = _ui.value
        if (ui.input.isNotBlank() || ui.quote != null || ui.attachments.isNotEmpty() || ui.importing) return null
        val note = ui.exchanges.getOrNull(liveIndex)?.steers?.firstOrNull { it.id == messageId } ?: return null
        if (!editableSteer(note.text) || !withdrawSteer(messageId)) return null
        val parsed = QuoteMessage.parse(note.text)
        _ui.update { it.copy(input = parsed.words, quote = parsed.quote) }
        return parsed.words
    }

    fun editBlocked(): Boolean {
        val ui = _ui.value
        val id = ui.conversationId ?: return true
        if (id in activeConversations.value || id in _deleted.value || id in session.deleting) return true
        if (session.busy() || ui.importing || ui.queued.isNotEmpty()) return true
        if (ui.deskTasks.any { it.inProgress } || ui.exchanges.any { it.deskReply != null && it.status == ExchangeStatus.Working }) return true
        return false
    }

    fun editableTurn(key: String): Int? =
        retryableTurn(_ui.value.exchanges, key, editBlocked())

    fun startEditMessage(turnIndex: Int): Boolean {
        if (editBlocked()) return false
        val ui = _ui.value
        if (!canRetryAt(ui.exchanges, turnIndex, false)) return false
        val ex = ui.exchanges[turnIndex]
        val parts = EditableMessageParts.parse(ex.goal)
        val stashed = ui.editing?.stashedDraft ?: ui.draft()
        val hasReply = when (val st = ex.status) {
            is ExchangeStatus.Done -> st.answer.isNotBlank()
            is ExchangeStatus.Failed -> true
            is ExchangeStatus.Cancelled -> st.summary != null
            else -> false
        } || ex.deskReply?.isNotBlank() == true || ex.deskTasks.isNotEmpty()
        val preview = parts.words.ifBlank { parts.quote?.text.orEmpty() }.trim()
        val editing = EditingMessage(
            turnIndex = turnIndex,
            originalGoal = ex.goal,
            previewText = preview,
            hasLaterTurns = turnIndex < ui.exchanges.lastIndex,
            hasReply = hasReply,
            hasNonTextPayload = parts.hasNonTextPayload,
            stashedDraft = stashed,
        )
        _ui.update {
            it.copy(
                editing = editing,
                input = parts.words,
                quote = parts.quote,
                attachments = emptyList(),
                sharedDraft = null,
                rejectedAttachments = emptyList(),
                overLimit = 0,
                blocked = null,
            )
        }
        return true
    }

    fun cancelEditMessage() {
        val ui = _ui.value
        val editing = ui.editing ?: return
        _ui.update {
            editing.stashedDraft.applyTo(it).copy(editing = null, blocked = null)
        }
    }

    fun hasPendingEditChanges(): Boolean {
        val ui = _ui.value
        val editing = ui.editing ?: return false
        val parts = EditableMessageParts.parse(editing.originalGoal)
        if (!parts.canSave(ui.input)) return false
        return parts.compose(ui.input, ui.quote) != editing.originalGoal
    }

    fun saveEditOnly(): Boolean {
        if (editBlocked()) return false
        val ui = _ui.value
        val id = ui.conversationId ?: return false
        val editing = ui.editing ?: return false
        if (editing.turnIndex !in ui.exchanges.indices) return false
        val parts = EditableMessageParts.parse(editing.originalGoal)
        if (!parts.canSave(ui.input)) return false
        val newGoal = parts.compose(ui.input, ui.quote)
        val changed = newGoal != editing.originalGoal
        if (changed && !store.editTurnUserText(id, editing.turnIndex, newGoal)) {
            return false
        }
        _ui.update { now ->
            val updatedExchanges = if (editing.turnIndex in now.exchanges.indices) {
                now.exchanges.toMutableList().also { list ->
                    val current = list[editing.turnIndex]
                    list[editing.turnIndex] = current.copy(
                        goal = newGoal,
                        edited = current.edited || changed,
                        editHistory = if (changed) (current.editHistory + current.goal).takeLast(ConversationStore.MAX_EDIT_HISTORY) else current.editHistory,
                    )
                }
            } else now.exchanges
            editing.stashedDraft.applyTo(now).copy(
                exchanges = updatedExchanges,
                editing = null,
                blocked = null,
            )
        }
        return true
    }

    /** "Resend" under the bubble: resend turn [turnIndex], which was edited but not resent yet, as it looks now. */
    fun resendEditedTurn(turnIndex: Int, check: Prerequisites.Check): Boolean {
        val ex = _ui.value.exchanges.getOrNull(turnIndex) ?: return false
        return resend(turnIndex, ex.goal, ex.editHistory, check) { it }
    }

    /** "Save & resend" in the edit box: the edited words replace this turn, its reply and later turns are dropped, and it is sent again. */
    fun saveEditAndResend(check: Prerequisites.Check): Boolean {
        val ui = _ui.value
        val editing = ui.editing ?: return false
        val current = ui.exchanges.getOrNull(editing.turnIndex) ?: return false
        val parts = EditableMessageParts.parse(editing.originalGoal)
        if (!parts.canSave(ui.input)) return false
        val newGoal = parts.compose(ui.input, ui.quote)
        val history = if (newGoal != editing.originalGoal) (current.editHistory + editing.originalGoal).takeLast(ConversationStore.MAX_EDIT_HISTORY)
            else current.editHistory
        return resend(editing.turnIndex, newGoal, history, check) { editing.stashedDraft.applyTo(it) }
    }

    /**
     * Shared by both resend entry points: truncate turn [turnIndex] and later, then hand [goal] to the same dispatch as composer send ([dispatchResend]).
     * Truncation follows dispatch: with attachments, truncate only after the files are checked and sending is certain, otherwise if the attachments are no longer in the workspace this turn and later ones would be deleted for nothing.
     * After resending, this turn is no longer "edited but not resent", and the earlier versions [history] stay with the new turn. [restore] puts back the composer draft from before the edit.
     */
    private fun resend(turnIndex: Int, goal: String, history: List<String>, check: Prerequisites.Check, restore: (ChatUi) -> ChatUi): Boolean {
        if (paused()) {
            vm.onPausedBlocked()
            return false
        }
        if (teaching()) {
            onTeachingBlocked()
            return false
        }
        if (editBlocked()) return false
        val ui = _ui.value
        val id = ui.conversationId ?: return false
        if (!canRetryAt(ui.exchanges, turnIndex, false)) return false
        val effectiveCheck = withConversationMainModel(check)
        if (!effectiveCheck.canStartTask) {
            _ui.update { it.copy(blocked = effectiveCheck.blockers) }
            return false
        }
        fun commit(): Boolean {
            if (!store.truncateFrom(id, turnIndex)) return false
            store.carryEditHistory(id, goal, history)
            _ui.update { now ->
                restore(now).copy(exchanges = now.exchanges.take(turnIndex), editing = null, blocked = null)
            }
            vm.flushPendingMainModel(id)
            return true
        }
        return dispatchResend(id, goal, history, effectiveCheck, commit = ::commit)
    }

    /**
     * Resend takes the same dispatch as composer send: if the user's words carry attachments in this conversation's workspace, send with attachments ([sendWithAttachments]:
     * with the front desk attached, dispatched as a background task with files, copied into the child conversation), otherwise as a plain message ([deliver]).
     * With attachments, the files are checked first, and the [commit] that truncates old turns is handed on to [sendWithAttachments]: when attachments are no longer in the workspace,
     * this turn and later ones are kept, nothing is sent, it stays in edit state and lists the files not accepted.
     */
    private fun dispatchResend(id: String, goal: String, history: List<String>, check: Prerequisites.Check, commit: () -> Boolean): Boolean {
        val parts = EditableMessageParts.parse(goal)
        if (parts.files.isEmpty()) return deliver(id, goal, _ui.value.composer, history, beforeSend = commit)
        val items = parts.files.map { (path, _) ->
            PendingAttachment("workspace:$id:$path", path.substringAfterLast('/'), 0L, workspaceConversationId = id, workspacePath = path)
        }
        return sendWithAttachments(parts.withoutFiles(), items, check, fromDraft = false, editHistory = history, commit = commit)
    }

    fun dismissBlocked() = _ui.update { it.copy(blocked = null) }

    /** Stop: the task is discarded together with steers not yet handed to it (the steers are no longer treated as the next thing). */
    fun cancel() {
        _ui.update { ui ->
            val exchanges = ui.exchanges.toMutableList()
            if (liveIndex in exchanges.indices) exchanges[liveIndex] = exchanges[liveIndex].let { ex ->
                ex.copy(steers = ex.steers.map { if (it.state.unconsumed) it.copy(state = SteerState.Cancelled) else it })
            }
            ui.copy(exchanges = exchanges)
        }
        // If this conversation has a task in the service (running or queued), stop only that; otherwise send nothing
        act { actions.cancelIn(it) }
    }

    fun resume() = act { actions.resumeIn(it) }

    fun takeOver() = act { actions.takeOverIn(it) }

    fun handBack() = act { actions.handBackIn(it) }

    fun finishedMyself() = act { actions.finishedMyselfIn(it) }

    fun skip() = act { actions.skipIn(it) }

    fun answer(text: String) = act { actions.answerIn(it, text) }

    fun approve(key: Int) = act { actions.approveIn(it, key) }

    fun approveForTask(key: Int) = act { actions.approveForTaskIn(it, key) }

    fun decline(key: Int) = act { actions.declineIn(it, key) }

    /** In-app buttons: carry the conversation on screen at the moment of pressing, act only on its task, and send nothing if this conversation has no task. */
    private inline fun act(scoped: (String) -> Unit) {
        val id = _ui.value.conversationId ?: return
        if (id in activeConversations.value) scoped(id)
    }

    fun expandPip() = _ui.update { if (it.pip.visible) it.copy(pip = it.pip.copy(expanded = true)) else it }

    /** Tapping the picture-in-picture when it needs you: collapse it, and the UI scrolls to the card that needs you. */
    fun attendPip() = collapsePip()

    fun collapsePip() = _ui.update { it.copy(pip = it.pip.copy(expanded = false)) }

    /** The user closed this task's small view: only the small button at the bottom right stays, and it won't float up by itself again until this task ends. */
    fun closePip() {
        if (liveIndex < 0) return
        pipClosed = true
        _ui.update { it.copy(pip = session.gated(it.pip)) }
    }

    /** Tap the small button: open this task's small view again. */
    fun reopenPip() {
        pipClosed = false
        _ui.update { it.copy(pip = session.gated(it.pip)) }
    }

    /** Sound toggle of the overlay: only sends real audio actions, with the direction decided by the real record in the task; the UI doesn't fake the toggle state. */
    fun togglePipSound() {
        val id = _ui.value.conversationId ?: return
        actions.togglePipSoundIn(id)
    }
}
