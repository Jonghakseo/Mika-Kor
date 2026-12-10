// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import android.graphics.Bitmap
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import com.wangzan101.mika.BuildConfig
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.browser.UserBrowser
import com.wangzan101.mika.cap.phone.PhoneServices
import com.wangzan101.mika.cap.phone.display.AgentDisplay
import com.wangzan101.mika.cap.phone.display.PhoneViewport
import com.wangzan101.mika.cap.phone.display.PipInput
import com.wangzan101.mika.cap.phone.display.phoneViewport
import com.wangzan101.mika.cap.sandbox.AndroidSandbox
import com.wangzan101.mika.cap.sandbox.SandboxDirs
import com.wangzan101.mika.cap.sandbox.SandboxState
import com.wangzan101.mika.cap.sandbox.WorkspaceKey
import com.wangzan101.mika.chat.ConversationStore
import com.wangzan101.mika.chat.SharedFile
import com.wangzan101.mika.chat.WorkspaceResolver
import com.wangzan101.mika.core.action.ConfirmChoice
import com.wangzan101.mika.core.agent.AgentLoop
import com.wangzan101.mika.core.agent.FailKind
import com.wangzan101.mika.core.agent.JudgedOutcome
import com.wangzan101.mika.core.agent.LearnGate
import com.wangzan101.mika.core.agent.NoticeTurn
import com.wangzan101.mika.core.agent.OutcomeJudge
import com.wangzan101.mika.core.agent.RunOutcome
import com.wangzan101.mika.core.agent.StopSummary
import com.wangzan101.mika.core.agent.TaskStages
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.agent.Turn
import com.wangzan101.mika.core.assembly.toolDispatcher
import com.wangzan101.mika.core.miniapp.PageValues
import com.wangzan101.mika.core.run.ChildAgentRunner
import com.wangzan101.mika.core.model.ModelSession
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.run.record.RunSink
import com.wangzan101.mika.core.run.ResourceScope
import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.core.run.Delivery
import com.wangzan101.mika.core.run.ManualControl
import com.wangzan101.mika.core.run.RunInbox
import com.wangzan101.mika.core.run.RunOrigin
import com.wangzan101.mika.core.run.RunProvenance
import com.wangzan101.mika.core.model.usage.PriceBook
import com.wangzan101.mika.core.model.usage.RunUsageTally
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.memory.MemoryRuntime
import com.wangzan101.mika.record.RunHandle
import com.wangzan101.mika.record.RunStore
import com.wangzan101.mika.knowledge.FileRouteStore
import com.wangzan101.mika.settings.FeatureFlags
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.settings.RunApproval
import com.wangzan101.mika.settings.imageModel
import com.wangzan101.mika.settings.ttsModel
import com.wangzan101.mika.settings.videoModel
import com.wangzan101.mika.takeover.Takeover
import com.wangzan101.mika.voice.model.settingsProtocol
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Routing for turning sound back on from the overlay: only a takeover that really put the app in the user's hands handles it; the takeover object exists from the moment the task starts running,
 * so returning early just because it is non-null is wrong. Waiting for takeover, web takeover, or no takeover target all fall through to the normal phone audio path.
 */
internal fun restorePipSound(takeover: Takeover?, restorePhone: () -> Unit) {
    if (takeover?.unmute() != true) restorePhone()
}

/** Routing for muting again from the overlay; same conditions as [restorePipSound]. */
internal fun mutePipSound(takeover: Takeover?, mutePhone: () -> Unit) {
    if (takeover?.muteBack() != true) mutePhone()
}

/** Resolve file-transcription exposure when phone tools are assembled; a stale voice selection only removes this tool. */
internal fun taskTranscribePort(
    origin: RunOrigin,
    stt: com.wangzan101.mika.voice.model.SttSelectionController,
    legacyPort: () -> com.wangzan101.mika.core.cap.transcribe.TranscribePort?,
    migratedPort: () -> com.wangzan101.mika.core.cap.transcribe.TranscribePort,
): com.wangzan101.mika.core.cap.transcribe.TranscribePort? {
    if (origin != RunOrigin.Ui) return null
    if (!stt.migrated) return legacyPort()
    return try {
        if (stt.batchModel() == null) null else migratedPort()
    } catch (_: com.wangzan101.mika.voice.model.VoiceModelError) {
        null
    }
}

private val priceBook by lazy { PriceBook(ProviderStore.modelHttp) }

/**
 * All the state of one task: virtual display, loop, gate, takeover, muting, watching. [TaskService] only handles the service lifecycle, intent dispatch and notifications.
 * This task's own flows are mirrored to the service's public flows only while it is the "shown" task ([service.taskState.shownRun]);
 * writes from other tasks, or from an old task replaced by a new one, land only in their own copy and don't overwrite the shown one.
 * [scope] is the service's scope: side coroutines hang under it and are not cancelled together with the task coroutine; [execute] cancels them at the finish.
 * [slot] determines its notification IDs and button request codes.
 */
class TaskRun(
    val conversationId: String,
    val goal: String,
    internal val service: TaskService,
    private val scope: CoroutineScope,
    val slot: Int = 0,
) : ScreenControl {
    override val manualControl = ManualControl { (pipInput.value as? PipInputImpl)?.cancelActiveTouch() }
    internal data class ManualTarget(val port: com.wangzan101.mika.core.screen.uistate.ScreenPort, val identity: String, val width: Int, val height: Int, val inputWidth: Int, val inputHeight: Int)
    private var manualTarget: ManualTarget? = null
    internal var manualTargetNow: (suspend () -> ManualTarget?)? = null

    /** Only grant takeover of the current run's actual frame; don't open input when a main-screen takeover already exists or there is no frame. */
    override suspend fun beginScreenControl(): Boolean = beginScreenControl(ManualControl.Session())

    internal suspend fun beginScreenControl(session: ManualControl.Session): Boolean {
        if (stopPressed || job?.isActive != true || !manualControl.begin(session = session)) return false
        return try {
            val ready = manualControl.userInput(session) {
                val target = manualTargetNow?.invoke() ?: return@userInput false
                manualTarget = target
                true
            } == true
            if (ready) loop?.state?.value?.let(::publish) else endScreenControl(session)
            ready
        } catch (e: CancellationException) {
            withContext(NonCancellable) { endScreenControl(session) }
            throw e
        } catch (_: Exception) {
            endScreenControl(session)
            false
        }
    }

    private suspend fun endScreenControl(session: ManualControl.Session? = null): Boolean {
        var released = false
        manualControl.end(session) {
            manualTarget = null
            released = manualControl.state.value == ManualControl.State.Manual
            true
        }
        loop?.state?.value?.let(::publish)
        return released
    }

    override suspend fun continueAfterScreenControl() {
        val waitingTakeover = takeover?.stage?.value == Takeover.Stage.Waiting
        endScreenControl()
        if (waitingTakeover) takeover?.handBack()
    }

    /** After an explicit tap on "Continue" the task completes the hand-back; collapsing the small view doesn't cancel it. */
    internal fun continueAfterPipControl(): Deferred<Unit> {
        val session = manualControl.currentSession
        val waiting = takeover?.takeIf { it.stage.value == Takeover.Stage.Waiting }
        val waitKey = waiting?.waitKey
        return scope.async {
            if (session != null && endScreenControl(session)) waiting?.handBack(waitKey)
        }
    }

    /** Leaving the small view only hands back the control it took; the task can still wait for the user to confirm the takeover result. */
    internal fun releaseScreenControl(session: ManualControl.Session) {
        scope.launch { endScreenControl(session) }
    }

    internal suspend fun pipTargetReady(displayId: Int): Boolean {
        val target = manualTarget ?: return false
        val current = manualTargetNow?.invoke() ?: return false
        // The preview resolution may change; touch points are still mapped by the logical size of the same display.
        return current.identity == "phone:$displayId" && current.identity == target.identity &&
            current.inputWidth == target.inputWidth && current.inputHeight == target.inputHeight
    }

    private suspend fun manualInput(width: Int, height: Int, act: suspend (ManualTarget) -> com.wangzan101.mika.core.screen.uistate.ActionResult): Boolean {
        val version = manualControl.version
        return manualControl.userInput {
            if (manualControl.version != version) return@userInput false
            val current = manualTargetNow?.invoke() ?: return@userInput false
            val target = manualTarget ?: return@userInput false
            if (target.identity != current.identity || width != current.width || height != current.height ||
                target.width != width || target.height != height || target.inputWidth != current.inputWidth || target.inputHeight != current.inputHeight) return@userInput false
            try { target.port.checkAppAccess(); act(target) is com.wangzan101.mika.core.screen.uistate.ActionResult.Ok }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { false }
        } ?: false
    }

    @Volatile internal var activePhoneDisplay: AgentDisplay? = null
    private var appliedViewport: Pair<Int, PhoneViewport>? = null

    override suspend fun resizeScreen(width: Int, height: Int): Boolean {
        if (width < 64 || height < 64 || job?.isActive != true) return false
        // The web page's mobile/desktop viewport is managed by the browser itself; this adjusts the background phone display.
        if (runState._webOpen.value) return false
        val display = activePhoneDisplay ?: return false
        val viewport = phoneViewport(width, height, service.resources.displayMetrics.densityDpi)
        if (appliedViewport == (display.displayId to viewport)) return true
        return manualControl.reconfigure {
            withContext(NonCancellable) {
                if (runState._webOpen.value || job?.isActive != true || activePhoneDisplay !== display || takeover?.handedOver == true) return@withContext false
                if (!display.resize(viewport.width, viewport.height, viewport.dpi)) return@withContext false
                appliedViewport = display.displayId to viewport
                manualTarget = manualTarget?.takeIf { it.identity == "phone:${display.displayId}" }?.copy(
                    width = display.previewWidth, height = display.previewHeight, inputWidth = display.width, inputHeight = display.height)
                // Before the new Surface's first frame, input from the old frame isn't accepted; the task stays on the same displayId.
                withTimeoutOrNull(2_000) { display.frames.filterNotNull().first() }
                true
            }
        }
    }

    override suspend fun touchScreen(width: Int, height: Int, x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long, swipe: Boolean): Boolean {
        if (width <= 0 || height <= 0 || x1 !in 0 until width || x2 !in 0 until width || y1 !in 0 until height || y2 !in 0 until height) return false
        return manualInput(width, height) { target ->
            val start = controlPoint(x1, y1, width, height, target.inputWidth, target.inputHeight)
            val end = controlPoint(x2, y2, width, height, target.inputWidth, target.inputHeight)
            if (swipe) target.port.swipe(start.first, start.second, end.first, end.second, durationMs.coerceIn(50, 2_000))
            else target.port.tapXY(start.first, start.second)
        }
    }

    override suspend fun screenBack(width: Int, height: Int) = manualInput(width, height) { it.port.back() }
    override suspend fun screenText(width: Int, height: Int, text: String) = manualInput(width, height) { it.port.typeText(null, null, text) }
    internal val chipStages = TaskStages {
        try { service.refreshNotifications(this) } catch (e: RuntimeException) {
            // The action already ran. A notification failure must never turn it into a failed tool call.
            Log.w(TAG, "could not refresh stage notification", e)
        }
    }
    internal var provenance = RunProvenance()
    /**
     * The conversation's persistent generation at creation (enqueueing), the same value stored in the run ledger; the write-back at the finish carries it,
     * so a turn whose conversation was deleted before the finish (generation already incremented) can't be written back.
     */
    @Volatile internal var conversationEpoch: Long = 0L
    internal var triggerWindowKey: String? = null
    internal var triggerActionGoal: String? = null
    /** For a condition-check run, the condition text as the user wrote it; the conversation and notifications show this, not the generated check goal [goal]. */
    internal var triggerCondition: String? = null
    internal var preauthorizedCallNumber: String? = null
    /** A mini app data source Run: only allowed to write this mini app (see [com.wangzan101.mika.core.run.RunSpec.miniappScope]); null otherwise. */
    internal var miniappScope: String? = null
    /** Which data source it runs for (see [com.wangzan101.mika.core.run.RunSpec.miniappFeed]); null otherwise. */
    internal var miniappFeed: String? = null
    /**
     * The human-readable line of a mini app data source Run (the data source's name, see [com.wangzan101.mika.core.miniapp.Feeds.runTitle]);
     * [goal] is for the unattended Run and carries a fixed English ending and the mini app id. null otherwise.
     */
    internal var feedTitle: String? = null
    /**
     * The user's line as shown to people: a condition check shows the condition text, a data source Run shows its name, others show [goal] (with the pair of invisible markers around values filled in from a mini app page removed, see [PageValues]).
     * The conversation, notifications, capsule cards, in-page cards of the browser, the screen list and remote viewing all show this line, not [goal].
     */
    internal val shownGoal: String get() = triggerCondition ?: feedTitle ?: PageValues.plain(goal)
    internal var triggerThreadId: String? = null
    internal var mcpExternalId: String? = null
    internal var workflowAttemptId: String? = null
    /** Extra notes the front desk attaches when dispatching the task; in the task context they are Mika's notes, not the user's own words. null if none. */
    internal var brief: String? = null
    internal var channelPeer: ChannelPeer? = null
    /**
     * A turn where someone in a group who isn't the owner @-mentions Mika and the owner hasn't let others use the phone (see ChannelRuntime.allowsPhoneTasks): chat only.
     * No phone, browser or sandbox capabilities are installed, no tools that touch the owner's data are given (RunSpec.guest), and the prompt leaves out the owner's memories, profile card,
     * personal skills and knowledge notes; nothing is learned from this turn and no task summary is recorded. Decided at start and unchanged midway.
     */
    @Volatile internal var guest = false
    internal var channelMessageId: String? = null
    /** When the main loop produced the outcome; the time between that and the actual sending of the result is used to locate channel delivery latency. */
    @Volatile internal var resultReadyAtMs = 0L
        private set
    internal val conditionCheck get() = triggerActionGoal != null
    @Volatile internal var children: ChildAgentRunner? = null
    /** External MCP servers this task connected to; their sessions are closed at the end. */
    @Volatile internal var mcpConnections: com.wangzan101.mika.settings.McpConnections? = null

    /**
     * All external MCP endpoints this task connected to; this is the only list given to toolDispatcher. When other sources (future extensions, etc.) also provide such endpoints, append them here
     * instead of adding parameters to toolDispatcher; whatever each source connects must belong to the task's ResourceScope and is closed together at the finish.
     */
    internal fun mcpEndpoints(): List<com.wangzan101.mika.core.cap.mcp.McpConnection> = buildList {
        mcpConnections?.let { addAll(it.connections) }
    }
    /** The sandbox workspace this task uses (conversations of the same project share `p:<projectId>`, others keep the conversation workspace). */
    internal val workspaceKey: WorkspaceKey by lazy { WorkspaceResolver.resolveFor(service, conversationId) }

    /** Its own copy; while shown, also mirrored to the service's public copy. On [show] the whole copy is copied over. */
    /** The model sources, eval hooks and screen frame switches the App provides. */
    internal val env = TaskEnvironment.of(service)
    /** This conversation's public session ID: every model this run builds (main, light, vision, and side ones such as verification, intent check and the stop wrap-up note) uses it. */
    internal val session = ModelSession.of(conversationId)
    /** Built once at the start of execute; main/light/vision, fallbacks and failure hints all read only this. */
    @Volatile internal var modelSnapshot: TaskModelSnapshot? = null
        private set
    /** Phone services provided by the App (the shared shell connection, the "Open Settings" hint), memory, learned routes, and recovery after an abnormal exit. */
    internal val phoneServices = PhoneServices.of(service)
    internal val memoryRuntime = MemoryRuntime.of(service)
    internal val routeStore = FileRouteStore.shared(service)
    internal val recovery = TaskRecovery.of(service)

    /** This task's UI-visible state (14 Mirrored state flows + the publish lock + the ended flag). */
    internal val runState = TaskRunState(service, conversationId, env) { service.taskState.shownRun === this }

    /** Recovery records such as muting are kept separate by it, so several tasks each record their own. */
    override val key: String = UUID.randomUUID().toString()
    internal val inbox = RunInbox()
    /** Sending, receiving, routing and withdrawing steer messages. */
    private val steerCoordinator = SteerCoordinator(
        service, conversationId, runState, inbox,
        loop = { loop }, stopPressed = { stopPressed }, mcpExternalId = { mcpExternalId },
    )
    /** Lifecycle control and user interaction (cancel, takeover, Q&A, confirmation, finish). */
    private val runControl = TaskRunControl(
        service, conversationId, scope, runState, inbox,
        loop = { loop }, gate = { gate }, takeover = { takeover },
        children = { children }, job = { job },
        cancelRequested = { cancelRequested }, setCancelRequested = { cancelRequested = it },
        shownRef = { service.taskState.shownRun === this },
        publish = ::publish,
        key = key,
        setStopPressed = { stopPressed = it },
    )
    /** The wrap-up note and learning after the finish. */
    private val runTeardown = RunTeardown(
        service, conversationId, goal, runState,
        kit = { kit }, env = env, memoryRuntime = memoryRuntime, snapshot = { modelSnapshot },
        routeStore = routeStore,
        workflowAttemptId = { workflowAttemptId }, noticeTainted = { noticeTainted }, provenance = { provenance },
    )
    /** Phone-side runtime (overlay sound, muting, target watching, touch pause on browser pages). */
    internal val phoneRuntime = PhoneRuntime(
        service, conversationId, scope, runState,
        publish = ::publish,
        phone = { phone }, takeover = { takeover }, gate = { gate },
        handoverRef = { handoverRef }, sideScope = { sideScope }, sandbox = { sandbox },
        setMuteFailedFor = { muteFailedFor = it },
        workspaceKey = { workspaceKey },
    )

    val state: StateFlow<TaskState> get() = runState.state
    val runId: StateFlow<String?> get() = runState.runId
    /** Files this task exported; saved into the conversation with this turn when it ends. */
    val sharedFiles: StateFlow<List<SharedFile>> get() = runState.sharedFiles
    /** Audio this task generated and kept in the workspace; saved into the conversation with this turn when it ends. */
    val audios: StateFlow<List<com.wangzan101.mika.core.agent.GeneratedAudio>> get() = runState.audios
    /** Images this task generated and kept in the workspace; saved into the conversation with this turn when it ends. */
    val photos: StateFlow<List<com.wangzan101.mika.core.agent.GeneratedPhoto>> get() = runState.photos
    val videos: StateFlow<List<com.wangzan101.mika.core.agent.GeneratedVideo>> get() = runState.videos
    val miniapps: StateFlow<List<com.wangzan101.mika.core.miniapp.MiniAppMark>> get() = runState.miniapps
    val takeoverStage: StateFlow<Takeover.Stage> get() = runState.takeoverStage
    val frames: StateFlow<Bitmap?> get() = runState.frames
    /** The Personal Assistant's thumbnail only takes phone frames that this task is allowed to show. */
    val phoneFrames: StateFlow<Bitmap?> get() = runState.phoneFrames
    /** This task's activities so far (things it actually did); the floating capsule's card takes them per task, not only from the shown one. */
    val activities: StateFlow<List<RunEvent.Activity>> get() = runState.activities
    /** This task's virtual display ID; the display is only created when a system command, an event tool or the first app open needs it, and the ID is -1 before that and after release. */
    val displayId: StateFlow<Int> get() = runState.displayId
    /** Direct input handle for this task's small view; only present once the display is created, back to null after release. */
    val pipInput: StateFlow<PipInput?> get() = runState.pipInput
    /** Whether the user has turned the sound of this task's small-view target back on; the UI shows the button as "Turn sound back on" or "Turn sound off" accordingly. */
    val pipSoundOn: StateFlow<Boolean> get() = runState.pipSoundOn
    /** Using the built-in browser right now (the tool's UI is a web page); false when not in use or after the task ends. */
    val webOpen: StateFlow<Boolean> get() = runState.webOpen
    /** Steer messages added while this task runs and where they went; the floating capsule's conversation card takes them per task. */
    val steers: StateFlow<List<SteerNote>> get() = runState.steers

    /** Make the UI show this task: become the shown task and copy its own items to the service's public flows. */
    fun show() = synchronized(service.taskState.shownLock) {
        service.taskState.shownRun = this
        runState.copyOut()
    }

    /** The coroutine running [execute], filled in after the service starts it. */
    @Volatile var job: Job? = null
        internal set(v) {
            field = v
            if (cancelRequested) v?.cancel()
        }
    @Volatile private var cancelRequested = false
    /** The user tapped stop: steer messages not yet given to the model are discarded too, not treated as the next thing. */
    @Volatile internal var stopPressed = false
    @Volatile internal var loop: AgentLoop? = null
    val activeAsk: Delivery.Ask? get() = runControl.activeAsk
    @Volatile internal var gate: TaskGate? = null
    @Volatile var takeover: Takeover? = null
        internal set
    @Volatile var muteFailedFor: String? = null
        private set
    @Volatile private var awake: KeepAwake? = null
    /**
     * When tasks are still queued at the finish: first take a screen wake lock for the successor, then release our own; when the service wraps up it hands that lock to the task it let out of the queue, which releases it after taking its own share when it starts running;
     * if there is no successor, or it ended without starting, the service releases it. Otherwise, if it were released here and the screen had already passed the system's screen-off timeout, the screen would turn off right away,
     * and the successor taking its wake lock couldn't turn the screen on, stopping at waiting for unlock as soon as it starts. Releasing twice isn't counted twice (see [SharedWakeLock]).
     */
    @Volatile internal var wakeHandoff: WakeLockPort? = null
    /** The shell process is gone, and the virtual display and the apps on it are gone with it; the task cannot continue. */
    @Volatile var shellDied = false
        internal set
    /** The connected phone side; turning sound back on from the overlay uses it to find the current target app; cleared at the finish. */
    @Volatile internal var phone: PhoneSide? = null
    fun cancel() {
        runControl.cancel()
        if (manualControl.state.value != com.wangzan101.mika.core.run.ManualControl.State.Automatic) {
            scope.launch { manualControl.close() }
        }
    }

    fun resume() {
        if (manualControl.state.value == com.wangzan101.mika.core.run.ManualControl.State.Manual) {
            scope.launch { continueAfterScreenControl() }
            return
        }
        runControl.resume()
    }
    private fun takeoverAction(action: suspend (Takeover) -> Boolean) {
        val current = takeover ?: return
        scope.launch {
            manualControl.end {
                action(current).also { if (it) manualTarget = null }
            }
        }
    }

    fun takeOver(waitKey: Int?) = takeoverAction { it.handOver(waitKey) }
    fun handBack(waitKey: Int?) = takeoverAction { it.handBack(waitKey) }
    fun finishedMyself(waitKey: Int?) = takeoverAction { it.finishedMyself(waitKey) }
    fun skip(waitKey: Int?) = takeoverAction { it.skip(waitKey) }
    fun putAside(waitKey: Int?) = takeoverAction { it.putAside(waitKey) }

    /** The sound toggle on the overlay: if sound was turned back on, another tap mutes it again; if not, a tap turns it back on (repeated taps retry the real action); does nothing without a phone side or target app. */
    fun togglePipSound() = phoneRuntime.togglePipSound()

    /** Answer a question; when it is no longer waiting (answered after the timeout, or already answered), call [tooLate] to tell the user this answer wasn't used. */
    fun answer(text: String, tooLate: () -> Unit) = runControl.answer(text, tooLate)

    /** The channel has already checked the question ID; the answer still goes through the same inbox, so the run lifecycle isn't bypassed. */
    suspend fun answerFromChannel(text: String, askId: String): Boolean = runControl.answerFromChannel(text, askId)

    /** A new instruction replaces an unanswered ordinary question; the old task finishes as cancelled, and the queued new instruction runs afterwards. */
    fun cancelAsk(askId: String): Boolean = runControl.cancelAsk(askId)

    /** New words from the user in the same conversation while the task runs, given to the next model step; during preparation they are also queued in the Inbox first. */
    fun steer(text: String, messageId: String = UUID.randomUUID().toString()) = steerCoordinator.steer(text, messageId)

    /** A remote addition belongs only to the current task; it is mutually exclusive with state publishing, and the inbox again atomically checks whether it already ended/was cancelled. */
    fun steerRemote(text: String): String? = steerCoordinator.steerRemote(text)

    /** Withdraws a message steered on the phone that the model has not taken yet; if already taken, already finished, or added by the computer (the inbox refuses), returns false and where it went is unchanged. */
    fun withdrawSteer(messageId: String): Boolean = steerCoordinator.withdrawSteer(messageId)

    /** Phone steer messages can move to the next task; remote steer messages can only be used for the current task, and unconsumed ones are always voided, without changing their origin or permissions. */
    fun handoffUnconsumed(cancelled: Boolean = stopPressed) = steerCoordinator.handoffUnconsumed(cancelled)

    /** Capability groups this task actually used (phone, web, sandbox); recorded in this turn and opened in advance at the start of the next turn. */
    @Volatile var usedGroups: List<String> = emptyList()
        private set

    fun joinedSteers(): List<String> = steerCoordinator.joinedSteers()

    /** One-to-one with [joinedSteers]: the part of the reply each steer message interrupted; an empty string where none was interrupted. */
    fun joinedInterrupted(): List<String> = steerCoordinator.joinedInterrupted()

    /** One-to-one with [joinedSteers]: the part of the reply already finished before each steer message was handed to the model; an empty string where there was none. */
    fun joinedFinished(): List<String> = steerCoordinator.joinedFinished()

    /** The two things in run events the UI follows: things actually done, and steer messages handed to the model. */
    internal val liveEvents = object : RunSink {
        override fun event(e: RunEvent) {
            when {
                e is RunEvent.Activity -> synchronized(service.taskState.shownLock) {
                    val n = synchronized(runState.activityLog) { runState.activityLog += e; runState.activityLog.size }
                    runState._activities.value = runState.logView(n)
                }
                e is RunEvent.State && e.name == "reply_interrupted" -> steerCoordinator.onInterrupted(e.detail)
                e is RunEvent.State && e.name == "reply_finished_before_steer" -> steerCoordinator.onFinished(e.detail)
                e is RunEvent.State && e.name == "steer_received" -> steerCoordinator.onSteerReceived(e.detail)
            }
        }
    }

    /** Notification and card buttons carry the [key] of the request they belong to; taps on an old notification or old card that has since been replaced don't count. */
    fun confirm(choice: ConfirmChoice, key: Int?) = runControl.confirm(choice, key)

    /**
     * The task's final state: written only after [execute] finishes, not through [publish]. Whether or not it is the shown one, first record this run ID
     * under its own conversation ([TaskService.endedRunIds]), which the UI looks up by conversation when it receives the end state; while shown it also writes [TaskService.endedRunId].
     */
    fun end(end: TaskState) = runControl.end(end)

    /** Queued because it is over the parallel limit; [dequeue] when released to start running. */
    fun queue(position: Int) = runControl.queue(position)
    fun dequeue() = runControl.dequeue()

    /** This task's sandbox: one per task (the export allowance is counted per task), and the workspace is this conversation's. */
    internal val sandbox by lazy { AndroidSandbox(service, SandboxState.get(service), onShared = ::addShared) }

    internal val audioSettings by lazy { com.wangzan101.mika.settings.VoiceSettings.get(service) }

    /** Unmigrated tasks keep the original one-time port decision; only the migrated catalog selection needs dynamic refreshing. */
    private val legacyTranscribePort by lazy {
        val voiceModels = com.wangzan101.mika.voice.model.VoiceModelEnvironment.get(service)
        val choice = com.wangzan101.mika.voice.SpeechSettings.get(service).choice.value as? com.wangzan101.mika.voice.SpeechChoice.Provider
            ?: return@lazy null
        ProviderStore.get(service).provider(choice.providerId) ?: return@lazy null
        com.wangzan101.mika.media.AndroidTranscribePort(service, conversationId, choice, voiceModels.stt) { workspaceKey }
    }

    /** The migrated transcription port: both the catalog and execution follow the current batch STT, and a broken configuration only makes the transcription tool unavailable. */
    internal val transcribePort: com.wangzan101.mika.core.cap.transcribe.TranscribePort?
        get() {
            if (provenance.origin != RunOrigin.Ui) return null
            val voiceModels = com.wangzan101.mika.voice.model.VoiceModelEnvironment.get(service)
            return taskTranscribePort(
                provenance.origin,
                voiceModels.stt,
                legacyPort = { legacyTranscribePort },
                migratedPort = {
                    com.wangzan101.mika.media.AndroidTranscribePort(service, conversationId, null, voiceModels.stt) { workspaceKey }
                },
            )
        }

    /**
     * This task's audio port: built only when the user has configured and turned on an audio model and this task was started on the phone.
     * Scheduled, remote, subtask and condition-check runs don't have it, so the audio tools are never offered to the model.
     */
    internal val imageSettings by lazy { com.wangzan101.mika.settings.ImageModelSettings.get(service) }

    /** This task's image port: built only when the user has configured and turned on an image model and this task was started on the phone. */
    internal val imagePort by lazy {
        val state = imageSettings.state.value
        val choice = state.choice
        if (!state.enabled || choice == null || provenance.origin != RunOrigin.Ui) null
        else imageSettings.capabilities()?.let { caps ->
            com.wangzan101.mika.settings.ProviderStore.get(service).imageModel(choice, caps)?.let { model ->
                com.wangzan101.mika.media.AndroidImagePort(service, conversationId, model, caps, onGenerated = runState::addPhoto, onSaved = runState::addSaved)
            }
        }
    }

    /** Copy an image in the workspace into a content URI other apps can read (for sharing); null when out of bounds, not an image, or too large. */
    internal suspend fun shareWorkspaceImage(path: String): com.wangzan101.mika.media.ShareableFile? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val trimmed = path.trim()
        val prefix = com.wangzan101.mika.core.workspace.SandboxPaths.WORKSPACE + "/"
        if (!trimmed.startsWith(prefix)) return@withContext null
        val rel = trimmed.removePrefix(prefix)
        if (rel.isEmpty() || rel.split('/').any { it.isEmpty() || it == "." || it == ".." }) return@withContext null
        val dirs = com.wangzan101.mika.cap.sandbox.SandboxDirs(service)
        val bytes = dirs.tree.shared {
            dirs.gate.openRead(dirs.workspace(com.wangzan101.mika.chat.WorkspaceResolver.resolveFor(service, conversationId)), rel).use { g ->
                if (g.size > 20L * 1024 * 1024) null else g.read(0, g.size.toInt())
            }
        } ?: return@withContext null
        val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        val mime = opts.outMimeType?.takeIf { it.startsWith("image/") } ?: return@withContext null
        com.wangzan101.mika.media.ShareFileExporter(service).save(bytes, mime, trimmed.substringAfterLast('/'))
    }

    /**
     * Copy a video in the workspace into a content URI other apps can read (for sharing), through the same [com.wangzan101.mika.media.ShareFileExporter] as images;
     * reads and writes as it goes, without loading the whole video into memory. null when out of bounds, not a video, or too large.
     */
    internal suspend fun shareWorkspaceVideo(path: String): com.wangzan101.mika.media.ShareableFile? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val trimmed = path.trim()
        val prefix = com.wangzan101.mika.core.workspace.SandboxPaths.WORKSPACE + "/"
        if (!trimmed.startsWith(prefix)) return@withContext null
        val rel = trimmed.removePrefix(prefix)
        if (rel.isEmpty() || rel.split('/').any { it.isEmpty() || it == "." || it == ".." }) return@withContext null
        val mime = android.webkit.MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(trimmed.substringAfterLast('.', "").lowercase())
            ?.takeIf { it.startsWith("video/") } ?: return@withContext null
        val dirs = com.wangzan101.mika.cap.sandbox.SandboxDirs(service)
        dirs.tree.shared {
            dirs.gate.openRead(dirs.workspace(com.wangzan101.mika.chat.WorkspaceResolver.resolveFor(service, conversationId)), rel).use { g ->
                if (g.size > com.wangzan101.mika.media.AndroidVideoPort.MAX_BYTES) null
                else com.wangzan101.mika.media.ShareFileExporter(service).save(g.input(), mime, trimmed.substringAfterLast('/'))
            }
        }
    }

    /** This task's video port: only given to tasks started on the phone (viewing/saving video only makes sense for the user's files on this phone). */
    internal val videoPort by lazy {
        if (provenance.origin != RunOrigin.Ui) null
        else com.wangzan101.mika.media.AndroidVideoPort(service, conversationId)
    }

    internal val videoSettings by lazy { com.wangzan101.mika.settings.VideoSettings.get(service) }

    /**
     * This task's video generation port: built only when the user has turned on video generation, the chosen provider can still generate video, and this task was started on the phone.
     * Which provider and which protocol are decided by [com.wangzan101.mika.settings.videoModel] from the provider's declaration; when the choice doesn't match, it isn't built and the tool doesn't appear.
     */
    internal val videoGenerationPort by lazy {
        val state = videoSettings.state.value
        if (!state.enabled || provenance.origin != RunOrigin.Ui) null
        else com.wangzan101.mika.settings.ProviderStore.get(service).videoModel(state.choice)?.let { model ->
            com.wangzan101.mika.media.AndroidVideoGenerationPort(
                service, conversationId, model,
                com.wangzan101.mika.settings.ProviderStore.modelHttp,
                onProgress = { stage -> statusNote(tr(videoStageText(stage))) },
                onGenerated = ::addVideo,
            )
        }
    }

    internal val audioPort by lazy {
        val state = audioSettings.state.value
        if (!state.enabled || provenance.origin != RunOrigin.Ui) null
        else {
            val voiceModels = com.wangzan101.mika.voice.model.VoiceModelEnvironment.get(service)
            if (voiceModels.tts.migrated) migratedAudioPort(voiceModels, state) else legacyAudioPort(state)
        }
    }

    private fun legacyAudioPort(state: com.wangzan101.mika.settings.VoiceSettingsState): com.wangzan101.mika.media.AndroidAudioPort? {
        val choice = state.choice ?: return null
        return audioSettings.capabilities()?.let { caps ->
            com.wangzan101.mika.settings.ProviderStore.get(service).ttsModel(choice, caps)?.let { model ->
                buildAudioPort(model, caps, choice.voice, choice.speed)
            }
        }
    }

    private fun migratedAudioPort(
        voiceModels: com.wangzan101.mika.voice.model.VoiceModelEnvironment,
        state: com.wangzan101.mika.settings.VoiceSettingsState,
    ): com.wangzan101.mika.media.AndroidAudioPort? {
        val ref = voiceModels.tts.current() ?: return null
        return try {
            val protocol = voiceModels.tts.requireModel(ref).model.tts?.protocol
                ?.let { it.settingsProtocol() } ?: return null
            val caps = audioSettings.capabilities(protocol)
            val model = voiceModels.tts.createSpeaker(service, ref, caps)
            buildAudioPort(model, caps, state.voice, state.speed)
        } catch (_: com.wangzan101.mika.voice.model.VoiceModelError) {
            null
        }
    }

    private fun buildAudioPort(
        model: com.wangzan101.mika.core.model.TtsModel,
        caps: com.wangzan101.mika.core.model.TtsCapabilities,
        defaultVoice: String,
        defaultSpeed: Float,
    ): com.wangzan101.mika.media.AndroidAudioPort =
        com.wangzan101.mika.media.AndroidAudioPort(
            service, conversationId, model, caps, onSaved = ::addSavedAudio,
            onGenerated = ::addAudio, defaultVoice = defaultVoice.ifBlank { null }, defaultSpeed = defaultSpeed,
            onSpeak = { response -> (service.application as com.wangzan101.mika.MikaApp).voicePlayer.play(response.bytes, response.mime) },
            resolveWorkspace = { workspaceKey },
        )

    /** The sandbox exported a file (share_file or `mika share`). */
    fun addShared(f: SharedFile) = runState.addShared(f)

    /** The audio capability generated an audio clip (called back by the port when it is written to the workspace). */
    fun addAudio(a: com.wangzan101.mika.core.agent.GeneratedAudio) = runState.addAudio(a)

    /** The audio capability saved an audio clip to the music library: treated as a file exported in this turn, and a card appears in the chat. */
    fun addSavedAudio(s: com.wangzan101.mika.core.model.SavedAudio) = runState.addSavedAudio(s)

    fun addVideo(v: com.wangzan101.mika.core.agent.GeneratedVideo) = runState.addVideo(v)
    fun addMiniApp(m: com.wangzan101.mika.core.miniapp.MiniAppMark) = runState.addMiniApp(m)

    fun addSaved(s: com.wangzan101.mika.core.cap.image.SavedImage) = runState.addSaved(s)

    fun clearTakeoverStage() = runState.clearTakeoverStage()

    /** The state to show right now; null after the finish, so the notification is no longer redrawn. */
    fun shownState(): TaskState? = runState.shownState()

    /** On a model failure, when the main model hasn't passed its test with that provider yet, suggest "Test again" there (see [RetestHint]). When a test swapped the main model, the configuration in settings is not consulted. */
    private fun withRetestHint(end: TaskState): TaskState {
        if (end !is TaskState.Failed || env.modelFactory !== TaskEnvironment.defaultModelFactory) return end
        return RetestHint.apply(end, modelSnapshot?.retestProvider) { tr(R.string.fail_model_untested, it) }
    }

    /** The finish of execute; split into a separate function to shrink execute's suspend state machine (very large suspend functions are rejected by the ART verifier). */
    private suspend fun cleanup(c: RunAssembly) {
        withContext(NonCancellable) { manualControl.close() }
        manualTarget = null
        manualTargetNow = null
        activePhoneDisplay = null
        if (resultReadyAtMs == 0L) resultReadyAtMs = SystemClock.elapsedRealtime()
        handoffUnconsumed()
        c.side.cancel()
        runState._frames.value = null
        runState._phoneFrames.value = null
        runState._webOpen.value = false
        synchronized(runState.publishLock) { runState.ended = true }
        if (awake != null && service.hasQueuedRuns()) wakeHandoff = service.wakeLock.lease().also { it.acquire() }
        awake?.close()
        awake = null
        c.shellDeath?.let { d -> runCatching { c.shellBinder?.unlinkToDeath(d, 0) } }
        loop = null
        children = null
        // Close early: the rest of the finish has to wait for the display and the web page; resources closes it again later (it is only closed once, not twice)
        mcpConnections?.close()
        mcpConnections = null
        c.mcpEvents?.close()
        c.liveFeed?.close()
        c.approval?.let { c.approvalControl.end(it) }
        gate = null
        takeover = null
        handoverRef = null
        sideScope = null
        // Return borrowed pages to the browser page (before tearing down the web setup)
        withContext(Dispatchers.Main + NonCancellable) { runCatching { UserBrowser.existing()?.loans?.end(key) } }
        withContext(Dispatchers.IO + NonCancellable) {
            // Whichever earlier step throws, the display and the web page display are still released (in reverse order of creation)
            try {
                // First decide whether the apps on Mika's display stay or go (the kept ones move to the back of the main screen, the ones playing sound are closed) and release the display, then undo the muting: the kept ones won't suddenly make sound
                val apps = phone?.takeIf { !shellDied }?.let { p ->
                    p.display.current?.let { d -> AppsAfterTaskEnd.finish(p.shell, d.displayId, c.afterTask) }
                }
                c.record?.let { r ->
                    apps?.let { r.event(RunEvent.State(System.currentTimeMillis(), "apps_after_task", it.detail)) }
                    val cost = c.tally.cost?.let { usage ->
                        val tables = usage.tariffsWithUsage().associateWith { id ->
                            withTimeoutOrNull(2_000L) { priceBook.table(id) }.also {
                                if (it == null && BuildConfig.DEBUG) Log.d(TAG, "$id 价目表暂不可用")
                            }
                        }
                        usage.estimate(tables)
                    }
                    r.event(c.tally.event(System.currentTimeMillis(), cost))
                    r.close()
                    if (BuildConfig.DEBUG) c.runStore?.mirrorToExternal(r.runId)
                }
                // Even if restoring throws, remove the "running" registration, or this record would never go to recovery
                try { c.mute?.restoreAll() } finally { recovery.endRun(key) }
                // When no other task is running, restore system animations (this process can write them directly, so they can be restored even if the helper disconnected)
                if (c.connection != null) runCatching { recovery.releaseAnimations(phone?.shell?.takeIf { !shellDied }) }
                c.watcher?.close()
            } finally {
                try { c.resources.close() } finally { c.smsLogin?.close() }
            }
        }
        phone = null
        // Cleared after the display is released and before reporting the end: when the UI sees the task end, there is no display anymore
        runState._displayId.value = -1
        // Release the seat together with the display (onEnded releases it again; releasing twice is harmless): otherwise when two tasks using the phone finish at the same time,
        // each sees the other still holding a seat when relocking and both wait, so the phone never relocks
        service.center.seats.release(key)
        runState._pipInput.value = null
        runState._pipSoundOn.value = false
        runState._appShown.value = false
        if (c.connection != null) phoneServices.sharedShell.release()
        // A relock obligation is only pending if this run unlocked the phone; if other tasks are still running, wait, and once all have ended, lock it again here (returns right away when there is no obligation)
        withContext(Dispatchers.Main + NonCancellable) { service.finishTaskRelock(this@TaskRun) }
    }

    suspend fun execute(priorTurns: List<Turn>): TaskState {
        noticeTainted = NoticeTurn.tainted(priorTurns)
        guest = channelPeer?.let { peer ->
            peer.group != null && (service.application as MikaApp).channels.runtimeFor(peer.channelId)?.allowsPhoneTasks(peer) != true
        } ?: false
        phone = null
        val a = RunAssembly(
            traces = (service.application as MikaApp).detailedTraces,
            // The whole run shares one reported token budget; subtasks reuse the one in the coroutine context and do not get an allowance of their own.
            tokenBudget = if (conditionCheck) null else FeatureFlags.get(service).taskTokenBudget(),
            showCost = FeatureFlags.get(service).showTaskCost(),
            approvalControl = (service.application as MikaApp).approvalControl,
            // Side coroutines during the task (helper connection state, mute and moved-away watching, state publishing), all cancelled when the task ends
            side = CoroutineScope(
                scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]) +
                    CoroutineExceptionHandler { _, e -> Log.w(TAG, "task side job failed", e) },
            ),
        )
        sideScope = a.side
        try {
            // If the user turned off keep-on "while working", take no wake lock; on starting, take it by the current state (preparing), and it is the first thing execute does:
            // so the screen doesn't turn off during the preparation and reasoning before the first step: reading conversation settings, opening models, reading knowledge, choosing a route, checking intent.
            // All preparation goes after this; don't move it in front of the lock again
            awake = if (FeatureFlags.get(service).keepScreenOn()) KeepAwake(service.wakeLock.lease(), a.side).also { it.onState(runState._state.value) } else null
            // The share the previous task held for this one: release it once our own has been taken
            wakeHandoff?.release()
            wakeHandoff = null
            // Re-read the owning conversation on every start (the same for UI, scheduled and channel) (a child conversation dispatched by the front desk follows the front desk conversation); after that the whole run uses only this immutable routing.
            val (choice, effort) = withContext(Dispatchers.IO) {
                runCatching {
                    val conversations = ConversationStore.shared(service)
                    conversations.runMainChoice(conversationId) to conversations.runReasoningEffort(conversationId)
                }.getOrDefault(null to null)
            }
            val snapshot = env.modelSnapshot(service, session, choice, effort).also { modelSnapshot = it }
            val m = assembleModels(snapshot) ?: return TaskState.Failed(tr(R.string.fail_no_main_model), FailKind.Environment)
            val ph = assemblePhone(a)
            val taskGate = assembleGate(ph)
            val rec = assembleRecord(a)
            val mem = assembleMemory(m, ph)
            // Without WebView in the system there are no web tools
            val web = assembleWeb(a, ph)
            if (conditionCheck && web == null) return TaskState.Failed(tr(R.string.fail_no_web), FailKind.Environment)
            lendPage(a, m, ph, web)
            val pr = assemblePrompt(a, priorTurns)
            val t = assembleTools(a, m, ph, mem, rec, pr, web)
            val agent = assembleAgent(a, m, ph, taskGate, mem, rec, pr, web, t, priorTurns)
            assembleTakeover(a, agent, ph, t)
            val end = withContext(a.tally) { agent.run(pr.runSpec, inbox) }
            resultReadyAtMs = SystemClock.elapsedRealtime()
            return end.also { manualControl.awaitAutomatic(); usedGroups = agent.usedGroups.toList() }.let(::localizeTaskFailure).let(::withRetestHint)
        } finally {
            cleanup(a)
        }
    }

    @Volatile internal var handoverRef: Takeover? = null
    @Volatile private var sideScope: CoroutineScope? = null

    /** What judging the outcome and learning after the task's finish need; filled in in [execute]. */
    @Volatile internal var kit: LearnKit? = null

    /** The text being written when it stopped (the visible text already streamed from the model request); taken before the finish, after which the state turns into the final state. */
    fun draftText(): String? = runState.draftText()

    /** Whether there is anything to report after stopping: at least one thing was done, or text had already been written when it stopped. */
    fun hasStopMaterial(draft: String?): Boolean = runState.hasStopMaterial(draft)

    /** Checkpoint summary after a real failure: built only from the record, no further model request, and it does not rewrite a short failure reason into a success. */
    suspend fun checkpointSummary(): String? = runTeardown.checkpointSummary()

    /**
     * After the user stops: write a few lines of wrap-up note on what was already done this time (see [StopSummary]), only reading the run record and operating nothing.
     * The light model first, the main model when none is set; with no model, an error or a timeout, build it directly from the record. null when there is nothing to report.
     */
    suspend fun stopSummary(draft: String?): String? = runTeardown.stopSummary(draft)

    /**
     * Called after the result has been handed to the user (doesn't slow down or change the delivered answer): judge the outcome of the answer against what the user asked for ([OutcomeJudge], light model preferred),
     * recorded in the run record and in this turn of the conversation; only runs that got done ([LearnGate]) record routes and mark a replayed route as successful.
     * Given-up, failed and cancelled runs are not judged (the outcome is already clear) and return null; one that can't be judged is [RunOutcome.Unknown].
     */
    suspend fun settleOutcome(end: TaskState, conversations: ConversationStore): JudgedOutcome? = runTeardown.settleOutcome(end, conversations)

    /**
     * Called after the result notification is sent: records the results of personal skills used, extracts memories, drafts skills, and attaches the notices to this turn's result card and saves them in the conversation.
     * Runs in the process-level scope, so it is not interrupted when the service exits.
     */
    /** Whether this conversation had notification reminders when work started (see [NoticeTurn]); set at the start of [execute] from all stored turns. */
    @Volatile internal var noticeTainted = false

    suspend fun learnAfter(end: TaskState, outcome: RunOutcome?, conversations: ConversationStore) = runTeardown.learnAfter(end, outcome, conversations)

    private fun videoStageText(stage: com.wangzan101.mika.core.model.VideoJobStage): Int = when (stage) {
        com.wangzan101.mika.core.model.VideoJobStage.Submitted -> R.string.task_video_submitted
        com.wangzan101.mika.core.model.VideoJobStage.Queued -> R.string.task_video_queued
        com.wangzan101.mika.core.model.VideoJobStage.Running -> R.string.task_video_running
    }

    /** Write the explanation of a background step onto the task card (the note of the current step); do nothing when not working (paused/ended). */
    private fun statusNote(text: String) {
        val s = state.value as? TaskState.Running ?: return
        publish(s.copy(note = text))
    }

    internal fun publish(state: TaskState) {
        // Between being moved away and being stopped by the gate, the loop may still be reasoning: show paused to the outside first
        // Final states reported by the loop itself are not published: only [end] writes the final state, after recording the run ID; otherwise the UI would receive the end first and couldn't get the ID
        if (!TaskService.loopMayPublish(state)) return
        val shown = when {
            state is TaskState.Running && manualControl.state.value in setOf(com.wangzan101.mika.core.run.ManualControl.State.Requesting, com.wangzan101.mika.core.run.ManualControl.State.Manual) ->
                TaskState.Held(TaskGate.paused(tr(R.string.gate_user_on_page)))
            state is TaskState.Running && gate?.movedAwayPending == true -> TaskState.Held(TaskGate.paused(TaskGate.MOVED_AWAY))
            // The user is operating on a borrowed page: also show paused before the gate is reached
            state is TaskState.Running && gate?.userOnPagePending == true -> TaskState.Held(TaskGate.paused(TaskGate.USER_ON_PAGE))
            else -> state
        }
        synchronized(runState.publishLock) {
            if (runState.ended) return
            runState.setState(shown)
            awake?.onState(state)
        }
        service.refreshNotifications(this)
    }

    /** The note at the top of the web takeover UI: the takeover reason, plus the item, amount and address for payments. */
    internal fun takeoverMessage(state: TaskState): String? = runControl.takeoverMessage(state)

    internal companion object {
        /** Interval between picture-in-picture frame captures while on the web UI. */
        const val WEB_FRAME_MS = 500L
        const val SHELL_WAIT_MS = 15_000L
        const val DISPLAY_RETRY_MS = 1_000L
        val WAITING_DISPLAY: String get() = tr(R.string.task_waiting_display)
        const val A11Y_WAIT_MS = 5_000L
        val NO_PHONE_HELPER: String get() = tr(R.string.task_no_phone_helper)
        val NO_PHONE_HELPER_USB: String get() = tr(R.string.task_no_phone_helper_usb)
        val NO_PHONE_HELPER_SHIZUKU: String get() = tr(R.string.task_no_phone_helper_shizuku)
        const val TAG = "MikaTask"
    }
}
