// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.tool.fail
import com.wangzan101.mika.core.run.trace.RunTrace
import com.wangzan101.mika.core.safety.guard.OperationGuards
import com.wangzan101.mika.core.safety.guard.GuardVerdict
import com.wangzan101.mika.core.screen.observation.Place
import com.wangzan101.mika.core.screen.observation.tag
import com.wangzan101.mika.core.prompt.Feedback
import com.wangzan101.mika.core.prompt.PromptVersion
import com.wangzan101.mika.core.tool.parseArgs
import com.wangzan101.mika.core.action.ActionExecutor
import com.wangzan101.mika.core.action.ActionOutcome
import com.wangzan101.mika.core.action.ActionRecorder
import com.wangzan101.mika.core.action.OutwardPacing
import com.wangzan101.mika.core.action.ApprovalSettings
import com.wangzan101.mika.core.action.ConfirmChoice
import com.wangzan101.mika.core.action.FollowUp
import com.wangzan101.mika.core.action.Origin
import com.wangzan101.mika.core.action.Presented
import com.wangzan101.mika.core.action.Refusals
import com.wangzan101.mika.core.device.access.AppAccessDenied
import com.wangzan101.mika.core.model.Author
import com.wangzan101.mika.core.safety.gate.ConfirmationGate
import com.wangzan101.mika.core.safety.gate.ConfirmationRequest
import com.wangzan101.mika.core.learn.knowledge.AppKindLookup
import com.wangzan101.mika.core.learn.knowledge.ChannelFacts
import com.wangzan101.mika.core.learn.knowledge.KnowledgeStore
import com.wangzan101.mika.core.learn.knowledge.GuideCatalog
import com.wangzan101.mika.core.learn.memory.ProfileEntry
import com.wangzan101.mika.core.learn.memory.MemoryStore
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import com.wangzan101.mika.core.model.StopReason
import com.wangzan101.mika.core.model.ToolSpec
import com.wangzan101.mika.core.model.takeWhole
import com.wangzan101.mika.core.proactive.ObservedContext
import com.wangzan101.mika.core.run.record.Redactor
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.run.record.RunSink
import com.wangzan101.mika.core.run.RunEventBus
import com.wangzan101.mika.core.run.RunInbox
import com.wangzan101.mika.core.run.RunSpec
import com.wangzan101.mika.core.run.RunProvenance
import com.wangzan101.mika.core.run.RunOrigin
import com.wangzan101.mika.core.run.Interaction
import com.wangzan101.mika.core.run.LocalInteraction
import com.wangzan101.mika.core.run.Delivery
import com.wangzan101.mika.core.model.usage.RunUsageTally
import com.wangzan101.mika.core.tool.HandBack
import com.wangzan101.mika.core.tool.HandBackOutcome
import com.wangzan101.mika.core.tool.Outcome
import com.wangzan101.mika.core.tool.AskPort
import com.wangzan101.mika.core.tool.ToolDispatcher
import com.wangzan101.mika.core.tool.ToolExecution
import com.wangzan101.mika.core.tool.Verb
import com.wangzan101.mika.core.learn.replay.RouteMatcher
import com.wangzan101.mika.core.screen.map.ScreenMapStore
import com.wangzan101.mika.core.safety.verify.Verifier
import com.wangzan101.mika.core.safety.verify.VerifyTexts
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.time.ZoneId
import com.wangzan101.mika.core.screen.user.UserScreenSource

/** A separate look after the batch finishes: content and frame from the same moment. */
internal fun batchViewNote(content: String) = Feedback.format("batch_view_note", "screen" to content)

/** After the progress block is taken out, the remaining text stays one assistant message; calls and their private data are kept as is. */
internal fun cleanReplyParts(parts: List<Part>, text: String): List<Part> {
    var textWritten = false
    return parts.mapNotNull { part ->
        if (part !is Part.Text) part else if (textWritten) null else {
            textWritten = true
            Part.Text(text).takeIf { text.isNotEmpty() }
        }
    }
}

/**
 * Writing and editing Mika's own memory does not first ask "is this discussion or an operation". That decision governs whether to go read or act on Apps and websites; these two tools only touch Mika's own memory,
 * each has its own checks (the quote must come from the user's words in this turn; editing and deleting also need the words to say explicitly to edit or delete, see MemoryTools), and the change can be undone on the result card.
 * When it was left to that decision, phrases like "sum this up and save it to memory" or "make those few entries more concise" were all judged as discussion on a real device: the call was dropped and re-asked without tools,
 * so the model had to write the call as text, and the task ended with "tool call not recognized".
 * Merely asking, such as "if I asked you to delete that one, what would you do", is refused by memory_edit itself (see onlyAsking in MemoryEdit).
 */
private val MEMORY_WRITE_VERBS = setOf(Verb.MemorySave, Verb.MemoryEdit)
private val MEMORY_VERBS = setOf(Verb.MemorySearch, Verb.MemorySave, Verb.MemoryEdit)
/** While discussing history, it can still look up local memory and skill material and the records of earlier turns; these calls do not open Apps or websites. */
private val DISCUSSION_LOOKUP_VERBS = setOf(Verb.MemorySearch, Verb.KnowledgeSearch, Verb.KnowledgeRead, Verb.SkillSearch, Verb.SkillRead, Verb.HistoryRead, Verb.NoticesRead)
/**
 * Looking up, recording into and undoing the user's own mini apps also skips the intent check: it only touches the user's data on this phone, opens no App or website, and what is written can be undone on the result card.
 * When it was left to that check, "lunch cost 32 yuan" was judged as discussion on a real device; the model only replied "I'll record it", wrote nothing, and the task still counted as done.
 * Creating or editing a mini app (miniapp_save) still goes through the check: that changes the tool itself, not recording an entry.
 */
private val MINIAPP_DATA_VERBS = setOf(Verb.MiniAppOpen, Verb.MiniAppQuery, Verb.MiniAppRun, Verb.MiniAppUndo)

/**
 * Drives the "model ↔ tools" loop and only schedules: ask the model ([ModelCaller]) → hand to the execution entry point ([ActionExecutor]) →
 * decide reminders, advice and outcome by policy ([TurnPolicy], [StopRules], [StuckAdvice], [NoticePolicy]) → write into history.
 * Outcome: a reply without tool calls is the final answer to the user (checked by [AnswerReview]; sources are found by code in the evidence ledger);
 * text written along with calls is a progress note ([TaskState.Running.narration]). Can't be done, needs to ask the user, needs the user to do it by hand: these go through end_not_done,
 * ask_user and hand_to_user respectively. Only an empty reply (or one cut off by the output limit) gets a reminder, and only once.
 * Each turn executes only the first tool call; write actions first pass [gate] (suspends when a capability's precondition is not met, such as the phone being locked); the guard conclusion goes into the guard field of the tool result.
 * Before suspending, gate reports the reason with setWaiting (the [TaskState.Held] given by the capability), and passes null when letting through;
 * while waiting, that state is shown outside, and Running is restored afterwards.
 * The run is handed to [sink] as [RunEvent]s (redacted, large fields truncated); saved frames are handed out through [RunSink.media].
 */
class AgentLoop(
    internal val model: ChatModel,
    internal val tools: ToolDispatcher,
    internal val basePrompt: String,
    internal val maxSteps: Int = DEFAULT_MAX_STEPS,
    internal val gate: suspend (setWaiting: (TaskState?) -> Unit) -> Unit = {},
    internal val knowledge: KnowledgeStore? = null,
    /** Screen maps (page structure) of each App; not injected when null. Given together with APP.md when entering an App that has a map. */
    internal val screenMaps: ScreenMapStore? = null,
    sink: RunSink = RunSink.NONE,
    /** Installed Apps (package name, display name), used only to pick reference material by the task text; treated as an empty list when unavailable. */
    internal val installedApps: suspend () -> List<Pair<String, String>> = { emptyList() },
    /** Asks the system which App on this phone handles a category (calculator, calendar...), for the App candidates at the start (see [AppCandidates]); when null, only searches by display name. */
    internal val appKinds: AppKindLookup? = null,
    /** Independent check before the final answer is handed over, requested only by risk (see [AnswerReview]); when null only a literal check is done (the product path must provide it). */
    internal val verifier: Verifier? = null,
    /** The confirmation gate for payments; the autonomous execution path passes null and request_confirmation is not offered to the model either. */
    internal val confirmations: ConfirmationGate? = ConfirmationGate(),
    /** Ask / Autonomous (when switched to Autonomous midway, followed from the next step); Ask by default. */
    internal val approvals: ApprovalSettings = ApprovalSettings.ASK,
    /** Time limit for the user to answer a confirmation; on expiry it counts as denied; when null it waits forever (tests). */
    confirmTimeoutMs: Long? = null,
    /** Mika's own package name: write actions on it are not done. */
    internal val selfPackage: String? = null,
    /** Time limit for the user to answer a follow-up question (ask_user and the ambiguity question before starting); timed by the coroutine dispatcher's clock, virtual time in tests. */
    inputTimeoutMs: Long = DEFAULT_INPUT_TIMEOUT_MS,
    /** Facts for choosing a channel; when given, an "available channels" line is injected at the start of the task. */
    internal val channelFacts: (suspend () -> ChannelFacts)? = null,
    /** Speed-up switches; all off by default. */
    val flags: SpeedFlags = SpeedFlags.OFF,
    /** Clock for event times and durations; replaced by a fake clock in tests. */
    internal val clock: () -> Long = System::currentTimeMillis,
    /** Splitting work between large and small models; used only when flags.lightSteps is on. */
    router: ModelRouter? = null,
    /** Independent intent check the first time a UI conversation wants to use tools; null keeps the old behavior of evaluation and other entry points. */
    internal val intentJudge: ChatModel? = null,
    /** Optional typed intent decision; when unsure or failing it still asks intentJudge; it does not replace the main model or the execution gates. */
    intentDecision: com.wangzan101.mika.core.model.decision.DecisionModel? = null,
    /** Route matching for replay; used only when flags.replay is on. */
    routes: RouteMatcher? = null,
    /** Skill catalog (including personal skills); at task start lists all skills and gives an index of a few App/site knowledge entries by goal. No index when null or when [recommendSkills] is off. */
    internal val skills: GuideCatalog? = null,
    internal val recommendSkills: Boolean = true,
    /** Memory; when null (or the master switch is off) there is no search, no injection, and no memory_* tools. */
    internal val memory: MemoryStore? = null,
    /** The local time in the runtime state is written in this time zone. */
    internal val zone: ZoneId = ZoneId.systemDefault(),
    /** Retries when a model call hits a transient failure (rate limiting, 5xx, network). */
    retry: RetryPolicy = RetryPolicy(),
    /** Asked once before a reply without calls is accepted as the final answer (see [BeforeAccept]); accepts as is by default. Not asked in the last turn after the steps run out. */
    internal val beforeAccept: suspend (answer: String) -> BeforeAccept = { BeforeAccept.Accept },
    internal val interaction: Interaction = LocalInteraction,
    internal val profileSnapshot: List<ProfileEntry> = emptyList(),
    internal val autonomous: Boolean = false,
    /** The part Proactive collected from notifications that qualifies to be carried into this task (see [com.wangzan101.mika.core.proactive.ObservedContext]); null if none. */
    internal val observed: String? = null,
    /** Additional notes attached when the front desk dispatches work (background and summary); enters the context as Mika's note, not as the user's own words ([utterances]). null if none. */
    internal val deskNote: String? = null,
    /** Mini app index at the start (see [com.wangzan101.mika.core.miniapp.MiniAppIndex]), fetched by the caller according to the source; null if none. */
    internal val miniapps: String? = null,
    /** The interactive UI turns on the visible text stream; evaluation and background calls keep the original request format. */
    internal val streamReplies: Boolean = false,
    /** Screens the user sent in this conversation (see [UserScreenTurns]); without it, the line carrying a screen goes to the model as is. */
    internal val userScreens: UserScreenSource? = null,
    /** Evaluation can keep the old final check; the interactive product observes results during execution, and the finish only sorts out sources. */
    internal val reviewFinalAnswer: Boolean = true,
    /** Spacing between two outward actions (send, submit) done one after another in the same website or App; no waiting by default. */
    internal val outwardPacing: OutwardPacing = OutwardPacing.Off,
    /** Fallback chain of the main model; [modelChainProviderIds] runs parallel to the main model and the fallback models. */
    internal val modelFallbacks: List<ChatModel> = emptyList(),
    internal val modelChainProviderIds: List<String?> = emptyList(),
    internal val trace: RunTrace? = null,
    /** Plugin prompt hook: the assembled system prompt passes through it before going to the model; sent as is when null. */
    internal val promptTransform: (suspend (String) -> String)? = null,
    /** The persona used in this turn (name · revision); written only into the run record, not used in prompt assembly. null without a persona. */
    internal val personaLabel: String? = null,
    internal val stages: TaskStages? = null,
) {
    init {
        require(maxSteps > 0) { "maxSteps must be positive" }
        // Only with replay on are the target element and anchors captured before write actions
        tools.captureTargets = flags.replay
        tools.observeMcpCalls(::showMcpCall)
    }

    /** Run record: written in causal order (see [RecordOrder]). */
    val events = RunEventBus().also { bus ->
        bus.subscribe(sink)
        trace?.let { bus.subscribe(it) }
    }
    internal val sink = RecordOrder(events).also { order ->
        // Every observation entered in the evidence ledger goes into the run record as is (following the result of the call that read it)
        tools.observer = { record { order.observed(RunEvent.Observed.of(it)) } }
    }

    internal val caller = ModelCaller(model, tools, router, flags, retry, ::emit, ::now, autonomous, trace, modelFallbacks, modelChainProviderIds)
    internal val intentGate = intentJudge?.let {
        IntentGate(it, model.takeUnless { main -> main === it }, intentDecision) { detail ->
            emit(RunEvent.State(now(), "jev_intent", detail))
        }
    }
    internal val routeMatcher = routes
    /** Context builder for this task (shell, budget, reference material already given). */
    internal var ctx = ContextBuilder()
    /** Screens the user sent in this task (built at the start). */
    internal var screens: UserScreenTurns? = null
    /** How the user's own words for this run look when given to the model (replaced by a note when carrying a screen, see [UserScreenTurns]); null before starting. Outcome judgment and memory extraction read it. */
    @Volatile var taskText: String? = null
        internal set
    /**
     * What the user typed this time in their latest message (the opening words or a steer), see [ownWords]; when a steer has no typed text (only a screen sent, only text selected), the previous one is kept.
     * The language hint and the answer's language check go by it; quotes for memory and skills accept [UserWords.said] (which also recognizes the user's own earlier words they quoted).
     */
    internal var latestWords = ""

    internal val _state = MutableStateFlow<TaskState>(TaskState.Idle)
    val state: StateFlow<TaskState> = _state.asStateFlow()

    @Volatile internal var usedMemory: List<String> = emptyList()
    /** IDs of the entries listed in this task's memory block; read after the task ends. */
    val usedMemoryIds: List<String> get() = usedMemory

    /** Whether this task started with the part "obtained from notifications"; read after the task ends (if it did, memory is not extracted automatically, known without reading the run record). */
    val carriedObserved: Boolean get() = observed != null

    /** Capability groups this task actually used (recorded in this turn, opened in advance at the start of the next turn); read after the task ends. */
    val usedGroups: Set<String> get() = tools.used

    /** What the user said in this task (for quote checks in memory_save and skill_save); collected when given, only in memory, cleared at the start of each task. */
    internal val utterances get() = tools.utterances

    internal val user = UserExchange(tools, confirmations, confirmTimeoutMs, inputTimeoutMs, { utterances }, { _state.value = it }, ::emit, ::now)
    /** Per-call approval for Mika's own tools: reuses the path that waits for the user's answer, waiting inside the same tool call rather than splitting it into two steps. */
    internal val askPort = object : AskPort {
        override suspend fun awaitAnswer(prompt: String, options: List<String>?) = user.awaitAnswer(prompt, options)
    }
    init { tools.ctx.ask = askPort }
    internal val replay = routes?.let { RouteReplay(it, tools, ::awaitGate, { r -> gateState = r; _state.value = r }, ::emit, clock) }

    @Volatile internal var job: Job? = null
    /** UI state restored after the lock screen / taken-away gate finishes waiting (the current step, batch or replay). */
    @Volatile internal var gateState: TaskState = TaskState.Idle
    @Volatile internal var cancelRequested = false
    /** The step whose request was withdrawn by a steer; streaming text arriving late after that is no longer shown. */
    @Volatile internal var interruptedStep = 0
    /** What the user said in earlier turns of this conversation, given only to the check to understand follow-ups; contains nothing from the working model. */
    internal var earlierGoals: List<String> = emptyList()
    /** The outcome of this run; needed for route counting after the outcome is judged ([noteOutcome]). */
    @Volatile internal var lastEnd: TaskState? = null
    /** This run did something: called a tool other than lookups (memory, knowledge, skills, history, notifications), or replayed a route. false for pure Q&A; the finish uses it to decide whether to judge the outcome. */
    @Volatile var handsOn: Boolean = false
        private set
    internal val review = AnswerReview(tools, verifier, ::emit, ::now)
    /** Frame IDs saved at each step of this task (step → IDs); the answer's sources attach frames by it. */
    internal val media = mutableMapOf<Int, MutableList<Int>>()
    /** This task's answer has already been sent back once because the check did not match; if it does not match again it is handed over marked as unverified, not sent back again. */
    internal var gapsNudged = false
    internal var provenance = RunProvenance()
    val activeAsk: Delivery.Ask? get() = user.activeAsk

    /** New entry point: steers and controls in the same conversation come in through [inbox]; the old entry point keeps using the same execution path. */
    suspend fun run(spec: RunSpec, inbox: RunInbox): TaskState {
        suspend fun start() = runInternal(spec.goal, spec.priorTurns, inbox, spec.provenance, spec.threadId, spec.tokenBudget)
        // The App installs a shared tally around the whole run, and subtasks reuse it; when the core entry point is called directly, this makes sure the RunSpec budget takes effect.
        if (spec.tokenBudget == null || currentCoroutineContext()[RunUsageTally] != null) return start()
        return withContext(RunUsageTally(spec.tokenBudget)) { start() }
    }

    suspend fun run(task: String, priorTurns: List<Turn> = emptyList()): TaskState =
        runInternal(task, priorTurns, null, RunProvenance(), "local")

    internal suspend fun runInternal(
        task: String, priorTurns: List<Turn>, inbox: RunInbox?, runProvenance: RunProvenance, threadId: String,
        tokenBudget: Long? = null,
    ): TaskState {
        cancelRequested = false
        provenance = runProvenance
        user.begin(threadId, runProvenance, interaction)
        inbox?.bind(object : RunInbox.Handler {
            override suspend fun answer(text: String, askId: String?) = user.answerInput(text, askId)
            override suspend fun confirm(choice: ConfirmChoice, askId: String?) = user.answerConfirmation(choice, askId)
            override suspend fun handBack(result: HandBack, askId: String?) = user.resumeAfterTakeover(result, askId)
            override fun cancel() = this@AgentLoop.cancel()
        })
        caller.reset(basePrompt)
        caller.promptTransform = promptTransform
        // An approval is valid only within one task
        confirmations?.reset()
        utterances?.clear()
        emit(RunEvent.TaskStarted(now(), Redactor.text(task), model.name,
            origin = runProvenance.origin.takeIf { it != RunOrigin.Ui }?.name?.lowercase(),
            stepLimit = maxSteps.takeIf { it != Int.MAX_VALUE }, tokenBudget = tokenBudget))
        // The persona is recorded after TaskStarted, so the timeline reads as "who was used at the start"; nothing is written without a persona
        personaLabel?.let { emit(RunEvent.State(now(), "persona", it)) }
        var end: TaskState? = null
        replay?.reset()
        lastEnd = null
        handsOn = false
        try {
            end = runLoop(task, priorTurns, inbox)
            lastEnd = end
            return end
        } catch (e: CancellationException) {
            end = TaskState.Cancelled
            throw e
        } finally {
            tools.taskEnded()
            emit(ended(end))
            inbox?.close()
        }
    }

    internal suspend fun runLoop(task: String, priorTurns: List<Turn>, inbox: RunInbox?): TaskState {
        val end = try {
            coroutineScope {
                // The steer signal is put in the context of the whole run: waits that lose nothing when withdrawn end early because of it (see waitOrSteer)
                val body = async(inbox?.signal ?: EmptyCoroutineContext) { loop(task, priorTurns, inbox) }
                job = body
                if (cancelRequested) body.cancel()
                body.await()
            }
        } catch (e: CancellationException) {
            if (!cancelRequested) throw e
            TaskState.Cancelled
        } finally {
            job = null
            user.clear()
            confirmations?.reset()
        }
        _state.value = end
        return end
    }

    /** Passes [gate] before a write action: shows the reason for waiting while suspended, restores [gateState] afterwards. */
    internal suspend fun awaitGate() {
        try {
            gate { waiting ->
                _state.value = waiting ?: gateState
                if (waiting != null) emit(waitingEvent(waiting))
            }
        } finally {
            _state.value = gateState
        }
    }

    /**
     * Called after the handed-over answer's outcome has been judged ([OutcomeJudge]): a route that replay finished is counted as one success only when it got done ([LearnGate]).
     * Failed and cancelled tasks are not judged and need no call; without the call no success is recorded.
     */
    suspend fun noteOutcome(outcome: RunOutcome) {
        val end = lastEnd ?: return
        replay?.noteResult(end, outcome)
    }

    /** The outcome of handing back a takeover; the outcome goes to the model as the tool result of hand_to_user. */
    suspend fun resumeAfterTakeover(result: HandBack) = user.resumeAfterTakeover(result)

    /** The old way of handing back: always counts as complete; when [note] is [USER_FINISHED_NOTE] it means the user says they finished it themselves. */
    suspend fun resumeAfterTakeover(note: String) =
        resumeAfterTakeover(HandBack(HandBackOutcome.complete, userFinished = note == USER_FINISHED_NOTE))

    /** Answers a follow-up question; returns false when no question is waiting (timed out, already answered), and the UI tells the user the answer came too late. */
    suspend fun answerInput(text: String): Boolean = user.answerInput(text)

    fun cancelInput(askId: String): Boolean = user.cancelInput(askId)

    suspend fun answerConfirmation(approved: Boolean) = answerConfirmation(if (approved) ConfirmChoice.Once else ConfirmChoice.Deny)

    suspend fun answerConfirmation(choice: ConfirmChoice) = user.answerConfirmation(choice)

    fun cancel() {
        cancelRequested = true
        job?.cancel()
    }

    internal data class LoopOpening(
        val task: String,
        val priorTurns: List<Turn>,
        val screen: UserScreenTurns.Rendered?,
        val context: Message?,
        val memoryMessage: String?,
    )

    internal data class LoopHistory(val messages: MutableList<Message>, val labels: Map<String, String>)

    /** The tool list currently offered to the model and its system prompt: replaced together when a new group is opened, unchanged word for word otherwise. */
    internal inner class ToolOffer {
        private var openGroups = tools.expanded
        private val extra = listOfNotNull(BatchRunner.spec(tools.batchable()).takeIf { flags.batchSteps })
        var current = emptyList<ToolSpec>()
            internal set

        private fun keep(spec: ToolSpec): Boolean {
            val verb = tools.verb(spec.name)
            return (confirmations != null || verb != Verb.RequestConfirmation) && (memory != null || verb !in MEMORY_VERBS)
        }

        fun recordPromptVersion(): List<String> {
            // The prompt version is computed as if every group were open: the same prompt version does not differ by which groups were opened this time
            val everything = tools.offeredNow(extra, all = true).filter(::keep)
            emit(RunEvent.PromptVersion(now(), PromptVersion.of(SystemPrompt.assemble(basePrompt, tools.promptSections(everything, all = true)), everything)))
            return everything.map { it.name }
        }

        // Before each model call: when a new group was opened, tools and system prompt change with it; otherwise unchanged word for word
        fun refresh() {
            val offer = tools.offeredNow(extra).filter(::keep)
            if (offer == current) return
            current = offer
            caller.systemPrompt = SystemPrompt.assemble(basePrompt, tools.promptSections(current))
            (tools.expanded - openGroups).forEach { emit(RunEvent.State(now(), "tools_opened", it)) }
            openGroups = tools.expanded
        }
    }

    internal suspend fun loop(raw: String, rawPrior: List<Turn>, inbox: RunInbox?): TaskState {
        openingMarks = mutableListOf("start" to now())
        val opening = prepareOpening(raw, rawPrior)
        openingMark("opening")
        val task = opening.task
        // Opened in advance at the start: groups used in the previous turn, and those this message is sure to need (see ToolDispatcher.preload)
        tools.preload(task, opening.priorTurns.lastOrNull()?.groups.orEmpty()).forEach { emit(RunEvent.State(now(), "tools_preloaded", it)) }
        val offer = ToolOffer()
        val allToolNames = offer.recordPromptVersion()
        offer.refresh()
        openingMark("tools")
        val guards = OperationGuards(maxSteps)
        val recorder = ActionRecorder(sink, clock, saveScreen = { id, png -> sink.media(id, png) })
        val executor = ActionExecutor(tools, guards, confirmations, gate = ::awaitGate, recorder = recorder, offScreen = tools.offScreenGuard(), approvals = approvals,
            provenance = provenance,
            selfPackage = selfPackage, autonomous = autonomous, pacing = outwardPacing, onScreenAction = stages?.let { it::action })
        media.clear()
        gapsNudged = false
        interruptedStep = 0
        // All context except the user's own words is generated through it: one shell, one budget
        ctx = ContextBuilder(ContextBudget.forWindow(model.capabilities.contextTokens), zone = zone)
        val (history, labels) = prepareHistory(opening)
        return LoopSession(opening, offer, allToolNames, guards, recorder, executor, history, labels, inbox).run()
    }

    /** State shared by model turns and tool execution within one run; each suspending phase manages its own temporaries. */
    internal inner class LoopSession(
        private val opening: LoopOpening,
        private val offer: ToolOffer,
        private val allToolNames: List<String>,
        private val guards: OperationGuards,
        private val recorder: ActionRecorder,
        private val executor: ActionExecutor,
        private val history: MutableList<Message>,
        private val labels: Map<String, String>,
        private val inbox: RunInbox?,
    ) {
        private val task = opening.task
        private var note = ""
        private var emptyNudged = false
        private var progressOnlyTurns = 0
        private var truncatedCallTurns = 0
        // Only after calling tools is there material to check; handing payment to the user counts like letting an outward action through: the answer needs a separate check
        private var acted = false
        private var paymentHandedOver = false
        // The user answered a follow-up question and nothing else has been done yet: if the final answer is about to be handed over now, first remind once to act on it (see [owedFollowUp])
        private var answered: String? = null
        private var followUpNudged = false
        private var resultReadNudged = false
        private var languageNudged = false
        // A reply where the tool call leaked as text was just sent back once (see [LeakedToolCall]); reset once a tool is called properly
        private var leakNudged = false
        // Since the last call whose result itself said the change went through (the tool declares committed on the result, see [ToolExecution.committed]: saving a mini app, recording an entry or undoing a batch, writing memory, changing scheduled tasks and Mika's own settings), no call has failed.
        // Calling end_not_done at this point is most likely using it as a "wrap-up": "The task is done, no need to end as failed.", yet the task gets recorded as not done. Remind once first; only a second call counts
        private var changeWentThrough = false
        private var endQuestioned = false
        private fun facts() = ReviewFacts(acted, paymentHandedOver || recorder.outwardActs > 0, recorder.lastChangeMark?.let { !tools.readSince(it) } == true)
        // On the web, knowledge is looked up by domain only the first time each site is entered
        private val visitedSites = mutableSetOf<String>()

        // Where the task is right now (App, site...); given by the capability side from the result of each call
        private var place: Place? = null
        private var stuck = StuckState()
        private var lastProgressVersion = guards.progressVersion
        private fun stuckAdvice(verdicts: List<GuardVerdict>, typed: String?): String? {
            val version = guards.progressVersion
            val (next, advice) = StuckAdvice.next(stuck, StuckInput(verdicts, typed, place?.name, version != lastProgressVersion))
            lastProgressVersion = version
            stuck = next
            return advice
        }
        private val track = StepTrack()
        private val eachLoop = EachLoopDetector()
        private val progress = TaskProgressTracker(::now, ::emit)
        private var firstToolStep: Int? = null
        private val newData = NewDataTracker()
        private var intent: IntentGate.Intent? = null
        private var intentAssessed = false
        // Judged only once per run; null when it cannot be judged (call failed, reply not one of the three words), and the main model's own decision is followed
        private suspend fun assessIntent(): IntentGate.Intent? {
            intentAssessed = true
            // Only a screen sent, nothing said: there are no words to judge, so it goes to the main model under the rules for guessing intent from the screen
            // When the front desk dispatched a task and the user only replied "可以" (OK) or "开始" (start): these words alone cannot tell that something is to be done, so the purpose the front desk noted is given to the check as well
            val judged = deskNote?.takeIf { it.isNotBlank() }
                ?.let { "$task\n\n(The request as Mika noted it before this task started, in Mika's words, not the user's: ${it.takeWhole(600)})" } ?: task
            val result = if (opening.screen != null && opening.screen.words.isEmpty()) null else intentGate?.assess(judged, opening.priorTurns)
            emit(RunEvent.State(now(), "intent_gate", result?.name ?: "unavailable"))
            return result
        }
        private fun acceptProgress(parsed: CompletionPlanBlock.Extracted, step: Int) = progress.acceptParsed(parsed, step)

        suspend fun run(): TaskState {
            replayOpening()
            openingMark("replay")
            for (step in 1..maxSteps) {
                val end = runStep(step)
                if (end != null) return end
            }
            appendSteers(history, inbox)
            offer.refresh()
            return finalTurn(task, history, offer.current, maxSteps + 1, labels, place, recorder, facts(), inbox, progress)
        }

        private suspend fun replayOpening() {
            // Before the first model call: if there is a suitable route, follow it first without calling the model; when finished or on a mismatch, hand back to the model
            // Routes only record and only replay approaches on the phone: tasks that explicitly ask for the web are not replayed
            if (flags.replay && replay != null && !task.trimStart().startsWith(WEB_CHANNEL_PREFIX)) {
                val reviewRoute = provenance.origin == RunOrigin.Ui && intentGate != null && routeMatcher?.candidates(task)?.isNotEmpty() == true
                if (reviewRoute) intent = assessIntent()
                if (!reviewRoute || intent == IntentGate.Intent.Read || intent == IntentGate.Intent.Act) {
                    replay.run(task, history, executor, ctx, track)?.let { place = it; acted = true; handsOn = true }
                }
            }
        }

        private suspend fun runStep(step: Int): TaskState? {
            appendSteers(history, inbox)
            if (maxSteps != Int.MAX_VALUE) TurnPolicy.beforeStep(TurnSnapshot(step, maxSteps))?.let { history += ctx.notice(it.source, it.text) }
            appendRuntimeState(history, place, labels, step, progress.pending(step, afterFirstTool = firstToolStep == step - 1))
            _state.value = TaskState.Running(step, note, progress = progress.state(step))
            offer.refresh()
            var asked = now()
            // The opening time is recorded before waiting for the user to hand back control: time under manual takeover does not count toward the opening
            reportOpening()
            tools.manualControl?.awaitAutomatic()
            val controlVersion = tools.manualControl?.version
            val routed = try {
                routedOrRedirect(inbox, history, offer.current, track, step, { asked = it }, previewFor(step))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return StopRules.modelFailed(e)
            }
            if (routed == null) {
                keepInterrupted(history, inbox, step)
                return null
            }
            tools.manualControl?.awaitAutomatic()
            if (controlVersion != tools.manualControl?.version) {
                history += ctx.notice("manual_control", "The screen changed. Read the current screen and reconsider the next step; the earlier proposed action was not executed.")
                return null
            }
            var (reply, used) = routed
            val proposed = reply.parts.firstActionCall()
            if (provenance.origin == RunOrigin.Ui && intentGate != null && proposed != null &&
                tools.verb(proposed.name).let { it !in DISCUSSION_LOOKUP_VERBS && it !in MEMORY_WRITE_VERBS && it !in MINIAPP_DATA_VERBS }) {
                if (!intentAssessed) intent = assessIntent()
                if (intent == IntentGate.Intent.Discuss) {
                    // The proposed call has not been written into history and has not been executed. This reply already contains words: drop the call and use those words as the direct answer, without asking the model again
                    val said = reply.parts.filter { it !is Part.ToolCall }
                    if (said.any { it is Part.Text && it.text.isNotBlank() }) reply = reply.copy(parts = said, stopReason = StopReason.EndTurn)
                    else {
                        // Only calls and not a single word said: only when there is no usable text, ask again once, giving only the chance of a direct answer.
                        // The answer must not claim it was done or is being done either: the user would think it was recorded or sent when in fact nothing happened
                        val discussion = history + ctx.notice("conversation_intent", Feedback["conversation_intent"])
                        // The direct answer counts its latency separately; the first request and the intent check still count in repliedAtMs.
                        asked = now()
                        val direct = try { caller.askRouted(discussion, emptyList(), step, onText = previewFor(step)) }
                        catch (e: CancellationException) { throw e }
                        catch (e: Exception) { return StopRules.modelFailed(e) }
                        reply = direct.first
                        used = direct.second
                    }
                }
            }
            val rawText = reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }.trim()
            val parsed = CompletionPlanBlock.extract(rawText)
            parsed.stage?.let { stages?.reported(it) }
            acceptProgress(parsed, step)
            val text = parsed.text
            val cleanParts = cleanReplyParts(reply.parts, text)
            history += Message(Role.Assistant, cleanParts, Author.Mika).also { caller.noteReply(it, used, reply.usage) }
            val calls = ReplyCalls(reply.parts) { acceptProgress(it, step) }
            note = text.ifEmpty { calls.action?.name ?: note }
            val tool = calls.action?.name
            val reason = calls.action?.let { tools.callReason(it.name, parseArgs(it.argsJson)) }
            val retryWaitMs = caller.lastRetryWaitMs
            val repliedAtMs = now()
            val latencyMs = repliedAtMs - asked - retryWaitMs
            // Text written along with calls is a progress note; the live line in the UI uses it first
            val narration = text.takeIf { !calls.isEmpty && it.isNotEmpty() }
            _state.value = TaskState.Running(step, note, tool, progress = progress.state(step), reason = reason, narration = narration,
                preview = text.takeIf { streamReplies && calls.isEmpty && it.isNotEmpty() })
            // A reply with calls is recorded after execution: need to see whether the port reported a password field
            fun recordReply(argsJson: String?) = emit(RunEvent.ModelReply(
                now(), step, RunEvent.clip(Redactor.text(text)), tool, argsJson,
                reply.usage?.inputTokens, reply.usage?.outputTokens, reply.usage?.cachedInputTokens, latencyMs,
                if (caller.recordRoles) used.name else null, if (caller.recordRoles) caller.roleOf(used) else null, retryWaitMs = retryWaitMs,
                group = caller.groupOf(used),
                repliedAtMs = repliedAtMs,
            ))

            val first = calls.action
            // A call in a reply cut off by the output limit may have only half its arguments written: do not execute it, return a truncation error so the model redoes it; three times in a row ends the task
            if (first != null && reply.stopReason == StopReason.MaxTokens) {
                recordReply(null)
                emit(RunEvent.State(now(), ReplyCalls.TRUNCATED_CALL, first.name))
                history += calls.truncated()
                if (++truncatedCallTurns >= 3) return StopRules.noAnswer()
                return null
            }
            truncatedCallTurns = 0
            return if (first == null) {
                handleAnswer(step, calls, text, reply.stopReason, ::recordReply)
            } else {
                handleTool(step, calls, first, reason, narration, ::recordReply)
            }
        }

        /** A reply without calls: progress note, final answer, and the checks before handing it over. */
        private suspend fun handleAnswer(
            step: Int,
            calls: ReplyCalls,
            text: String,
            stopReason: StopReason,
            recordReply: (String?) -> Unit,
        ): TaskState? {
            if (!calls.isEmpty) {
                recordReply(null)
                history += calls.results()
                if (++progressOnlyTurns >= 3) return StopRules.noAnswer()
                return null
            }
            track.after(null, ok = false, guard = false, changed = null, recovery = false, app = null)
            recordReply(null)
            // When the model gives a final answer, first take in any user steer in flight, then decide whether to hand over the answer.
            if (keepFinished(history, inbox)) return null
            // An empty reply or a half sentence cut off by the output limit is not an answer: remind once, and end if it happens again
            if (text.isEmpty() || stopReason == StopReason.MaxTokens) {
                val n = TurnPolicy.afterEmpty(emptyNudged, truncated = text.isNotEmpty()) ?: return StopRules.noAnswer()
                emptyNudged = true
                history += ctx.notice(n.source, n.text)
                return null
            }
            emptyNudged = false
            // The tool call leaked verbatim as text (the server did not parse it into a call): not an answer. Send it back once to call again through the tool interface;
            // if it leaks again right after, end, without handing the raw markup to the user
            val leaked = LeakedToolCall.find(text, allToolNames)
            if (leaked != null) {
                if (leakNudged) return StopRules.toolCallAsText()
                leakNudged = true
                emit(RunEvent.State(now(), "tool_call_as_text", RunEvent.clip(leaked)))
                TurnPolicy.leakedToolCall(leaked).let { history += ctx.notice(it.source, it.text) }
                return null
            }
            // The user just approved or answered something, but nothing was done afterwards: first remind once to act on it or explain why not; check as usual after that
            val owed = owedFollowUp(answered).takeIf { !followUpNudged }
            if (owed != null) {
                followUpNudged = true
                TurnPolicy.followUp(owed).let { history += ctx.notice(it.source, it.text) }
                return null
            }
            val before = beforeAccept(text)
            if (before is BeforeAccept.Continue) {
                history += ctx.notice(Feedback["before_accept_source"], before.note)
                return null
            }
            val currentFacts = facts()
            if (!reviewFinalAnswer && currentFacts.unreadChange && !resultReadNudged) {
                resultReadNudged = true
                history += ctx.notice("operation_result", "The result of the last action has not been read yet. Look at the current screen first to confirm the actual state, then answer; if it cannot be read, say so plainly.")
                return null
            }
            // The body of the answer is not in the language of the user's latest message: send it back once to rewrite the whole thing; if it is still wrong after the rewrite, hand it over anyway
            if (!languageNudged) {
                val mismatch = ReplyLanguage.mismatch(latestWords, text)
                if (mismatch != null) {
                    languageNudged = true
                    TurnPolicy.language(mismatch).let { history += ctx.notice(it.source, it.text) }
                    return null
                }
            }
            // A reply without calls is the final answer; the product path only sorts out the sources.
            val result = conclude(task, text, step, currentFacts, history)
            if (result != null) {
                // There is still a steer before handing over (arrived during the check or source sorting): do not finish, continue with it; if none, close the inbox, and later messages are the next thing
                if (inbox?.closeUnlessSteered() == false) { keepFinished(history, inbox); return null }
                return result
            }
            return null
        }

        /** A reply with calls: batch steps, the confirmation gate, single-step execution and the finish decision after execution. */
        private suspend fun handleTool(
            step: Int,
            calls: ReplyCalls,
            first: Part.ToolCall,
            reason: String?,
            narration: String?,
            recordReply: (String?) -> Unit,
        ): TaskState? {
            emptyNudged = false
            leakNudged = false
            progressOnlyTurns = 0
            acted = true
            if (tools.verb(first.name) !in DISCUSSION_LOOKUP_VERBS) handsOn = true
            if (firstToolStep == null) firstToolStep = step
            // Something else was done after the answer: that answer has been followed up
            answered = null

            if (stages != null && tools.verb(first.name) !in setOf(Verb.AskUser, Verb.RequestConfirmation, Verb.HandToUser)) {
                stages.planIfNeeded(latestWords, intentJudge ?: model)
            }
            trace?.toolStarted(step, first.name, first.id, now())
            val args = parseArgs(first.argsJson)

            // The step the user just approved must be done on its own: steps in a batch carry no approval, so mixed in it would be blocked by the gate, and the approval might be used up or voided by another step
            if (((flags.batchSteps && first.name == DO_STEPS_TOOL) || tools.composite(first.name)) && confirmations?.hasGrant == true) {
                val content = fail("approved_step_first", APPROVED_STEP_FIRST).content
                history += calls.results(Part.ToolResult(first.id, content.toString(), isError = true))
                recordReply(if (first.name == DO_STEPS_TOOL) BatchRunner.redactArgs(first.argsJson) else Redactor.args(tools.verb(first.name), first.argsJson, secretField = true))
                recorder.result(step, first.name, tools.verb(first.name), content, JsonObject(emptyMap()), null, null, 0, "model", first.id)
                track.after(tools.verb(first.name), ok = false, guard = false, changed = null, recovery = false, app = null)
                return null
            }
            if (flags.batchSteps && first.name == DO_STEPS_TOOL) {
                val end = batch(first, calls, history, offer.current, guards, executor, track, eachLoop, step, note, first.name, reason, narration, recordReply = recordReply,
                    app = { place = it }, steerWaiting = { inbox?.hasSteers() == true },
                    noteVerdicts = { s, sub, v ->
                        // Counts stuck reminders and repeated input of the same text just like a single step
                        val typed = StuckAdvice.typedText(tools.verb(s.tool), parseArgs(s.argsJson), sub?.content)
                        stuckAdvice(v, typed)
                    })
                if (end != null) return end
                if (progress.plan.complete) return finalTurn(task, history, offer.current, step + 1, labels, place, recorder, facts(), inbox, progress, Closeout.Completed)
                return null
            }

            val verb = tools.verb(first.name)
            val offScreen = tools.offScreen(first.name)
            val running = TaskState.Running(step, note, first.name, progress = progress.state(step), reason = reason, narration = narration)
            gateState = running
            var advice: String? = null
            var waitsForUser = false
            val action = executor.run(first, Origin.Model(step), object : FollowUp {
                override suspend fun resolve(exec: ToolExecution): ToolExecution? {
                    var e = exec
                    (e.outcome as? Outcome.Confirm)?.let { e = user.confirm(it, step, running) }
                    // Ones that wait for the user (follow-up question, takeover): record this reply before waiting, so it stays in the run record even if the task is cancelled while waiting
                    waitsForUser = e.outcome is Outcome.Input || e.outcome is Outcome.Takeover
                    if (waitsForUser) recordReply(Redactor.args(tools.verb(first.name), first.argsJson, secretField = true))
                    // The answer to the follow-up question (or the timeout) is the tool result of this call; call and result are paired
                    (e.outcome as? Outcome.Input)?.let { o ->
                        e = user.input(o, running)
                        if (e.content["ok"] == JsonPrimitive(true)) answered = o.prompt
                    }
                    // Wait until handed back; the hand-back outcome is the tool result of this call; cancelling ends the task here
                    (e.outcome as? Outcome.Takeover)?.let { e = user.takeover(it, running) ?: return null }
                    return e
                }

                override suspend fun present(exec: ToolExecution, verdicts: List<GuardVerdict>): Presented {
                    val e = exec
                    val a = stuckAdvice(verdicts, StuckAdvice.typedText(verb, args, e.content))
                    advice = a
                    val content = if (verdicts.isEmpty() && advice == null) e.content
                    else JsonObject(e.content +
                        (if (verdicts.isEmpty()) emptyMap() else mapOf("guard" to JsonArray(verdicts.map { it.toJson() }))) +
                        (advice?.let { mapOf("advice" to JsonPrimitive(it)) } ?: emptyMap()))
                    val isError = (e.content["ok"] as? JsonPrimitive)?.booleanOrNull == false
                    history += calls.results(Part.ToolResult(first.id, ScreenElementTable.text(content, flags.tablesAtBirth && !isError), isError, e.observations.map { it.tag }))
                    // Record the raw text only when the port explicitly says "not a password field"
                    val secret = (e.content["secret"] as? JsonPrimitive)?.booleanOrNull != false
                    if (!waitsForUser) recordReply(Redactor.args(tools.verb(first.name), first.argsJson, secret))
                    return Presented(e, content)
                }

                override fun refused(content: JsonObject) {
                    history += calls.results(Part.ToolResult(first.id, content.toString(), isError = true))
                    recordReply(Redactor.args(tools.verb(first.name), first.argsJson, secretField = true))
                }

                // An off-screen step that must be asked about (a root command that changes something): asked right then with the same confirmation card as payments; the declaration is the step itself
                override suspend fun approve(request: ConfirmationRequest, taskWide: Boolean): ToolExecution =
                    user.confirm(Outcome.Confirm(request, request.app, taskWide), step, running)
            })
            val ran = when (action) {
                is ActionOutcome.Cancelled -> return TaskState.Cancelled
                is ActionOutcome.Refused -> {
                    guards.stop?.let {
                        recordReply(Redactor.args(tools.verb(first.name), first.argsJson, secretField = true))
                        return StopRules.guard(it)
                    }
                    // The app access denial has already been handed to the model by the execution entry point as a tool result: do not end the task; let the model change route or explain to the user
                    if (AppAccessDenied.isAppAccessCode(action.code) || action.code == com.wangzan101.mika.core.run.ManualControl.CHANGED) {
                        track.after(tools.verb(first.name), ok = false, guard = false, changed = null, recovery = false, app = null)
                        return null
                    }
                    // A single model step can only be stopped by a guard, blocked by the confirmation gate, or not done because it acts on Mika itself; any other refusal means the execution entry point and this code disagree
                    check(action.hit != null || action.code == Refusals.OWN_APP) { "unexpected refusal ${action.code} for ${first.name}" }
                    // Blocked by the confirmation gate: not counted toward the failure circuit breaker; handed to the model for the confirmation flow
                    track.after(tools.verb(first.name), ok = false, guard = action.before.isNotEmpty(), changed = null, recovery = false, app = null)
                    return null
                }
                is ActionOutcome.Ran -> action
            }
            val exec = ran.exec
            val noNewData = newData.after(verb, exec)
            if (noNewData) emit(RunEvent.State(now(), "no_new_data", NewDataTracker.LIMIT.toString()))
            if (verb == Verb.HandToUser && (args["reason"] as? JsonPrimitive)?.contentOrNull == PAYMENT) paymentHandedOver = true
            val isError = (exec.content["ok"] as? JsonPrimitive)?.booleanOrNull == false
            noteResultEvents(verb, exec.content)
            exec.place?.let { place = it }
            track.after(tools.verb(first.name), !isError, ran.verdicts.isNotEmpty() || advice != null, exec.changed, false, exec.place?.name)
            if (eachLoop.feed(verb, !isError)) {
                history += ctx.notice(EACH_LOOP_SOURCE, Feedback.format("loop.repeating_items", "count" to EachLoopDetector.REPEATS))
                track.markRecovery()
            }
            val picture = ran.picture
            val shotId = ran.shotId
            if (picture != null && shotId != null) {
                record { sink.media(shotId, picture) }
                media.getOrPut(step) { mutableListOf() } += shotId
                emit(RunEvent.Media(now(), shotId, step, RunEvent.placeLabel(place)))
            }

            val questionEnd = verb == Verb.EndNotDone && exec.outcome is Outcome.Failure && changeWentThrough && !endQuestioned
            if (verb != Verb.EndNotDone) {
                if (isError) changeWentThrough = false
                else if (exec.committed) changeWentThrough = true
            }
            val stopNow = guards.stop ?: executor.offScreenStop
            val end = StopRules.afterAction(exec.outcome, stopNow)
            if (end != null) {
                if (stopNow == null && questionEnd) {
                    endQuestioned = true
                    emit(RunEvent.State(now(), "end_not_done_questioned", first.name))
                    history += ctx.notice(END_QUESTION_SOURCE, Feedback["loop.end_not_done_after_change"])
                    return null
                }
                // The model itself says it can't be done (end_not_done) right when the user added something: do not finish, continue with those words; a guard stop still ends it
                if (stopNow == null && exec.outcome is Outcome.Failure && inbox?.closeUnlessSteered() == false) {
                    appendSteers(history, inbox)
                    return null
                }
                return end
            }

            if (exec.images.isNotEmpty()) {
                // An image file that was read is not a screen frame, so it carries no screenshotId
                history += Message(Role.User, listOf(Part.Text(NoticePolicy.imageNote(verb, offScreen))) +
                    exec.images.mapIndexed { i, img -> tools.modelImage(img, if (offScreen) null else exec.imageIds.getOrNull(i)) }, Author.Mika)
            }
            for (lookup in NoticePolicy.knowledgeAfter(verb, exec.place, !isError)) when (lookup) {
                is KnowledgeLookup.App -> injectKnowledge(history, knowledge?.byPackage(lookup.pkg), lookup.pkg)
                // The same knowledge is not injected twice
                is KnowledgeLookup.Site -> if (visitedSites.add(lookup.host)) injectKnowledge(history, knowledge?.byDomain(lookup.host), null)
            }
            if (progress.plan.complete) return finalTurn(task, history, offer.current, step + 1, labels, place, recorder, facts(), inbox, progress, Closeout.Completed)
            if (noNewData) return finalTurn(task, history, offer.current, step + 1, labels, place, recorder, facts(), inbox, progress, Closeout.NoNewData)
            return null
        }
    }

    companion object {
        const val STEER_MARKER = "<user_interjection>"
        /** Source name of the reminder given when end_not_done is called after a change went through (see handleTool). */
        const val END_QUESTION_SOURCE = "end_not_done"
        const val DEFAULT_MAX_STEPS = 60
        /** Run event name for the durations (ms) of each part of the opening, see [reportOpening]. */
        const val OPENING_STATE = "opening_ms"
        /** App candidates given to the model at the start (package names, comma-separated), see [AppCandidates]. */
        const val APP_CANDIDATES_STATE = "app_candidates"
        /** Normal tasks have no fixed step cutoff; an explicit step budget is used only for evaluation and for subtasks with a set limit. */
        const val UNLIMITED_STEPS = Int.MAX_VALUE
        /** The note for this step shown in the UI during the check. */
        const val VERIFYING_NOTE = VerifyTexts.CHECKING
        val APPROVED_STEP_FIRST: String get() = Feedback["approved_step_first"]
        /** The parts of the answer still unmatched after being sent back once; the outcome note starts like this (the UI additionally marks them one by one via [TaskState.Succeeded.unconfirmed]). */
        const val UNCONFIRMED_NOTE = VerifyTexts.UNCONFIRMED
        /** The reason when hand_to_user hands payment to the user; payment is irreversible, so the answer needs a separate check. */
        internal const val PAYMENT = "payment"
        /** Source label of the repeated reminder about working item by item. */
        internal const val EACH_LOOP_SOURCE = "each loop"
        const val DEFAULT_INPUT_TIMEOUT_MS = 15 * 60_000L
        /** The reminder in the tool result after a takeover is handed back (UI tests recognize it). */
        val HANDBACK_NOTE: String get() = UserExchange.HANDBACK_NOTE

        /** The user tapped "I did it myself". */
        val USER_FINISHED_NOTE: String get() = Feedback["user_finished_note"]
    }

    internal fun now() = clock()

    // Timestamps of each part of the opening: recorded once as opening_ms (milliseconds per part) before the first model call, then cleared
    internal var openingMarks = mutableListOf<Pair<String, Long>>()
    internal fun openingMark(name: String) { if (openingMarks.isNotEmpty()) openingMarks += name to now() }
    internal fun reportOpening() {
        if (openingMarks.size < 2) return
        openingMark("ask")
        val detail = openingMarks.zipWithNext { (_, a), (name, b) -> "$name=${b - a}" }.joinToString(",")
        openingMarks = mutableListOf()
        emit(RunEvent.State(now(), OPENING_STATE, detail))
    }

    internal fun detail(s: String) = RunEvent.clip(Redactor.text(s))

    internal inline fun record(block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // A failed record does not affect the task
        }
    }

    internal fun emit(e: RunEvent) = record { sink.event(e) }

    internal fun ended(end: TaskState?): RunEvent.TaskEnded = when (end) {
        // Checked but could not be verified (including those marked unconfirmed): recorded as unverified, the same term as in evaluation and the conversation record
        is TaskState.Succeeded -> RunEvent.TaskEnded(now(), if (end.doubtful) "unverified" else "succeeded", Redactor.text(end.answer))
        is TaskState.Failed -> RunEvent.TaskEnded(now(), "failed", Redactor.text(end.reason), end.kind.name.lowercase())
        TaskState.Cancelled -> RunEvent.TaskEnded(now(), "cancelled", FailureTexts.text(FailureCode.Cancelled))
        else -> RunEvent.TaskEnded(now(), "error", FailureTexts.text(FailureCode.Aborted))
    }

    internal fun waitingEvent(s: TaskState): RunEvent.State = when (s) {
        is TaskState.Held -> RunEvent.State(now(), s.reason.code, detail(s.reason.why))
        else -> RunEvent.State(now(), s::class.simpleName.orEmpty(), "")
    }
}

/** The phrase a user uses to explicitly ask for the web (also prepended to the goal when evaluation forces the web channel). */
private const val WEB_CHANNEL_PREFIX = "用网页"
