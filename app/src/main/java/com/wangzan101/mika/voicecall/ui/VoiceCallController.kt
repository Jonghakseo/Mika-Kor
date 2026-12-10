// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voicecall.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.wangzan101.mika.R
import com.wangzan101.mika.calls.CallRealtimeSession
import com.wangzan101.mika.calls.CallVoiceProfile
import com.wangzan101.mika.calls.CallVoiceProtocol
import com.wangzan101.mika.calls.VolcRealtimeClient
import com.wangzan101.mika.calls.VolcRealtimeConfig
import com.wangzan101.mika.calls.VolcRealtimeCredentials
import com.wangzan101.mika.calls.VolcRealtimeException
import com.wangzan101.mika.core.agent.Turn as ChatTurn
import com.wangzan101.mika.core.assembly.DeskToolIndex
import com.wangzan101.mika.core.frontdesk.DeskPersona
import com.wangzan101.mika.core.frontdesk.DeskPrompt
import com.wangzan101.mika.core.frontdesk.DeskTaskPhase
import com.wangzan101.mika.core.frontdesk.DeskToolSet
import com.wangzan101.mika.core.frontdesk.DeskTools
import com.wangzan101.mika.core.frontdesk.LlmBrain
import com.wangzan101.mika.core.frontdesk.opening
import com.wangzan101.mika.frontdesk.DeskRegistry
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.voice.cascade.CallUse
import com.wangzan101.mika.voice.cascade.CascadeEngine
import com.wangzan101.mika.voice.model.CallEngine
import com.wangzan101.mika.voice.model.VoiceModelEnvironment
import com.wangzan101.mika.voice.model.VoiceModelError
import com.wangzan101.mika.voice.ui.MicDenial
import com.wangzan101.mika.voicecall.AndroidVoiceCallAudio
import com.wangzan101.mika.voicecall.EndReason
import com.wangzan101.mika.voicecall.VoiceCallAudioRoute
import com.wangzan101.mika.voicecall.VoiceCallFeed
import com.wangzan101.mika.voicecall.ECHO_WINDOW_CAPACITY_CHARS
import com.wangzan101.mika.voicecall.RingBuffer
import com.wangzan101.mika.voicecall.VoiceCallRequest
import com.wangzan101.mika.voicecall.VoiceCallSession
import com.wangzan101.mika.voicecall.VOICECALL_IDLE_CUE
import com.wangzan101.mika.voicecall.VoiceCallState
import com.wangzan101.mika.voicecall.VoiceCallTranscript
import com.wangzan101.mika.voicecall.VoiceDeskBridge
import com.wangzan101.mika.voicecall.deskReportSpeech
import com.wangzan101.mika.voicecall.typedDeskResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import android.graphics.Bitmap
import com.wangzan101.mika.voicecall.VoiceCallTaskLink
import com.wangzan101.mika.voicecall.VoiceCallConversation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive

/**
 * Page-side holder for one call: the session, whether the front desk has a task in progress ([busy]), speakerphone, transcript, the conversation feed on screen, and whether the page is showing right now;
 * [screens] is the task conversations that currently have a virtual display (or web page), used to show "View screen" on task cards; [frames] gives the live frame of that display per task.
 */
@Stable
class VoiceCallHolder(
    val session: VoiceCallSession,
    val busy: StateFlow<Boolean>,
    val audioRoute: VoiceCallAudioRoute,
    val transcript: VoiceCallTranscript,
    val feed: VoiceCallFeed,
    val screens: StateFlow<Set<String>> = MutableStateFlow(emptySet()),
    val frames: (String) -> StateFlow<Bitmap?>? = { null },
    /** The conversation this call continues: the call history and jumping back to chat both use it. */
    val conversationId: String = "",
) {
    /** ID of this call (that entry in the call history). */
    val callId: String get() = transcript.callId

    /** Which task's frames the call page is watching (task conversation ID); after collapsing and coming back it keeps watching. */
    var watching by mutableStateOf<String?>(null)
}

/** Which stage the call page is in now: gate (no call yet) or in call. */
sealed interface VoiceCallStage {
    data class Gate(val stage: VoiceCallGateStage) : VoiceCallStage
    data class InCall(val call: VoiceCallHolder) : VoiceCallStage
}

/**
 * Assembly and state control of the call page. All production dependencies are injected ([deps]); a call starts at [start]:
 * missing credentials/permissions go to the gate first, and the session is built only when everything is there. The call continues this conversation's front desk: front-desk tools the model calls are executed by [VoiceDeskBridge],
 * always launched in the call coroutine scope, never awaited in the session event loop; reports of background tasks are handed back by the front desk for the call to speak.
 */
@Stable
class VoiceCallController(
    internal val deps: VoiceCallDeps,
    private val micGranted: () -> Boolean,
    private val micPermanentlyDenied: () -> Boolean,
    private val markMicDenied: () -> Unit,
) {
    var stage by mutableStateOf<VoiceCallStage?>(null)
        private set

    /** Put the call page on top (if it is in the page stack go back to it, otherwise push it); the host wires up navigation. */
    var showPage: () -> Unit = {}
    /** The call page leaves the page stack (pops one page when it is on top); the host wires up navigation. */
    var hidePage: () -> Unit = {}

    /** There is a call that has not ended (in progress, connecting, failed and waiting for a retry all count): other pages show "On a call · back to the call" at the top based on this. */
    val live: VoiceCallHolder?
        get() = (stage as? VoiceCallStage.InCall)?.call?.takeIf { it.session.state.value !is VoiceCallState.Ended }

    @Volatile private var currentRealtime: CallRealtimeSession? = null
    private var callScope: CoroutineScope? = null

    /** After migration both entry points resolve the active model through this one controller. */
    private val realtime = VoiceModelEnvironment.get(deps.context).realtime
    private val cascade = CascadeEngine(deps.context)

    /** Standard calls (listen → think → speak) need no realtime model; their gate is the cascade's readiness. */
    private fun standard(): Boolean = realtime.migrated && cascade.engine(CallUse.InApp) == CallEngine.Standard

    /** The active realtime profile; legacy reads the profile store, migrated reads the catalog. */
    private fun activeProfile(): CallVoiceProfile? {
        if (!realtime.migrated) return deps.profile()
        val ref = realtime.current() ?: return null
        return runCatching { realtime.profile(ref) }.getOrNull()
    }

    private fun activeCredentials(profile: CallVoiceProfile): VolcRealtimeCredentials? =
        if (realtime.migrated) runCatching { realtime.credentials() }.getOrNull()
        else deps.credentials(profile.id)

    /** Tear down the current call's coroutine scope (when switching to a new call, collapsing a call in a final state, or the host leaving); the session itself is already in a final state or will be put in one by the caller first. */
    private fun cancelCallScope() {
        callScope?.cancel()
        callScope = null
        currentRealtime = null
    }

    /** Entry point (handset button / capsule menu / direct-open extra): a live call is only shown again, a call in a final state is replaced by a new one. */
    fun start() {
        val current = stage
        if (current is VoiceCallStage.InCall) {
            if (current.call.session.state.value !is VoiceCallState.Ended) {
                showPage()
                return
            }
            // The call in a final state is about to be replaced by a new call or the gate: first release its audio route (idempotent)
            runCatching { current.call.audioRoute.end() }
        }
        if (standard()) {
            if (cascade.blocker(CallUse.InApp) != null) {
                stage = VoiceCallStage.Gate(VoiceCallGateStage.NeedListenSpeak)
                return
            }
            when {
                micGranted() -> openCall()
                micPermanentlyDenied() -> stage = VoiceCallStage.Gate(VoiceCallGateStage.PermissionDenied)
                else -> stage = VoiceCallStage.Gate(VoiceCallGateStage.NeedPermission)
            }
            return
        }
        val profile = activeProfile()
        if (profile == null) {
            stage = VoiceCallStage.Gate(VoiceCallGateStage.NeedCredentials)
            return
        }
        // When the protocol does not support in-app calls, do not fail silently: the gate page explains and points to the configuration
        if (!profile.protocol.supportsInAppCall) {
            stage = VoiceCallStage.Gate(VoiceCallGateStage.UnsupportedProtocol)
            return
        }
        if (!profile.credentialsConfigured || activeCredentials(profile) == null) {
            stage = VoiceCallStage.Gate(VoiceCallGateStage.NeedCredentials)
            return
        }
        when {
            micGranted() -> openCall()
            micPermanentlyDenied() -> stage = VoiceCallStage.Gate(VoiceCallGateStage.PermissionDenied)
            else -> stage = VoiceCallStage.Gate(VoiceCallGateStage.NeedPermission)
        }
    }

    /** Result of the system permission dialog: granted opens directly; denied with "don't ask again" switches to "Open settings". */
    fun onPermissionResult(granted: Boolean) {
        if (granted) {
            openCall()
        } else {
            markMicDenied()
            stage = VoiceCallStage.Gate(
                if (micPermanentlyDenied()) VoiceCallGateStage.PermissionDenied else VoiceCallGateStage.NeedPermission,
            )
        }
    }

    /** Recheck when coming back to the foreground: if the permission was turned on in settings, open directly. */
    fun onResume() {
        val current = stage
        if (current is VoiceCallStage.Gate && (current.stage == VoiceCallGateStage.NeedPermission || current.stage == VoiceCallGateStage.PermissionDenied) && micGranted()) openCall()
    }

    /** Collapse: the call page leaves the page stack. A call that is still alive keeps going (kept alive by the foreground service); a failed one that will not retry ends at Ended; an ended one is torn down directly. */
    fun collapse() {
        when (val current = stage) {
            is VoiceCallStage.Gate -> stage = null
            is VoiceCallStage.InCall -> {
                hidePage()
                when (current.call.session.state.value) {
                    is VoiceCallState.Ended -> {
                        // The call in a final state is discarded: release the audio route (the state listener may already have released it; end is idempotent)
                        runCatching { current.call.audioRoute.end() }
                        stage = null
                        cancelCallScope()
                    }
                    is VoiceCallState.Failed -> {
                        // Failed with no retry and collapsed directly: after it ends in a final state, tear down the page too (only ending without closing the page would make the user tap again)
                        current.call.session.end(EndReason.Hangup)
                        runCatching { current.call.audioRoute.end() }
                        stage = null
                        cancelCallScope()
                    }
                    else -> Unit
                }
            }
            null -> Unit
        }
    }

    /**
     * A task card on the call page was tapped: the call keeps going, and that task's run timeline opens on top of the call page; going back from there returns to the call page;
     * if it has not started yet (queued) or no run can be found, fall back to opening that task's conversation.
     */
    fun openTask(taskId: String, phase: DeskTaskPhase) {
        val run = VoiceCallTaskLink.runFor(phase, deps.liveRun(taskId)) { deps.turns(taskId) }
        if (run == null) deps.openConversation(taskId) else deps.openRun(run)
    }

    /**
     * The host is leaving: a call that has not ended is hung up and its audio route released; the transcript finishes writing NonCancellable in close.
     * When the host is destroyed, the LaunchedEffect in [VoiceCallHost] that watches the session state has already been cancelled and never sees Ended,
     * so the audio route can only be released here; otherwise the hot-plug callback and the communication device override would stay until the process ends.
     */
    fun teardown() {
        val current = stage as? VoiceCallStage.InCall ?: return
        // Each step has its own catch-all: even if session.end throws, the route release and the scope/transcript wrap-up are not skipped
        runCatching {
            if (current.call.session.state.value !is VoiceCallState.Ended) current.call.session.end(EndReason.Hangup)
        }
        runCatching { current.call.audioRoute.end() }
        stage = null
        cancelCallScope()
        // After the page is destroyed the state collection is gone too: the write-back catch-all is here. First wait for the session to wrap up (the last piece of transcript lands in the aggregation first);
        // close is idempotent and NonCancellable: what is already written is not written again, and it finishes even if the scope is cancelled.
        val session = current.call.session
        val transcript = current.call.transcript
        // Must hang on a scope that outlives the page: teardown only fires when the composition is destroyed, and at that point deps.scope is being cancelled;
        // a function body launched there would never get to run, and join would also throw away close because the parent scope is cancelled
        deps.appScope.launch {
            session.awaitFinished()
            transcript.close()
        }
    }

    private fun openCall() {
        // The old call is about to be replaced by a new one: first release its audio route (idempotent; on a normal final state the state listener already released it)
        (stage as? VoiceCallStage.InCall)?.let { runCatching { it.call.audioRoute.end() } }
        cancelCallScope()
        val standard = standard()
        val profile = if (standard) null else activeProfile()
        if (!standard && (profile == null || !profile.protocol.supportsInAppCall)) {
            stage = VoiceCallStage.Gate(VoiceCallGateStage.UnsupportedProtocol)
            return
        }
        // The call continues the conversation that started it (when sitting in a task conversation, it goes back to that task's front-desk conversation); without a conversation it takes one, and tasks and the transcript all go under it.
        val conversation = VoiceCallConversation.pick(deps.conversationId(), deps.deskParent, deps.newConversation)
        // Save as the call goes: each finished turn is written into the conversation (on the app-level scope, so it finishes even if the call page is gone)
        val transcript = VoiceCallTranscript(
            conversationId = { conversation },
            appendTurn = deps.appendTurn,
            writeScope = deps.appScope,
            recordCall = deps.recordCall,
        )
        val desk = deps.desks.desk(conversation)
        // The call page starts blank every time and only shows this call; the whole conversation is on the chat screen
        val feed = VoiceCallFeed()
        val echoWindow = RingBuffer<String>(ECHO_WINDOW_CAPACITY_CHARS)
        val gate = VoiceCallRequest(echoWindow)
        val executor = deps.desks.executor(conversation, gate)
        val bridge = VoiceDeskBridge(desk, executor, { currentRealtime }, ::deskReportSpeech, onSpoken = echoWindow::append)
        // The session's callbacks need to report back to the session (typed result shown): declare it first, build it below
        lateinit var session: VoiceCallSession
        val idleMinutes = VoiceModelEnvironment.get(deps.context).catalog.state.value.selections.idleMinutes
        val callScope = CoroutineScope(SupervisorJob(deps.scope.coroutineContext[kotlinx.coroutines.Job]) + Dispatchers.Default)
        this.callScope = callScope
        session = VoiceCallSession(
            scope = callScope,
            audio = AndroidVoiceCallAudio(deps.context),
            foregroundResumed = deps.foregroundResumed,
            connect = connect@{
                if (standard) {
                    return@connect try {
                        cascade.open(
                            CallUse.InApp,
                            DeskPrompt.user(spoken = true, persona = deps.persona(), toolIndex = DeskToolIndex.text),
                            DeskTools.specs(DeskToolSet.User).map(LlmBrain::toolSpec),
                            language = null,
                            prior = deps.turns(conversation),
                            background = deps.desks.background(conversation),
                            meter = deps.meter(conversation),
                        ).also { currentRealtime = it }
                    } catch (e: VoiceModelError) {
                        throw VolcRealtimeException(VolcRealtimeException.Kind.AUTH)
                    }
                }
                val profile = profile!!
                val credentials = activeCredentials(profile)
                    ?: throw VolcRealtimeException(VolcRealtimeException.Kind.AUTH)
                // The realtime model has no per-turn background notes: at the start, put the task board and related memories into the instructions (memories are retrieved once using this conversation's latest user words),
                // later changes are read to it through front-desk reports.
                val board = deps.desks.background(conversation).opening(deps.turns(conversation)).orEmpty().take(MAX_OPENING_BOARD_CHARS)
                VolcRealtimeClient(endpoint = profile.endpoint).connect(
                    credentials,
                    VolcRealtimeConfig(
                        systemPrompt = board,
                        speaker = profile.speaker,
                        model = profile.model,
                        agentTools = true,
                        protocol = profile.protocol,
                        deskPersona = deps.persona(),
                    ),
                ).also { currentRealtime = it }
            },
            greeting = tr(R.string.voicecall_greeting),
            echoWindow = echoWindow,
            // Hang up after this long with nothing new: the minutes set in "Call mode", 0 means never hang up automatically
            idleMs = idleMinutes.takeIf { it > 0 }?.let { it * 60_000L },
            idleCue = VOICECALL_IDLE_CUE,
            idleLine = tr(R.string.voicecall_idle_line),
            requestGate = gate,
            onDeskCall = { callId, name, args ->
                callScope.launch {
                    val result = bridge.onFunctionCall(callId, name, args)
                    startedTask(result)?.let(transcript::onTask)
                }
            },
            onTypedText = { text ->
                callScope.launch {
                    // The realtime session does not take text: dispatch the typed text as is as a task, and say one sentence locally about the result
                    val result = bridge.dispatchTyped(text)
                    startedTask(result)?.let(transcript::onTask)
                    typedDeskResult(result).let {
                        transcript.onAssistant(it)
                        feed.onAssistant(it, isFinal = true)
                    }
                    session.onLocalReply()
                }
            },
            onUserTranscript = { text, isFinal ->
                feed.onUser(text, isFinal)
                if (isFinal) transcript.onUser(text)
            },
            onAssistantTranscript = { text, isFinal ->
                feed.onAssistant(text, isFinal)
                if (isFinal) transcript.onAssistant(text)
            },
            onAssistantDraft = feed::onAssistantDraft,
        )
        // When there is already an active session the service refuses a second call: destroy the new session immediately so it does not hold the audio
        val attached = runCatching { deps.attachService(session) }.getOrElse {
            session.end(EndReason.Hangup)
            return
        }
        if (!attached) {
            session.end(EndReason.Hangup)
            return
        }
        // Stay attached to the front desk only while the call is alive; once it ends (even with the page hidden) let go, the chat screen takes it back, and later reports no longer fall to the catch-all
        callScope.launch(start = CoroutineStart.UNDISPATCHED) {
            bridge.attachWhileLive(session.state)
            // If it has already switched to the next call by now, do not touch that call's session
            if (this@VoiceCallController.callScope === callScope) currentRealtime = null
        }
        // The front desk's task board goes into the conversation feed: one card per task, progress adds steps; task progress also counts as new content in the call and restarts the silence hang-up timer
        callScope.launch {
            desk.active.collect {
                feed.onTasks(it)
                session.onActivity()
            }
        }
        val busy = desk.active
            .map { views -> views.any { it.state == DeskTaskPhase.Running || it.state == DeskTaskPhase.Queued } }
            .stateIn(callScope, SharingStarted.Eagerly, false)
        stage = VoiceCallStage.InCall(
            VoiceCallHolder(session, busy, VoiceCallAudioRoute(deps.context), transcript, feed, deps.screens, deps.frames, conversation),
        )
        showPage()
    }

    /** The ID of the task that started or was queued, from the dispatch result; null for other results. */
    private fun startedTask(result: kotlinx.serialization.json.JsonObject): String? {
        val status = (result["status"] as? JsonPrimitive)?.content
        if (status != "started" && status != "queued") return null
        return (result["task_id"] as? JsonPrimitive)?.content
    }

    private companion object {
        /** At most this many characters of task board and memories in the realtime session's opening instructions (the instructions have a total length limit). */
        const val MAX_OPENING_BOARD_CHARS = 4_000
    }
}

/** Production dependencies of the call page; all are functions, filled in by the host (the layer where ChatScreen lives) from the App container. */
class VoiceCallDeps(
    val context: android.content.Context,
    val scope: CoroutineScope,
    /** App-level scope (outlives the page): used for wrap-up that must finish after the page is destroyed. */
    val appScope: CoroutineScope,
    val profile: () -> CallVoiceProfile,
    val credentials: (String) -> VolcRealtimeCredentials?,
    val foregroundResumed: StateFlow<Boolean>,
    /** The front desk of each conversation: the call continues the one of the originating conversation. */
    val desks: DeskRegistry,
    val conversationId: () -> String?,
    /** When there is no originating conversation (the chat screen is a blank new chat, or opened straight from the capsule), take a conversation, and the chat screen also moves to it; returns its ID. */
    val newConversation: () -> String,
    /** Which front-desk conversation a task conversation dispatched by the front desk belongs to; null if it is not a task conversation. */
    val deskParent: (String) -> String? = { null },
    /** The existing turns of a conversation, given to the thinking model at the start in standard mode so it picks up the earlier context. */
    val turns: (String) -> List<ChatTurn>,
    val appendTurn: suspend (String, ChatTurn) -> Unit,
    /** Record a call record for the conversation (one on connect, the end added on hang-up). */
    val recordCall: suspend (String, com.wangzan101.mika.chat.ConversationCall) -> Unit = { _, _ -> },
    val attachService: (VoiceCallSession) -> Boolean,
    /** The persona the front desk uses right now (form of address and persona layer), fetched once on each connect. */
    val persona: () -> DeskPersona = { DeskPersona() },
    /** Open a conversation (when a task card is tapped and that task has no run to view yet, go to its conversation). */
    val openConversation: (String) -> Unit = {},
    /** Open a run's run timeline on top of the call page; going back from that page returns to the call page. */
    val openRun: (runId: String) -> Unit = {},
    /** A conversation's call records ([com.wangzan101.mika.chat.ConversationCall]), updated whenever one is written. */
    val calls: (String) -> kotlinx.coroutines.flow.Flow<List<com.wangzan101.mika.chat.ConversationCall>> = { kotlinx.coroutines.flow.flowOf(emptyList()) },
    /** Go to that conversation in the chat screen, at the start of that call (tapping an entry in the call history). */
    val openCallRecord: (conversationId: String, callId: String) -> Unit = { _, _ -> },
    /** The run currently running for this task (conversation ID); null when not running. */
    val liveRun: (String) -> String? = { null },
    /** Task conversations that currently have a virtual display or a web page. */
    val screens: StateFlow<Set<String>> = MutableStateFlow(emptySet()),
    /** The live frame of this task's (conversation ID) display; null when none is running. */
    val frames: (String) -> StateFlow<Bitmap?>? = { null },
    /** Conversation usage meter; standard-mode calls are counted against this conversation. */
    val meter: (String) -> com.wangzan101.mika.core.model.usage.ConversationMeter? = { null },
)

/** The call controller: the host ([VoiceCallHost]) and the call page ([VoiceCallScreen]) share this one; it lives outside navigation. */
@Composable
fun rememberVoiceCallController(deps: VoiceCallDeps): VoiceCallController {
    val context = LocalContext.current
    return remember(deps) {
        VoiceCallController(
            deps,
            micGranted = {
                context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            },
            micPermanentlyDenied = {
                context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED &&
                    MicDenial.Call.blocked(context)
            },
            markMicDenied = { MicDenial.Call.record(context, denied = true) },
        )
    }
}

/**
 * Host of the call (outside navigation, always present): opens (or returns to) the call when [openSignal] changes; the gate's three buttons, the permission result
 * and the recheck on returning to the foreground are all wired up. The call page itself is one page in the page stack ([VoiceCallScreen]); [showPage]/[hidePage] connect to navigation.
 * The host does not know whether the foreground service is there - keep-alive is the service's job, here only the session state matters.
 */
@Composable
fun VoiceCallHost(
    controller: VoiceCallController,
    openSignal: Int,
    onGoConfigure: (VoiceCallGateStage) -> Unit,
    showPage: () -> Unit,
    hidePage: () -> Unit,
) {
    val context = LocalContext.current
    SideEffect {
        controller.showPage = showPage
        controller.hidePage = hidePage
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        controller.onPermissionResult(granted)
    }
    LaunchedEffect(openSignal) { if (openSignal > 0) controller.start() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { controller.onResume() }
    DisposableEffect(controller) { onDispose { controller.teardown() } }

    // Advancing the call state: on connect take over the speakerphone route and record this call; on a final state restore the route and write back the transcript and the call record (NonCancellable inside close)
    val call = (controller.stage as? VoiceCallStage.InCall)?.call
    LaunchedEffect(call) {
        if (call == null) return@LaunchedEffect
        call.session.state.collect { state ->
            when (state) {
                is VoiceCallState.Active -> {
                    call.audioRoute.begin()
                    call.transcript.onConnected(state.startedAt)
                }
                is VoiceCallState.Failed -> call.audioRoute.end()
                is VoiceCallState.Ended -> {
                    call.audioRoute.end()
                    call.transcript.close(state.reason.wire)
                }
                else -> Unit
            }
        }
    }

    val gate = controller.stage as? VoiceCallStage.Gate ?: return
    VoiceCallGate(
        gate.stage,
        onRequestPermission = { permission.launch(Manifest.permission.RECORD_AUDIO) },
        onOpenSettings = {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        },
        onGoConfigure = {
            controller.collapse()
            onGoConfigure(gate.stage)
        },
        onCollapse = controller::collapse,
    )
}

/**
 * The call page in the page stack: shows only this call. The back key and collapse at the top left both pop one page (the call keeps going, other pages have the "On a call" bar at the top);
 * tapping a task card opens the run timeline on top, and back returns here. When there is no call to show (process recreated, call already torn down) it leaves this page directly; [onGone] connects to navigation.
 */
@Composable
fun VoiceCallScreen(controller: VoiceCallController, onGone: () -> Unit) {
    val call = (controller.stage as? VoiceCallStage.InCall)?.call
    if (call == null) {
        LaunchedEffect(Unit) { onGone() }
        return
    }
    BackHandler { controller.collapse() }
    val deps = controller.deps
    val calls by remember(call) { deps.calls(call.conversationId) }.collectAsState(emptyList())
    VoiceCallPage(
        call,
        onCollapse = controller::collapse,
        onOpenTask = { controller.openTask(it.taskId, it.phase) },
        calls = calls,
        onOpenRecord = { deps.openCallRecord(call.conversationId, it) },
    )
}
