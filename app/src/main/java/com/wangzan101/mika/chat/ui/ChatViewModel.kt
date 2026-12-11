// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat.ui

import com.wangzan101.mika.R
import com.wangzan101.mika.cap.web.KeptPage
import com.wangzan101.mika.i18n.ErrorReason
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.chat.BranchCopyResult
import com.wangzan101.mika.chat.BranchWorkspace
import com.wangzan101.mika.chat.ConversationSettings
import com.wangzan101.mika.chat.ConversationStore
import com.wangzan101.mika.chat.ConversationSummary
import com.wangzan101.mika.chat.CurrentChat
import com.wangzan101.mika.chat.DeleteBatch
import com.wangzan101.mika.chat.DeleteImpact
import com.wangzan101.mika.chat.Project
import com.wangzan101.mika.chat.ProjectDeleteImpact
import com.wangzan101.mika.chat.ProjectStore
import com.wangzan101.mika.chat.SharedDraft
import com.wangzan101.mika.chat.SharedDraftAttachment
import com.wangzan101.mika.chat.SharedDraftStore
import com.wangzan101.mika.chat.SharedFile
import com.wangzan101.mika.chat.WorkspaceResolver
import com.wangzan101.mika.cap.sandbox.AttachmentFailure
import com.wangzan101.mika.cap.sandbox.ImportResult
import com.wangzan101.mika.core.agent.QuoteMessage
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.learn.memory.MemoryItem
import com.wangzan101.mika.core.learn.memory.MemoryNote
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.learn.skills.SkillNote
import com.wangzan101.mika.memory.RunNotes
import com.wangzan101.mika.settings.ModelChoice
import com.wangzan101.mika.settings.Prerequisites
import com.wangzan101.mika.takeover.Takeover
import com.wangzan101.mika.task.SteerNote
import com.wangzan101.mika.task.SteerState
import com.wangzan101.mika.task.QueuedFollowUp
import com.wangzan101.mika.task.QueuedSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext
import com.wangzan101.mika.chat.ui.ChatReduce.active
import com.wangzan101.mika.chat.ui.ChatReduce.reduce
import com.wangzan101.mika.chat.ui.ChatReduce.sizeLabel
import com.wangzan101.mika.chat.ui.ChatReduce.where
import com.wangzan101.mika.chat.ui.ChatReduce.withAttachments
import com.wangzan101.mika.files.ui.LibraryAddPlan
import com.wangzan101.mika.files.ui.LibraryAttachmentResult
import com.wangzan101.mika.files.ui.LibraryFileHandle
import com.wangzan101.mika.files.ui.LibraryMergeResult
import com.wangzan101.mika.files.ui.LibraryStaged
import com.wangzan101.mika.settings.ui.models.refresh
import com.wangzan101.mika.ui.ToolLabels

/**
 * State of the chat UI. The step list comes from what was actually done in the run events (activities); the progress line is what the model said in this step,
 * and while waiting for the model only the status shows. What is sent from the composer goes to this conversation's front desk (see [DeskChatOps]); tasks the front desk dispatches run in their own child conversations.
 * The whole process uses one instance, so the steps of a running task are still there when the UI is closed and reopened.
 */
class ChatViewModel(
    internal val scope: CoroutineScope,
    taskState: StateFlow<TaskState>,
    internal val takeoverStage: StateFlow<Takeover.Stage>,
    internal val actions: TaskActions,
    internal val store: ConversationStore,
    /** Turns a package name into the app's display name (for confirmation cards). */
    internal val appLabel: (String) -> String = { it },
    /**
     * Whether the current task has a virtual display. The display is created only when an app is first opened; a task that never created one (pure chat, answerable without the phone) shows no picture-in-picture,
     * and questions and confirmations all stay in chat cards.
     */
    internal val screenOpen: StateFlow<Boolean> = MutableStateFlow(false),
    /**
     * Run record ID of the task that just ended, written by the service before it reports the end; when the end state arrives it is attached to that question-and-answer,
     * so the card has "See how it went". If it changes later, the ended entry is not changed.
     */
    internal val endedRunId: StateFlow<String?> = MutableStateFlow(null),
    /**
     * Run record ID of the task running in the conversation (available from the start of the task; null before it is assigned). Taken per conversation, like [endedRunIds],
     * not from the service's public "shown task": in parallel that may belong to another conversation. Attached while running, so the run timeline can be opened right away.
     */
    internal val liveRunId: (conversationId: String) -> String? = { null },
    /** Run record ID of the most recently ended task of each conversation; when given, it is taken by the card's conversation instead of the one above (which only follows the shown task). */
    internal val endedRunIds: StateFlow<Map<String, String?>>? = null,
    /** The task the service is showing: (conversation, state), written together; the UI accepts the state by the conversation it carries, and states of other conversations do not come in. */
    internal val shownTask: StateFlow<Pair<String, TaskState>?> = MutableStateFlow(null),
    /** Conversations with a running or queued task. */
    internal val activeConversations: StateFlow<List<String>> = MutableStateFlow(emptyList()),
    /** The user's own words of the task running in that conversation; used when switching over and continuing to show it. */
    internal val runGoal: (String) -> String? = { null },
    /** The own state of the task running in that conversation (whichever task the service is showing right now); after switching away it keeps recording the steps of that question-and-answer. */
    internal val runState: (String) -> StateFlow<TaskState>? = { null },
    /** The own takeover progress of the task running in that conversation; used when the question card in the main chat draws takeover buttons for a task in progress. */
    internal val runStage: (String) -> StateFlow<Takeover.Stage>? = { null },
    /** Memory and skill notes added after a task ends, by run ID. */
    internal val runNotes: StateFlow<Map<String, RunNotes>> = MutableStateFlow(emptyMap()),
    internal val learning: LearningActions? = null,
    /** The memory items at this moment (read from encrypted storage); the note text and the "used" content are taken from here each time, and the conversation file stores no content. */
    internal val memoryItems: StateFlow<List<MemoryItem>> = MutableStateFlow(emptyList()),
    /** Whether the sandbox is ready. */
    internal val sandboxReady: StateFlow<Boolean> = MutableStateFlow(false),
    /** Files exported by the current task; cleared by the service when a task starts. */
    internal val sharedFiles: StateFlow<List<SharedFile>> = MutableStateFlow(emptyList()),
    /** Audio generated by the current task and left in the workspace; cleared by the service when a task starts. */
    internal val generatedAudios: StateFlow<List<com.wangzan101.mika.core.agent.GeneratedAudio>> = MutableStateFlow(emptyList()),
    /** Images generated by the current task and left in the workspace; cleared by the service when a task starts. */
    internal val generatedPhotos: StateFlow<List<com.wangzan101.mika.core.agent.GeneratedPhoto>> = MutableStateFlow(emptyList()),
    /** Videos generated by the current task and left in the workspace; cleared by the service when a task starts. */
    internal val generatedVideos: StateFlow<List<com.wangzan101.mika.core.agent.GeneratedVideo>> = MutableStateFlow(emptyList()),
    /** Mini apps saved by the current task and the batches written into mini apps; cleared by the service when a task starts. */
    internal val generatedMiniApps: StateFlow<List<com.wangzan101.mika.core.miniapp.MiniAppMark>> = MutableStateFlow(emptyList()),
    /** Copies the picked files (content URI strings) into inbox/ of the conversation workspace. */
    internal val importAttachments: suspend (conversationId: String, uris: List<String>) -> ImportResult = { _, _ -> ImportResult(emptyList(), emptyList()) },
    /** Reads the name, size and whether it is a photo of the picked files (content URI strings); the caller moves the disk reads to a background thread. */
    internal val describeAttachments: suspend (uris: List<String>) -> List<PendingAttachment> = { uris -> uris.map { PendingAttachment(it, it.substringAfterLast('/'), 0L) } },
    /** How tools are worded in step lines. */
    internal val toolLabels: ToolLabels = ToolLabels(),
    /** What the shown task actually did (activities in the run events). */
    internal val activities: StateFlow<List<RunEvent.Activity>> = MutableStateFlow(emptyList()),
    /** Steer messages the shown task received and where they went. */
    internal val steers: StateFlow<List<SteerNote>> = MutableStateFlow(emptyList()),
    /** While a call is waiting for the owner's reply, the next message sent in this conversation goes to the call (returns true, starts no task and does not steer); returns false when not waiting. */
    internal val ownerAnswer: (conversationId: String, text: String) -> Boolean = { _, _ -> false },
    /** The queue of the whole process; only items of the current conversation not yet taken by the service are used here. */
    private val followUps: StateFlow<List<QueuedFollowUp>> = MutableStateFlow(emptyList()),
    /** Runs (run IDs) that are writing a wrap-up note after a stop; that turn shows "Wrapping up what was done…" below it. */
    internal val summarizing: StateFlow<Set<String>> = MutableStateFlow(emptySet()),
    /** Clock for measuring elapsed time (milliseconds). */
    internal val clock: () -> Long = System::currentTimeMillis,
    /** What deleting a conversation takes along with it (see `ConversationDeleter.impact`). */
    internal val deletionImpact: (String) -> DeleteImpact = { DeleteImpact(runningTask = false, schedules = 0) },
    /** Deletes a conversation and everything that belongs to it (see `ConversationDeleter.delete`). */
    internal val removeConversation: suspend (String) -> Unit = {},
    /** The page kept running in the background after a task ends (at most one globally); the chat screen shows a row under the turn it came from, and the top bar says "1 web page running in the background". */
    val keptPage: StateFlow<KeptPage?> = MutableStateFlow(null),
    /** Closes the kept page (the user tapped "Close" on that row). */
    private val closeKept: () -> Unit = {},
    /** When branching, copies inbox/ (attachments) and the generated audio, images and videos (out/audio, out/images, out/video) of the source conversation workspace; without it injected, only the turns are copied. */
    internal val branchWorkspace: BranchWorkspace? = null,
    /** Branch title: adds a localized suffix after the source title or the first message (truncated when too long); unchanged by default. */
    internal val branchTitle: (String) -> String = { it },
    /** Persistence of system share drafts; internal image file names become content addresses of this app's provider. */
    internal val sharedDrafts: SharedDraftStore? = null,
    internal val sharedDraftUri: (SharedDraftAttachment) -> String = { it.fileName },
    /** Where reading and writing conversation records and copying branches happen. */
    internal val io: CoroutineContext = Dispatchers.IO,
    /** While learning from the user, do not start another task, and do not record this message as started. */
    internal val teaching: () -> Boolean = { false },
    internal val onTeachingBlocked: () -> Unit = {},
    /** The user paused Mika: this message is not sent (does not go to the front desk, starts no task), and a notice is shown. */
    internal val paused: () -> Boolean = { false },
    internal val onPausedBlocked: () -> Unit = {},
    /** Reads an answer aloud; does nothing when no voice model is configured. */
    private val speakText: suspend (String) -> Unit = {},
    private val stopVoice: () -> Unit = {},
    private val voicePlayback: StateFlow<com.wangzan101.mika.voice.VoicePlayback> =
        MutableStateFlow(com.wangzan101.mika.voice.VoicePlayback.Idle),
    private val voiceReady: StateFlow<Boolean> = MutableStateFlow(false),
    /** Read every finished answer aloud automatically; off by default. */
    internal val autoRead: StateFlow<Boolean> = MutableStateFlow(false),
    /** Plays a piece of audio in the workspace (conversation ID, path); does nothing by default. */
    private val playAudio: suspend (String, String) -> Unit = { _, _ -> },
    /** Opens a video in the workspace with the system player (conversation ID, path); does nothing by default. */
    private val playVideo: suspend (String, String) -> Unit = { _, _ -> },
    /** Takes the first frame of a video in the workspace as its cover (conversation ID, path); null when it cannot be taken. */
    private val videoPosterLoader: suspend (String, String) -> android.graphics.Bitmap? = { _, _ -> null },
    private val voiceFailed: (String) -> Unit = {},
    /** Project group list and the entry point for deleting projects; when null, everything shows as plain conversations. */
    internal val projectStore: ProjectStore? = null,
    internal val projectDeletionImpact: (String) -> ProjectDeleteImpact = { ProjectDeleteImpact(0, 0, 0) },
    internal val removeProject: suspend (String) -> Unit = {},
    internal val workspaceResolver: WorkspaceResolver? = null,
    /** Read-only catalog of conversation main models; when not injected (old tests/previews) the model entry point is not shown. */
    internal val mainModels: MainModelCatalog? = null,
    /** Chat goes through the front desk: typed text goes to this conversation's front desk, and dispatched tasks show as cards; when not given (only in tests) it starts tasks directly as before. */
    desk: DeskChatDeps? = null,
) {
    internal val session = ChatSession(this)
    internal val live = ChatLiveFollow(this, session)
    internal val chats = ChatConversationOps(this, session)
    internal val branching = ChatBranchOps(this, session)
    internal val attaching = ChatAttachmentOps(this, session)
    internal val drafting = ChatDraftOps(this, session)
    internal val sending = ChatSendOps(this, session)
    internal val noting = ChatNoteOps(this, session)
    internal val desking: ChatDesk? = desk?.let { ChatDesk(this, session, it) }

    /** The front desk handling this conversation; null when there is no front desk, or when this is the conversation of a subtask the front desk dispatched (talk to the task directly as before, see [ChatDesk.handles]). */
    internal fun deskFor(conversationId: String?): ChatDesk? = desking?.takeIf { it.handles(conversationId) }
    private var autoReadKey by session::autoReadKey
    private val _ui = session._ui
    private val _jump = session._jump
    private val drafts = session.drafts
    private val _deleted = session._deleted
    private val deleting = session.deleting
    private val _branchCopy = session._branchCopy
    private val _deleteBatch = session._deleteBatch

    /** Project group list; when empty or not injected, project groups are not shown. */
    val projects: StateFlow<List<Project>> = projectStore?.projects ?: MutableStateFlow(emptyList())
    private val _collapsedProjects = MutableStateFlow<Set<String>>(emptySet())
    val collapsedProjects: StateFlow<Set<String>> = _collapsedProjects.asStateFlow()

    fun toggleProjectCollapsed(projectId: String) {
        _collapsedProjects.update { if (projectId in it) it - projectId else it + projectId }
    }

    /** The user closed the page kept in the background from the chat screen. */
    fun closeKeptPage() = closeKept()

    /** Speaking state; the "Read aloud/Stop" button under an answer follows it. */
    val voice: StateFlow<com.wangzan101.mika.voice.VoicePlayback> get() = voicePlayback

    /** Whether a usable voice model exists; when not, the read-aloud entry point is not shown. */
    val canSpeak: StateFlow<Boolean> get() = voiceReady

    fun speak(text: String) {
        scope.launch {
            try {
                speakText(text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 한국향 포크: 모델 오류의 글자는 중국어뿐이라 화면 언어의 사유로 바꾼다
                voiceFailed(tr(R.string.task_error, ErrorReason.text(e)))
            }
        }
    }

    fun stopSpeaking() = stopVoice()

    /** Plays a piece of audio generated in this turn; does nothing without a conversation ID. */
    fun playAudio(path: String) {
        val id = _ui.value.conversationId ?: return
        scope.launch { playAudio(id, path) }
    }

    /** Opens a video generated in this turn with the system player; the file is in the workspace of the [owner] conversation (the task's child conversation for front desk reports); null means the current conversation. */
    fun playVideo(path: String, owner: String? = null) {
        val id = owner ?: _ui.value.conversationId ?: return
        scope.launch { playVideo.invoke(id, path) }
    }

    /** Cover (first frame) of a video card; returns null when it cannot be taken. */
    suspend fun loadVideoPoster(path: String, owner: String? = null): android.graphics.Bitmap? {
        val id = owner ?: _ui.value.conversationId ?: return null
        return videoPosterLoader(id, path)
    }

    val ui: StateFlow<ChatUi> = _ui.asStateFlow()
    val jump: StateFlow<ChatJump?> = _jump.asStateFlow()

    /** The choice of a conversation not yet materialized is kept by the process-level [ConversationStore]; it is written to the side file only when the first message is accepted. */
    private val materializedMainChoices = mutableSetOf<String>()

    internal fun refreshMainModel() {
        val catalog = mainModels
        if (catalog == null) {
            _ui.update { it.copy(mainModel = MainModelUi()) }
            return
        }
        val id = _ui.value.conversationId
        val saved = when {
            store.hasPendingMainChoice(id) -> store.pendingMainChoice(id)
            id != null && (id in materializedMainChoices || store.exists(id)) -> runCatching { store.settings(id).main }.getOrNull()
            else -> null
        }
        val usable = catalog.usable(saved)
        val effort = when {
            store.hasPendingMainChoice(id) -> store.pendingSettings(id)?.effort
            id != null && (id in materializedMainChoices || store.exists(id)) -> runCatching { store.settings(id).effort }.getOrNull()
            else -> null
        }
        val global = catalog.globalLabel()
        val options = catalog.options()
        val model = MainModelUi(
            available = global != null || options.isNotEmpty() || usable != null,
            override = saved,
            label = if (saved != null && usable != null) catalog.label(usable) else global,
            group = usable?.let(catalog::isGroup) == true,
            fallback = saved != null && usable == null,
            globalLabel = global,
            options = options,
            effort = effort,
            globalEffort = catalog.globalReasoningEffort(),
            efforts = catalog.reasoningLevels(usable),
        )
        _ui.update { it.copy(mainModel = model) }
    }

    /** The choice affects only the next task; a running task keeps using the model snapshot frozen when it started. */
    fun chooseMainModel(choice: ModelChoice?) {
        val catalog = mainModels ?: return
        if (choice != null && catalog.usable(choice) == null) return
        val id = _ui.value.conversationId
        updateSettings { it.copy(main = choice) }
    }

    /** Thinking effort level of this conversation's main model; null follows the global setting. Also affects only the next task. */
    fun chooseReasoningEffort(effort: String?) {
        if (mainModels == null) return
        updateSettings { it.copy(effort = effort) }
    }

    private fun updateSettings(change: (ConversationSettings) -> ConversationSettings) {
        val id = _ui.value.conversationId
        if (id != null && (id in materializedMainChoices || store.exists(id))) {
            if (!store.setSettings(id, change(store.settings(id)))) return
            store.clearPendingMainChoice(id)
        } else {
            store.setPendingSettings(id, change(store.pendingSettings(id) ?: ConversationSettings()))
        }
        refreshMainModel()
    }

    /** Reads the effective choice at this moment when the front desk builds the model; the first-message choice not yet persisted to disk is included. */
    internal fun effectiveMainModelChoice(id: String?): ModelChoice? =
        if (store.hasPendingMainChoice(id)) store.pendingMainChoice(id)
        else id?.let { runCatching { store.settings(it).main }.getOrNull() }

    /** Binds the choice when the draft ID is settled; moves it back to the null key after the front desk rejects it. */
    internal fun bindPendingMainModel(id: String) = store.movePendingMainChoice(null, id)

    internal fun unbindPendingMainModel(id: String) = store.movePendingMainChoice(id, null)

    internal fun flushPendingMainModel(id: String) {
        if (!store.hasPendingMainChoice(id)) return
        val pending = store.pendingSettings(id) ?: return
        if (store.setSettings(id, pending)) {
            store.clearPendingMainChoice(id)
            materializedMainChoices += id
        }
    }

    internal fun clearUnnumberedMainChoice() = store.clearPendingMainChoice(null)

    /** Drafts whose first message has not been sent can also be found again from the sidebar; conversations with history keep their original title in the sidebar. */
    val draftConversations = combine(drafts, _ui) { saved, current ->
        val all = saved + listOfNotNull(current.conversationId?.let { it to current.draft() }).toMap()
        all.filterValues { it.hasContent }.map { (id, draft) ->
            ConversationSummary(id,
                ChatCopy.plainTitle(draft.input).takeIf { it.isNotBlank() }
                    ?: draft.attachments.firstOrNull()?.name ?: tr(R.string.chat_new), 0L,
                projectId = session.projectFor(id) ?: draft.projectId)
        }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    val deleted: StateFlow<Set<String>> = _deleted.asStateFlow()
    val branchCopy: StateFlow<BranchCopyResult?> = _branchCopy.asStateFlow()

    /** Conversations other than the one on screen that have a running or queued task (the "n other tasks running" at the top). */
    val otherRunning: StateFlow<List<String>> = combine(activeConversations, _ui.map { it.conversationId }.distinctUntilChanged()) { active, current ->
        active.filter { it != current }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    init {
        scope.launch { shownTask.collect { t -> if (t != null) live.onShown(t.first, t.second) } }
        // Queue bar: shows only items of the current conversation that were explicitly queued and not yet taken by the service; fallback is shown by SteerState.Next on the steer row.
        // Combined with the whole ChatUi (not just conversationId): when switching conversations or rebuilding ChatUi, the queue must be restored even if the ID did not change.
        scope.launch {
            combine(followUps, _ui) { list, ui ->
                val id = ui.conversationId
                if (id == null) emptyList() else list.filter {
                    it.conversationId == id && !it.claimed && it.source == QueuedSource.Explicit
                }
            }.collect { queued -> _ui.update { if (it.queued == queued) it else it.copy(queued = queued) } }
        }
        // Whoever saved into the conversation on screen (floating capsule, scheduled task, here), fill it in from the saved copy
        scope.launch {
            store.changes.collect { id ->
                if (id == _ui.value.conversationId) {
                    // Comes once for every turn saved while a task runs: the whole conversation JSON is read and parsed in the background, and only the merge happens back on the main thread
                    val records = kotlinx.coroutines.withContext(io) { session.savedRecords(id) }
                    if (id == _ui.value.conversationId) {
                        live.syncSaved(id, session.saved(records))
                        refreshMainModel()
                    }
                }
                // Someone saved into a deleted conversation again: list it again
                if (id in _deleted.value && id !in deleting && store.turns(id).isNotEmpty()) _deleted.update { it - id }
            }
        }
        // In parallel, only collect the takeover progress of the task of the conversation on screen
        scope.launch {
            takeoverStage.collect { s -> if (session.ownTask()) _ui.update { it.copy(takeoverStage = s) } }
        }
        // Only accept criteria newly listed while the task runs: the old value at subscription may be from the previous task
        // Whether there is a display is per task, like the state: in parallel, only collect the one of the task of the conversation on screen
        scope.launch { screenOpen.collect { if (it && session.ownTask()) live.onScreenOpened() } }
        scope.launch { sandboxReady.collect { r -> _ui.update { it.copy(attachEnabled = r) } } }
        scope.launch { sharedFiles.collect { if (session.ownTask()) live.onSharedFiles(it) } }
        scope.launch { autoRead.collect { if (!it) autoReadKey = null } }
        scope.launch { generatedAudios.collect { if (session.ownTask()) live.onAudios(it) } }
        scope.launch { generatedPhotos.collect { if (session.ownTask()) live.onPhotos(it) } }
        scope.launch { generatedVideos.collect { if (session.ownTask()) live.onVideos(it) } }
        scope.launch { generatedMiniApps.collect { if (session.ownTask()) live.onMiniApps(it) } }
        scope.launch { runNotes.collect { notes -> _ui.update { ui -> ui.copy(exchanges = ui.exchanges.map { session.withNotes(it, notes) }) } } }
        scope.launch { activities.collect { if (session.ownTask()) live.onActivities(it) } }
        scope.launch { steers.collect { if (session.ownTask()) live.onSteers(it) } }
        // A task may be registered in the task list (so its user's own words become available) later than its first state: fill in the words for the question-and-answer picked up at that point
        scope.launch { activeConversations.collect { live.fillGoal() } }
        scope.launch { summarizing.collect { set -> _ui.update { ui -> ui.copy(exchanges = ui.exchanges.map { session.withSummarizing(it, set) }) } } }
        mainModels?.let { catalog -> scope.launch { catalog.changes.collect { refreshMainModel() } } }
        // Shared attachments have private copies and can be restored; only the current conversation's draft goes into the composer, the rest stay in their own drafts.
        sharedDrafts?.readAll()?.forEach { draft ->
            drafts.update { it + (draft.conversationId to ComposerDraft(input = draft.text,
                attachments = session.sharedAttachments(draft), sharedDraft = draft)) }
        }
        desking?.start()
        val current = store.currentChat() as? CurrentChat.Open
        val pending = sharedDrafts?.readPending()?.takeIf { current != null && it.conversationId == current.id }
        if (current != null && (current.id in drafts.value || pending != null)) {
            _ui.value = session.restoreDraft(_ui.value.rebuildForConversation(conversationId = current.id, exchanges = session.saved(current.id)))
                .copy(pendingSharedDraft = pending)
        }
        refreshMainModel()
    }

    val deleteBatch: StateFlow<DeleteBatch?> = _deleteBatch.asStateFlow()

    /** The app or website being operated (the latest activity with a target); used for the top bar subtitle "Working in …". Null when there is none. */
    fun livePlace(ex: Exchange): String? =
        ex.activities.lastOrNull { !it.target.isNullOrBlank() }?.target?.let { where(it, appLabel) }

    /** The user's own words of the task running in that conversation; used as the title of the entry under "Running" in the sidebar that is not yet saved in the conversation list. */
    fun runningGoal(conversationId: String): String? = runGoal(conversationId)

    // ChatSession
    fun busy() = session.busy()

    // ChatLiveFollow
    fun refresh() = live.refresh()

    // ChatConversationOps
    fun switchTo(conversationId: String) = chats.switchTo(conversationId)
    fun openWorkflowConversation(conversationId: String) = chats.openWorkflowConversation(conversationId)
    fun openPersonalTask(conversationId: String) = chats.openPersonalTask(conversationId)
    fun openConversationAt(id: String, target: ChatTarget) = chats.openConversationAt(id, target)

    /** Voice call records of this conversation (for the chat screen to draw call start/end lines); empty without a conversation. */
    fun calls(conversationId: String?): kotlinx.coroutines.flow.Flow<List<com.wangzan101.mika.chat.ConversationCall>> =
        conversationId?.let(store::observeCalls) ?: kotlinx.coroutines.flow.flowOf(emptyList())
    /** Titles that the conversations of the tasks the front desk dispatched have already got (used for "tasks in this chat"); ones without a title yet are not included. */
    suspend fun deskTaskTitles(ids: List<String>): Map<String, String> =
        kotlinx.coroutines.withContext(io) { ids.mapNotNull { id -> store.title(id)?.let { id to it } }.toMap() }
    fun consumeJump(jump: ChatJump) = chats.consumeJump(jump)
    fun createProject(name: String): Result<Project>? = chats.createProject(name)
    fun renameProject(projectId: String, name: String): Result<Project>? = chats.renameProject(projectId, name)
    fun projectDeleteImpact(projectId: String): ProjectDeleteImpact = chats.projectDeleteImpact(projectId)
    fun deleteProject(projectId: String) = chats.deleteProject(projectId)
    fun openConversation(id: String) = chats.openConversation(id)
    fun newConversation(projectId: String? = null) = chats.newConversation(projectId)
    fun currentRunning(): Boolean = chats.currentRunning()
    fun deleteImpact(id: String): DeleteImpact = chats.deleteImpact(id)
    fun deleteConversation(id: String) = chats.deleteConversation(id)
    fun clearDeleteBatch() = chats.clearDeleteBatch()
    fun deleteConversations(ids: Collection<String>) = chats.deleteConversations(ids)
    fun renameConversation(id: String, title: String) = chats.renameConversation(id, title)
    fun setPinned(id: String, pinned: Boolean) = chats.setPinned(id, pinned)
    fun archiveConversation(id: String): Boolean = chats.archiveConversation(id)
    fun unarchiveConversation(id: String) = chats.unarchiveConversation(id)
    fun unarchiveConversations(ids: Collection<String>) = chats.unarchiveConversations(ids)
    fun archiveConversations(ids: Collection<String>): Int = chats.archiveConversations(ids)

    // ChatBranchOps
    fun branchTurn(key: String): Int? = branching.branchTurn(key)
    fun retryTurn(key: String): Int? = branching.retryTurn(key)
    fun clearBranchCopy() = branching.clearBranchCopy()
    suspend fun branchFrom(throughTurn: Int): String? = branching.branchFrom(throughTurn)
    suspend fun branchBefore(turn: Int): BranchRetry? = branching.branchBefore(turn)

    // ChatAttachmentOps
    fun attach(uris: List<String>, conversationId: String? = _ui.value.conversationId) = attaching.attach(uris, conversationId)
    internal fun importDeviceAttachments(conversationId: String, paths: List<String>, copy: suspend (String, String) -> com.wangzan101.mika.core.workspace.DeviceFileImport) = attaching.importDeviceAttachments(conversationId, paths, copy)
    fun libraryTargetConversation(): String = attaching.libraryTargetConversation()

    /** ID of the current conversation; when it is still a blank new chat, claims the next one (the chat screen stays on it), for entry points such as calls that must land in the current conversation. */
    fun claimConversation(): String = session.draftConversation()
    fun planLibraryAttachments(conversationId: String, sources: List<LibraryFileHandle>): LibraryAddPlan? = attaching.planLibraryAttachments(conversationId, sources)
    fun addLibraryAttachments(conversationId: String, items: List<LibraryStaged>, overLimit: Int = 0): LibraryMergeResult = attaching.addLibraryAttachments(conversationId, items, overLimit)
    fun addLibraryAttachment(conversationId: String, item: PendingAttachment, source: LibraryFileHandle? = null, release: () -> Unit = {}): LibraryAttachmentResult = attaching.addLibraryAttachment(conversationId, item, source, release)
    fun toggleAttachment(item: PendingAttachment): Boolean = attaching.toggleAttachment(item)
    fun removeAttachment(uri: String) = attaching.removeAttachment(uri)
    fun dismissRejected() = attaching.dismissRejected()

    // ChatDraftOps
    fun withDrafts(history: List<ConversationSummary>): List<ConversationSummary> = drafting.withDrafts(history)
    fun input(text: String) = drafting.input(text)
    internal fun saveDraftTexts(): List<String> = drafting.saveDraftTexts()
    internal fun restoreDraftTexts(saved: List<String>) = drafting.restoreDraftTexts(saved)
    fun openSharedDraft(
        prepared: SharedDraft,
        inCurrentConversation: Boolean = false,
        rejected: List<AttachmentFailure> = emptyList(),
        overLimit: Int = 0,
    ): Boolean = drafting.openSharedDraft(prepared, inCurrentConversation, rejected, overLimit)
    fun confirmPendingSharedDraft(): Boolean = drafting.confirmPendingSharedDraft()
    fun cancelPendingSharedDraft() = drafting.cancelPendingSharedDraft()

    // ChatSendOps
    fun quote(from: QuoteMessage.From, text: String) = sending.quote(from, text)
    fun clearQuote() = sending.clearQuote()
    fun send(text: String, check: Prerequisites.Check): Boolean = sending.send(text, check)
    fun startQueued() = sending.startQueued()
    fun cancelQueued(id: String): Boolean = sending.cancelQueued(id)
    fun editQueued(id: String): String? = sending.editQueued(id)
    fun withdrawSteer(messageId: String): Boolean = sending.withdrawSteer(messageId)
    fun editSteer(messageId: String): String? = sending.editSteer(messageId)
    fun editableTurn(key: String): Int? = sending.editableTurn(key)
    fun startEditMessage(turnIndex: Int): Boolean = sending.startEditMessage(turnIndex)
    fun cancelEditMessage() = sending.cancelEditMessage()
    fun hasPendingEditChanges(): Boolean = sending.hasPendingEditChanges()
    fun saveEditOnly(): Boolean = sending.saveEditOnly()
    fun saveEditAndResend(check: Prerequisites.Check): Boolean = sending.saveEditAndResend(check)
    fun resendEditedTurn(turnIndex: Int, check: Prerequisites.Check): Boolean = sending.resendEditedTurn(turnIndex, check)
    fun dismissBlocked() = sending.dismissBlocked()
    fun cancel() = sending.cancel()
    fun resume() = sending.resume()
    fun takeOver() = sending.takeOver()
    fun handBack() = sending.handBack()
    fun finishedMyself() = sending.finishedMyself()
    fun skip() = sending.skip()
    fun answer(text: String) = sending.answer(text)
    fun approve(key: Int) = sending.approve(key)
    fun approveForTask(key: Int) = sending.approveForTask(key)
    fun decline(key: Int) = sending.decline(key)
    fun expandPip() = sending.expandPip()
    fun attendPip() = sending.attendPip()
    fun collapsePip() = sending.collapsePip()
    fun closePip() = sending.closePip()
    fun reopenPip() = sending.reopenPip()
    fun togglePipSound() = sending.togglePipSound()

    /** Makes the service show task [taskId] dispatched by the front desk (its conversation ID is the task ID): the small view switches its frame, and the conversation on screen stays the same. */
    fun showDeskScreen(taskId: String) = actions.show(taskId)

    /** Sound toggle in the small view of a task dispatched by the front desk. */
    fun togglePipSoundIn(taskId: String) = actions.togglePipSoundIn(taskId)

    // ChatDesk
    /** Whether the chat screen is on screen: when it is, the front desk says one line on the page for background reports; when not, they go to the catch-all (written back to the conversation, notification sent). */
    fun pageShown(shown: Boolean) { desking?.pageShown(shown) }

    /** A task dispatched by the front desk is asking a question, and the user tapped [words] on the question card. */
    fun answerDeskTask(taskId: String, words: String) { desking?.answer(taskId, words) }

    /** Stop button of the composer: stops everything going on in this conversation: the directly running task, the front desk's unfinished reply, and every task the front desk dispatched. */
    fun stopAll() {
        if (ui.value.composer == ComposerMode.Busy) cancel()
        desking?.stopAll()
    }

    /** Stops one task dispatched by the front desk. */
    fun cancelDeskTask(taskId: String) { desking?.cancel(taskId) }

    /** Buttons on the question card when a task in progress ([taskId] is the conversation it runs in) needs you to act: they act on this one only; stopping still goes through Mika. */
    internal fun deskNeedOps(taskId: String) = NeedOps(
        cancel = { cancelDeskTask(taskId) }, resume = { actions.resumeIn(taskId) }, takeOver = { actions.takeOverIn(taskId) },
        handBack = { actions.handBackIn(taskId) }, finishedMyself = { actions.finishedMyselfIn(taskId) }, skip = { actions.skipIn(taskId) },
        approve = { actions.approveIn(taskId, it) }, decline = { actions.declineIn(taskId, it) },
        approveForTask = { actions.approveForTaskIn(taskId, it) },
    )

    // ChatNoteOps
    fun noteText(note: MemoryNote): String = noting.noteText(note)
    fun undoNote(runId: String, note: MemoryNote) = noting.undoNote(runId, note)
    fun approveNote(runId: String, note: MemoryNote) = noting.approveNote(runId, note)
    fun rejectNote(runId: String, note: MemoryNote) = noting.rejectNote(runId, note)
    fun usedMemoryTexts(ids: List<String>): List<String> = noting.usedMemoryTexts(ids)
    fun viewSkill(note: SkillNote) = noting.viewSkill(note)
    fun restoreSkill(runId: String, note: SkillNote) = noting.restoreSkill(runId, note)
    fun deleteSkill(runId: String, note: SkillNote) = noting.deleteSkill(runId, note)
    fun restoreRoute(runId: String, note: SkillNote) = noting.restoreRoute(runId, note)
    fun deleteRoute(runId: String, note: SkillNote) = noting.deleteRoute(runId, note)

    companion object {
        const val DONE_LINGER_MS = 3_000L

        internal fun reduce(ex: Exchange, s: TaskState, appLabel: (String) -> String = { it }, toolLabel: (String) -> String = { it }): Exchange =
            ChatReduce.reduce(ex, s, appLabel, toolLabel)

        internal fun withAttachments(text: String, files: List<Pair<String, Long>>): String = ChatReduce.withAttachments(text, files)

        fun sizeLabel(bytes: Long): String = ChatReduce.sizeLabel(bytes)
    }
}
