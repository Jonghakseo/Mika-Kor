// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat.ui
import com.wangzan101.mika.cap.sandbox.AttachmentFailure
import com.wangzan101.mika.chat.BranchCopyResult
import com.wangzan101.mika.chat.CurrentChat
import com.wangzan101.mika.chat.DeleteBatch
import com.wangzan101.mika.chat.SharedDraft
import com.wangzan101.mika.chat.SharedDraftAttachment
import com.wangzan101.mika.chat.SharedFile
import com.wangzan101.mika.core.agent.Turn
import com.wangzan101.mika.memory.RunNotes
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import com.wangzan101.mika.chat.ui.ChatReduce.fromTurn
import com.wangzan101.mika.files.ui.LibraryFileHandle

/** Shared state: UI state of the conversation on screen, per-conversation drafts, the followed task, conversations being deleted, and draft and conversation helpers every part needs. */
internal class ChatSession(private val vm: ChatViewModel) {
    private val store = vm.store
    private val shownTask = vm.shownTask
    private val runNotes = vm.runNotes
    private val summarizing = vm.summarizing
    private val sharedDrafts = vm.sharedDrafts
    private val sharedDraftUri = vm.sharedDraftUri
    private val projectStore = vm.projectStore
    private val workspaceResolver = vm.workspaceResolver

    /** The answer already read aloud automatically; the same one isn't read again. */
    var autoReadKey: String? = null
    val _ui = MutableStateFlow(ChatUi())

    /** A one-shot jump from search or the file library; cleared after the chat screen scrolls to the target. */
    val _jump = MutableStateFlow<ChatJump?>(null)
    var jumpSerial = 0L
    val drafts = MutableStateFlow<Map<String, ComposerDraft>>(emptyMap())
    var draftStateChanged = false
    val libraryCopies = mutableMapOf<String, () -> Unit>()
    val librarySources = mutableMapOf<String, LibraryFileHandle>()
    val libraryImports = mutableMapOf<String, Int>()
    val deviceImports = mutableMapOf<String, kotlinx.coroutines.Job>()

    /** Only reclaim copies registered by this process; URIs being imported or referenced by any draft are kept. */
    fun releaseUnusedLibraryCopies() {
        val referenced = _ui.value.attachments.map { it.uri }.toSet() +
            _ui.value.editing?.stashedDraft?.attachments?.map { it.uri }.orEmpty() +
            drafts.value.values.flatMap { it.attachments.map(PendingAttachment::uri) } + libraryImports.keys
        val unused = libraryCopies.keys.filter { it !in referenced }
        unused.forEach { uri ->
            librarySources.remove(uri)
            libraryCopies.remove(uri)?.let { runCatching { it() } }
        }
    }

    /** Incremented each time a share is put into the current conversation; async operations use it to tell whether the draft was replaced by a new share or the user only edited the text. */
    var sharedDraftSerial = 0L
    var pendingSharedFailures: List<AttachmentFailure> = emptyList()
    var pendingSharedOverLimit: Int = 0

    fun draftConversation(): String {
        draftStateChanged = true
        return _ui.value.conversationId ?: store.newConversation().also { id ->
            workspaceResolver?.setDraftProject(id, _ui.value.projectId)
            vm.bindPendingMainModel(id)
            _ui.update { it.copy(conversationId = id) }
            markCurrent(CurrentChat.Open(id))
        }
    }

    fun keepDraft() {
        draftStateChanged = true
        val ui = _ui.value
        val id = ui.conversationId ?: return
        val draft = ui.editing?.stashedDraft ?: run {
            val shared = ui.sharedDraft?.copy(text = ui.input)?.takeIf { it.text.isNotBlank() || it.attachments.isNotEmpty() }
            if (ui.sharedDraft != null) {
                if (shared == null) sharedDrafts?.clear(id)
                else sharedDrafts?.save(shared)
            }
            ui.draft().copy(sharedDraft = shared)
        }
        drafts.update { if (draft.hasContent) it + (id to draft) else it - id }
    }

    fun restoreDraft(ui: ChatUi): ChatUi {
        val id = ui.conversationId ?: return ui
        val draft = drafts.value[id] ?: return ui
        drafts.update { it - id }
        return draft.applyTo(ui)
    }

    fun updateDraft(id: String, change: (ComposerDraft) -> ComposerDraft) {
        if (id in _deleted.value) return
        if (_ui.value.conversationId == id) _ui.update { change(it.draft()).applyTo(it) }
        else drafts.update { saved ->
            val draft = change(saved[id] ?: ComposerDraft())
            if (draft.hasContent) saved + (id to draft) else saved - id
        }
    }

    /** Conversations deleted (or being deleted): the sidebar stops listing them right away, without waiting for deletion to finish. */
    val _deleted = MutableStateFlow<Set<String>>(emptySet())

    /** Not yet fully deleted. */
    val deleting = mutableSetOf<String>()

    /** Result of the latest branch copy of the workspace (over the limit, target already has inbox, etc.); the UI calls [clearBranchCopy] after showing it. */
    val _branchCopy = MutableStateFlow<BranchCopyResult?>(null)
    val parked = mutableMapOf<String, Parked>()
    val parkedJobs = mutableMapOf<String, Job>()

    /** Position of the followed task in exchanges; -1 means none. */
    var liveIndex = -1
    var lingerJob: Job? = null

    /** The followed task has opened a display; once it has, picture-in-picture is shown until the task ends (including the few seconds it stays after completion). */
    var screenSeen = false

    /** The user closed the small view of the followed task (cleared when the task changes, see [PipUi.closed]). */
    var pipClosed = false

    fun attachmentUri(attachment: SharedDraftAttachment): String? =
        runCatching { sharedDraftUri(attachment) }.getOrNull()?.takeIf { it.isNotEmpty() }

    fun sharedAttachments(draft: SharedDraft): List<PendingAttachment> = draft.attachments.mapNotNull { attachment ->
        attachmentUri(attachment)?.let { PendingAttachment(it, attachment.name, attachment.size, attachment.photo) }
    }

    /** The stopped turn: mark it "Wrapping up what was done" while the wrap-up note is still being written; remove the mark once written or if it can't be written. */
    fun withSummarizing(ex: Exchange, set: Set<String> = summarizing.value): Exchange {
        val st = ex.status as? ExchangeStatus.Cancelled ?: return ex
        val on = st.summary == null && ex.runId != null && ex.runId in set
        return if (st.summarizing == on) ex else ex.copy(status = st.copy(summarizing = on))
    }

    /** Whether what the service exposes (takeover progress, whether there is a display, exported files) currently belongs to the task of the conversation on screen: check who is being shown. */
    fun ownTask() = shownTask.value?.first == _ui.value.conversationId

    fun withNotes(ex: Exchange, notes: Map<String, RunNotes>): Exchange {
        val n = ex.runId?.let(notes::get) ?: return ex
        return ex.copy(memoryNotes = n.memoryNotes, usedMemory = n.usedMemory, skillNotes = n.skillNotes)
    }

    /**
     * Whether attachments can be added: with the front desk attached, any time (a message with attachments is dispatched as a new task, whether a task is running or not);
     * without the front desk (only in tests), attachments start directly with a new task and can only be added when this conversation has no running task.
     */
    fun canAttach(ui: ChatUi) = ui.attachEnabled && !ui.importing && (vm.deskFor(ui.conversationId) != null || ui.composer == ComposerMode.Idle)

    /**
     * When the small view is given: the display must have been opened (the other fields are still computed and used directly the moment the display opens). When the user closed this task's small view only the small button stays,
     * and it no longer expands automatically (also not popped open when a takeover starts; what needs you is in the conversation card, and the small button turns orange).
     */
    fun gated(p: PipUi) = when {
        !screenSeen -> p.copy(visible = false, expanded = false, closed = false)
        pipClosed -> p.copy(expanded = false, closed = true)
        else -> p.copy(closed = false)
    }

    /** The saved turns of this conversation, with each turn's exported files and the current memory and skill notes. */
    fun saved(conversationId: String): List<Exchange> = saved(savedRecords(conversationId))

    /** Read from disk and parse this conversation's saved turns; can be called on a background thread (parsing the whole conversation JSON shouldn't occupy the main thread). */
    fun savedRecords(conversationId: String): List<Pair<Turn, List<SharedFile>>> =
        runCatching { store.records(conversationId) }.getOrDefault(emptyList())

    /** Turn the loaded turns into on-screen entries, with the current memory notes and summary state; call on the main thread. */
    fun saved(records: List<Pair<Turn, List<SharedFile>>>): List<Exchange> =
        records.map { (t, files) -> withSummarizing(withNotes(fromTurn(t).copy(files = files), runNotes.value)) }

    /** The project id saved for this conversation; falls back to null when the project doesn't exist. */
    fun projectFor(conversationId: String?): String? =
        conversationId?.let { store.projectId(it) }?.takeIf { projectStore == null || projectStore.get(it) != null }

    /**
     * Tell the floating capsule which conversation the user is in right now ([CurrentChat]): the capsule's idle card continues it, instead of guessing from who last wrote a conversation file.
     * Failure to write doesn't affect the UI.
     */
    fun markCurrent(current: CurrentChat) {
        runCatching { store.setCurrent(current) }
    }

    /** Progress and result of a batch delete; the sidebar shows it at the bottom and calls [clearDeleteBatch] after showing it. */
    val _deleteBatch = MutableStateFlow<DeleteBatch?>(null)

    fun busy() = _ui.value.composer != ComposerMode.Idle
}

/**
 * A conversation switched away from in parallel while its task is still running: its question and answer (user's words, criteria, steps, files) and whether a display was opened are kept,
 * steps keep updating in the background from its own task's state, and switching back picks it up as it was. Dropped when the task ends (the service saves that turn into the conversation).
 */
internal class Parked(val exchange: Exchange, val screenSeen: Boolean, val pipClosed: Boolean = false)
