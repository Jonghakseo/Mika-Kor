// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.tool

import com.wangzan101.mika.core.learn.knowledge.Link
import com.wangzan101.mika.core.miniapp.PageValues
import com.wangzan101.mika.core.learn.knowledge.KnowledgeEntry
import com.wangzan101.mika.core.screen.observation.CORE_SOURCE
import com.wangzan101.mika.core.screen.observation.ObsKind
import com.wangzan101.mika.core.screen.observation.Observation
import com.wangzan101.mika.core.learn.knowledge.GuideCatalog
import com.wangzan101.mika.core.learn.memory.Change
import com.wangzan101.mika.core.learn.memory.UserUtterances
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.ToolSpec
import com.wangzan101.mika.core.prompt.Feedback
import com.wangzan101.mika.core.safety.gate.GateTarget
import com.wangzan101.mika.core.run.SKIPPED_FOR_NEW_MESSAGE
import com.wangzan101.mika.core.run.waitOrSteer
import com.wangzan101.mika.core.safety.verify.Evidence
import com.wangzan101.mika.core.screen.vision.ImageOps
import com.wangzan101.mika.core.screen.vision.ModelImage
import com.wangzan101.mika.core.screen.vision.VisionService
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import com.wangzan101.mika.core.screen.visual.Shots
import com.wangzan101.mika.core.capability.Capability
import com.wangzan101.mika.core.capability.Paced
import com.wangzan101.mika.core.capability.PromptEnv
import com.wangzan101.mika.core.capability.PromptSections
import com.wangzan101.mika.core.safety.guard.OffScreenGuard

/**
 * Entry point for tool calls: parses arguments, finds the tool by name in [ToolRegistry] and runs it, then does the wrap-up shared by all tools
 * (attach the screen after an action, clear points obtained from vision, action list, verification material). Concrete tools live in their capabilities; this class doesn't know them.
 * Built by the assembly layer from this task's capabilities: [tools] is every tool (in the order sent to the model), [sections] are the groups of system prompt sections (in concatenation order).
 *
 * UI state of capabilities with a UI (phone, web) is not kept here: the assembly layer provides a [SurfaceLayer], and the dispatcher does UI work only through it, before and after each call.
 * Before each call it notes which screen is being operated ([aim]) from the screen the tool belongs to; a ref from the wrong screen is not passed to the port, and the result says which set of tools to use.
 */
class ToolDispatcher internal constructor(
    private val capabilities: List<Capability>,
    tools: List<AgentTool>,
    private val sections: List<PromptSections>,
    config: ToolConfig,
    /** The layer shared by capabilities with a UI; built from this task's tool context (UI state goes into the context, and the capabilities' tools take it from there). */
    surfaceLayer: (ToolContext) -> SurfaceLayer,
    /** How tool names from before a rename are recognized (see [LegacyNames]). */
    formerPrefix: Map<String, String> = emptyMap(),
    renamed: Map<String, String> = emptyMap(),
    /** Old names that were removed without a replacement tool → what to do now (see [LegacyNames]). */
    retired: Map<String, String> = emptyMap(),
    /** Old names that were renamed outright → the current name (see [LegacyNames]). */
    moved: Map<String, List<String>> = emptyMap(),
    /** Capabilities whose availability external choices can change; only these tools are rechecked for the catalog and before execution. */
    dynamicCapabilities: Set<String> = emptySet(),
) {
    private val evidenceLog = EvidenceLog()
    private val shots = Shots()
    internal val ctx = ToolContext(
        config, evidenceLog, ToolIndex(tools), capabilities.firstNotNullOfOrNull { it.scripts }, shots,
    )
    /** The layer shared by capabilities with a UI (phone, web); all UI work goes through it. */
    private val surfaces = surfaceLayer(ctx)

    init {
        capabilities.forEach { it.onTaskStart(ctx) }
    }

    /** Groups opened only when used: one per folded capability, plus one for the general tools shared by capabilities with a screen ([ToolGroups.SCREENS]; when no screen is folded they are always there). */
    private val folding: List<String> = capabilities.filter { it.folds }.map { it.id }
    private val screenGroups: Set<String> = capabilities.filter { it.folds && it.family != null }.map { it.id }.toSet()

    private fun groupOf(t: AgentTool): String? = when {
        t.capability in folding -> t.capability
        t.withScreens && screenGroups.isNotEmpty() -> ToolGroups.SCREENS
        else -> null
    }

    private val registry = ToolRegistry(ctx, tools, ::groupOf, dynamicCapabilities)

    /** Capability groups opened in this task (in the order they were opened). */
    private val opened = linkedSetOf<String>()
    /** Capability groups this task really used (called a tool in the group; an entry tool that works on its own doesn't count): the next turn opens these in advance at the start. */
    private val usedGroups = linkedSetOf<String>()

    /** Groups for which this task offers tools but not a single entry tool (running commands is not offered in a read-only task): not folded, open from the start, so the whole group is not hidden. */
    private val entryless: Set<String> by lazy { folding.filter { registry.members(it).isNotEmpty() && !registry.hasEntry(it) }.toSet() }

    /** Capability groups that are open (excluding [ToolGroups.SCREENS]). */
    val expanded: Set<String> get() = entryless + opened

    /** Capability groups this task really used. */
    val used: Set<String> get() = usedGroups.toSet()

    /** Opens [group] (only if this task offers its tools); returns true when newly opened. */
    fun expand(group: String): Boolean = group in folding && group !in entryless && registry.members(group).isNotEmpty() && opened.add(group)

    /**
     * Opens groups in advance at the start: groups used in the previous turn ([previous]), and those a capability judges from this request to be needed for sure (the sandbox when files from the workspace come along, see [Capability.preload]).
     * Returns the groups opened.
     */
    fun preload(task: String, previous: Collection<String>): List<String> {
        val words = PageValues.plain(task)
        return capabilities.filter { it.folds && (it.id in previous || it.preload(words)) }.map { it.id }.filter(::expand)
    }

    /** The user's request with each capability's notes removed (see [Capability.userWords]); what they typed this time also has quotes and attachment lines removed, see [com.wangzan101.mika.core.agent.UserWords.typed]. */
    fun userWords(text: String): String = capabilities.fold(text) { t, c -> c.userWords(t) }

    private fun openSet(): Set<String> = expanded.let { e -> if (e.any { it in screenGroups }) e + ToolGroups.SCREENS else e }

    /**
     * Tools sent to the model at this moment: those always there, open groups (full text), and only entry tools (short descriptions) for folded groups, in a fixed order (see [ToolGroups]).
     * [screenExtra] are definitions the loop adds itself that appear together with the groups that have a screen (multi-step batch). With [all], every group counts as open.
     */
    fun offeredNow(screenExtra: List<ToolSpec> = emptyList(), all: Boolean = false): List<ToolSpec> =
        registry.layered(if (all) folding.toSet() + ToolGroups.SCREENS else openSet(), if (screenGroups.isEmpty()) emptyMap() else mapOf(ToolGroups.SCREENS to screenExtra)).let {
            if (screenGroups.isEmpty()) it + screenExtra else it
        }

    /** Tool names from before a rename → current names; used when reading old personal skills and how-tos, and to point to the new name when an old name is called. */
    val legacy = LegacyNames(ctx.tools, formerPrefix, renamed, retired, moved)

    /** Vision model; when empty (no model in settings can view images), vision tools are not provided. */
    val vision: VisionService? get() = ctx.config.vision
    /** The main model can see images itself. */
    val seesImages: Boolean get() = ctx.config.visionEnabled
    /** After a successful write action, wait for the UI to settle, read the screen again and put the diff against the previous screen into the result's screen field. */
    val inlineScreen: Boolean get() = ctx.config.inlineScreen
    /** What the user said this time; quotes in memory_save / memory_edit are checked against it; AgentLoop adds to it. */
    val utterances: UserUtterances? get() = ctx.config.utterances
    private val imageOps: ImageOps? get() = ctx.config.imageOps

    /** Used by the loop to build the "available channels" line (whether a skill has a web how-to). */
    internal val skillCatalog: GuideCatalog? get() = ctx.config.skills
    /** ID of the capability with a UI used most recently; the first one (phone) when the task starts. */
    val surface: String get() = surfaces.current

    /** The version of the current place as written in the run state (mobile or desktop version of a web page); null when there is none or it can't be read. */
    suspend fun placeMode(): String? = surfaces.mode()

    /** This task offers the tool that runs skill scripts (the notes on reference material are written according to this). */
    fun scriptsOffered(): Boolean = ctx.scripts?.offered() == true

    /**
     * Sections of the system prompt for each capability and the core, decided from the same tool list [specs] sent to the model; a folded capability group gets its own sections only once opened.
     * With [all], every group counts as open (the prompt version is computed as if everything were there).
     */
    fun promptSections(specs: List<ToolSpec>, all: Boolean = false): List<String> {
        val offered = specs.map { it.name }.toSet()
        val screens = capabilities.filter { it.family != null }.count { c -> offered.any { n -> ctx.tools[n]?.capability == c.id } }
        val open = if (all) null else capabilities.filter { !it.folds || it.id in expanded }.map { it.id }.toSet()
        val openScreens = capabilities.filter { it.family != null && (open == null || it.id in open) }
            .count { c -> offered.any { n -> ctx.tools[n]?.capability == c.id } }
        val env = PromptEnv(offered, inlineScreen, screens, open, openScreens)
        return sections.flatMap { it.sections(env) }
    }

    /** Guard for tools that don't touch the screen (one per task); null when there is none. */
    fun offScreenGuard(): OffScreenGuard? = capabilities.firstNotNullOfOrNull { it.guard() }

    fun definitions(): List<ToolSpec> = registry.definitions()

    /** Changes the screen or page state (must pass the lock-screen/pause checkpoint): follows from the risk the tool declares. */
    fun writesScreen(name: String): Boolean = registry.declared(name)?.writesScreen == true

    /** Tools that don't touch the screen (the sandbox kind): not covered by the screen guard, handled by their own guards; images in their results are files. */
    fun offScreen(name: String): Boolean = registry.declared(name)?.offScreen == true

    /** The intent the model wrote for this call (the added reason parameter); null when the tool has its own field called reason, or when it was not written or is empty. */
    fun callReason(name: String, args: JsonObject): String? {
        if (registry.declared(name)?.def?.ownReason == true) return null
        return (args["reason"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.ifEmpty { null }
    }

    /** Looks up a tool's declaration by name (action, whether it can be batched, how the UI describes it...). */
    val index: ToolIndex get() = ctx.tools

    /** Names of tools that can go into do_steps, in the order listed in the definition. */
    fun batchable(): List<String> = registry.batchable()

    /** The action this tool performs; null for an unknown name. */
    fun verb(name: String?): Verb? = ctx.tools.verb(name)

    /** Which screen this tool acts on (capability ID of a screen tool); null when it is not a screen tool. */
    fun surfaceOf(name: String): String? = surfaces.surfaceOf(registry.declared(name))

    /** Doesn't touch the UI itself; the actions inside come back one by one through the execution entry point (page scripts). */
    fun composite(name: String): Boolean = registry.declared(name)?.composite == true

    /** See [AgentTool.boundedInside]. */
    fun boundedInside(name: String): Boolean = registry.declared(name)?.boundedInside == true

    /** What the irreversibility judgment looks at as this tool's target; only tools declared as External have one. */
    fun gateTarget(name: String): GateTarget? = registry.declared(name)?.takeIf { it.risk == Risk.External }?.gateTarget

    /** After each trim and compaction of history, the loop tells the dispatcher which reads the model can still see (by ID); when the base of a diff is not among them, the full content is sent. */
    fun setVisibleObservations(readIds: Set<String>) = surfaces.setVisible(readIds)

    /**
     * A call starts: note which screen it operates (a screen tool uses its own screen, a general tool with a surface parameter follows the parameter; the rest keep the current one)
     * until the matching [release]. The execution entry point enters once before its checks and once more at dispatch.
     */
    fun aim(name: String, args: JsonObject) {
        surfaces.enter(registry.declared(name)?.aimAt(args))
    }

    /** That call ended; only if it succeeded does its screen count as the most recently operated one (a failed call does not change the default). */
    fun release(succeeded: Boolean) = surfaces.leave(succeeded)

    /**
     * A tool of this screen used with a ref from another screen: not passed to the port; the result is wrong_surface, saying which screen the ref belongs to and which tool to use.
     * Null when it can't tell which screen the ref belongs to (expired too long ago, misspelled); then it goes to the tool as usual (handled as expired).
     */
    fun misaimed(name: String, args: JsonObject): ToolExecution? = registry.declared(name)?.let { surfaces.misaimed(it, args, ctx.tools) }

    /** Read-only calls (reading the screen, reporting failure and the like): any tool declared to change the screen, page or sandbox is refused; those can only go through the execution entry point. */
    suspend fun executeRead(call: Part.ToolCall, step: Int? = null): ToolExecution {
        val tool = registry.declared(call.name)
        if (tool != null && (!tool.readOnly || !tool.readOnly(parseArgs(call.argsJson)))) {
            return fail("not_a_read", Feedback.format("not_a_read", "tool" to call.name), recoverable = false)
        }
        return dispatch(call, step, null)
    }

    /**
     * [pass] can only be provided by the execution entry point (guards, gates, the irreversibility judgment and recording all live there).
     * [step]: the loop's turn number, matching "step N" in the folded summary; when not given, the number of calls executed is used.
     * [sub]: actions inside web_script go back to the loop through it (guards, gates and recording as usual); when not given, actions in the script are never done.
     */
    @Suppress("UNUSED_PARAMETER")
    suspend fun execute(call: Part.ToolCall, pass: ActionPass, step: Int? = null, sub: SubActions? = null): ToolExecution = dispatch(call, step, sub)

    private var executed = 0

    /** The host may provide run-level manual control; the core does not depend on the UI or on device input implementations. */
    var manualControl: com.wangzan101.mika.core.run.ManualControl? = null
    private val manualObserver = com.wangzan101.mika.core.run.ManualControl.Observer()

    private suspend fun dispatch(call: Part.ToolCall, step: Int?, sub: SubActions?): ToolExecution {
        return try { withScreenControl(call.name, successful = { it: ToolExecution -> it.content["ok"] != JsonPrimitive(false) }) {
            dispatchAutomatic(call, step, sub)
        } } catch (e: com.wangzan101.mika.core.run.ManualControl.Interrupted) {
            fail(com.wangzan101.mika.core.run.ManualControl.CHANGED, e.message.orEmpty(), recoverable = true)
        }
    }

    /** Locks only single screen operations; each sub-step of a composite script goes through this entry point on its own, and non-screen tools don't take touch control. */
    internal suspend fun <T> withScreenControl(name: String, successful: (T) -> Boolean, block: suspend () -> T): T {
        val control = manualControl ?: return block()
        if (offScreen(name) || composite(name)) return block()
        val verb = verb(name)
        val observation = verb in setOf(Verb.Observe, Verb.ListElements, Verb.Screenshot, Verb.ReadPage)
        // Body text of a background web page does not prove the current screen image has been seen; each dispatcher records its own observation generation.
        return control.automatic(observation, refresh = observation && verb != Verb.ReadPage,
            refreshed = successful, observer = manualObserver, block = block)
    }

    private suspend fun dispatchAutomatic(call: Part.ToolCall, step: Int?, sub: SubActions?): ToolExecution {
        surfaces.skip()
        val tool = registry[call.name] ?: return unknown(call.name, parseArgs(call.argsJson))
        // A tool in a folded group (the entry tool, or one the model called from memory without being shown it) runs as usual; its group opens there, the result says so, and from the next call the whole group is visible
        val group = groupOf(tool)
        if (group != null && group != ToolGroups.SCREENS && tool.entry != Entry.Alone) usedGroups += group
        val opening = when {
            group == null || tool.entry == Entry.Alone -> null
            group == ToolGroups.SCREENS -> surfaces.current.takeIf { it in screenGroups }
            else -> group
        }?.takeIf(::expand)
        val result = dispatchTool(tool, call, step, sub)
        val nextGroups = result.followUpTools.mapNotNull { verb ->
            ctx.tools.nameOf(verb)?.let { registry[it] }?.let(::groupOf)
        }.distinct().filter(::expand)
        val openings = listOfNotNull(opening) + nextGroups
        return if (openings.isEmpty()) result else result.with(content = JsonObject(result.content + (MORE_TOOLS to JsonPrimitive(openings.joinToString("\n") { opened ->
            Feedback.format("group_opened", "group" to opened,
                "examples" to registry.members(opened).filter { registry[it]?.entry == null }.take(4).joinToString())
        }))))
    }

    private suspend fun dispatchTool(tool: AgentTool, call: Part.ToolCall, step: Int?, sub: SubActions?): ToolExecution {
        val args = try {
            val el = if (call.argsJson.isBlank()) JsonObject(emptyMap()) else Json.parseToJsonElement(call.argsJson)
            Args(tool.def(ctx), el as? JsonObject ?: throw ArgError("arguments", "must be a JSON object"))
        } catch (e: ArgError) {
            return invalid(e)
        } catch (e: kotlinx.serialization.SerializationException) {
            return invalid(ArgError("arguments", "not valid JSON"))
        }
        shots.idAsSnapshot(args.o)?.let { return it }
        misaimed(call.name, args.o)?.let { return it }
        aim(call.name, args.o)
        var ok = false
        try {
            return run(tool, args, call, step, sub).also { ok = it.content["ok"] == JsonPrimitive(true) }
        } finally {
            release(ok)
        }
    }

    private suspend fun run(tool: AgentTool, args: Args, call: Part.ToolCall, step: Int?, sub: SubActions?): ToolExecution {
        executed++
        ctx.currentStep = step ?: executed
        evidenceLog.step = ctx.currentStep
        ctx.callId = call.id
        ctx.sub = sub
        // Actions inside page scripts also come through here: each records its own dwell, and the outer one still includes the inner ones
        val outerWait = ctx.pacedWaitMs
        val outerIdle = ctx.idleScrolls
        ctx.pacedWaitMs = 0
        ctx.idleScrolls = 0
        var mcpConnector: String? = null
        // UI preparation (the target the route needs, a look before an action that changes the UI) and wrap-up are all on the UI side
        val result = surfaces.around(tool, args.o, inlineScreen) { reportsEffect ->
            // Nested call (an action inside a page script): connectors the inner call went through belong to that inner call; the outer one restores its own
            val outerMcpConnector = ctx.mcpConnector
            ctx.mcpConnector = null
            ctx.reportsEffect = reportsEffect
            try {
                if (!tool.yieldsToSteer) tool.execute(args, ctx)
                else waitOrSteer { tool.execute(args, ctx) } ?: failCode(SKIPPED_FOR_NEW_MESSAGE)
            } catch (e: com.wangzan101.mika.core.device.access.AppAccessDenied) {
                throw e
            } catch (e: ArgError) {
                invalid(e)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail("operation_failed", Feedback.format("operation_failed", "tool" to tool.name, "error" to (e.message ?: e::class.simpleName)))
            } finally {
                ctx.reportsEffect = false
                mcpConnector = ctx.mcpConnector
                ctx.mcpConnector = outerMcpConnector
            }
        }
        val waited = ctx.pacedWaitMs
        ctx.pacedWaitMs = outerWait + waited
        val idled = ctx.idleScrolls
        ctx.idleScrolls = outerIdle + idled
        val ok = result.content["ok"] == JsonPrimitive(true)
        if (tool.logged) evidenceLog.logAction(stepLabel(), tool.name, tool.logTarget(args.o, result, ctx), tool.logTyped(args.o, result), result, tool.wideTarget)
        // What was read (given by the capability in the result, and given separately by the tool based on the result) is recorded in the ledger, and the result gets the ledger's entries instead
        val seen = remember(result.observations + tool.observations(args.o, result, evidenceLog), tool.capability)
        // Text typed into an input field (the port said explicitly it is not a password field): its echo in the input field in later screen reads does not serve as evidence for the answer
        if (tool.verb == Verb.TypeText && ok && result.content["secret"] == JsonPrimitive(false)) args.o.argStr("text")?.let(evidenceLog::noteTyped)
        // Gentle scrolls of the page while dwelling: only go into the run record, not to the model; MCP connectors gone through likewise only go into the record
        val record = if (idled == 0 && mcpConnector == null) result.record else JsonObject(buildMap {
            putAll(result.record)
            if (idled > 0) put("idleScrolls", JsonPrimitive(idled))
            mcpConnector?.let { put("mcpConnector", JsonPrimitive(it)) }
        })
        return result.with(observations = seen, place = placeAfter(tool.verb, result.content), waitMs = waited, record = record)
    }

    /** Records into the ledger; observations without a source are attributed to [capability] (core for core tools). Returns the entries recorded in the ledger, and each is also passed to [observer]. */
    private fun remember(observations: List<Observation>, capability: String?): List<Observation> =
        observations.mapNotNull { o -> evidenceLog.observe(if (o.source != null) o else o.copy(source = capability ?: CORE_SOURCE))?.also { observer?.invoke(it) } }

    /** Each observation recorded in the evidence ledger (the run record stores it as is, so evaluation can rebuild the ledger just the same); set by the loop. */
    var observer: ((Observation) -> Unit)? = null

    /** Notifications when an MCP call starts/ends (the loop marks the task state with which connector is being called). */
    fun observeMcpCalls(onStarted: (String) -> (() -> Unit)) {
        ctx.onMcpCallStarted = onStarted
    }

    /** Unknown tool; when it is a name from before a rename, say what it is called now (without running it under the new name for the model). */
    private fun unknown(name: String, args: JsonObject) = ToolExecution(buildJsonObject {
        put("ok", false); put("error", "unknown_tool"); put("tool", name)
        val now = legacy.replacements(name, args).filter { registry[it] != null }
        val instead = legacy.retiredAs(name)
        put("message", if (instead != null) Feedback.format("unknown_tool_retired", "name" to name, "instead" to instead)
            else if (now.isNotEmpty()) Feedback.format("unknown_tool_renamed", "name" to name, "tools" to now.joinToString(" or "))
            else Feedback.format("unknown_tool", "name" to name, "tools" to (registry.listedNames().joinToString())))
        put("recoverable", true)
    })

    /** Current position of the evidence ledger (see [EvidenceLedger.lastId]); noted before an action, then [readSince] tells whether there was a fresh read after the action. */
    fun ledgerMark(): Int = evidenceLog.ledger.lastId

    fun readSince(mark: Int): Boolean = evidenceLog.ledger.readSince(mark)

    /** Finds a tool registered for this task by name; null if unknown. */
    internal fun declared(name: String): AgentTool? = registry.declared(name)

    /** Risk declared by the tool; null for an unknown name. */
    fun declaredRisk(name: String): Risk? = registry.declared(name)?.risk
    /** Approval risk the tool declares for this call's arguments (only tools not on the screen have one); null when not declared. */
    fun approvalRisk(name: String, args: JsonObject = JsonObject(emptyMap())): com.wangzan101.mika.core.action.Risk? =
        registry.declared(name)?.approvalRisk(args)

    /** The user's answer obtained through ask_user; the checker compares against the facts the user gave. */
    /** A screen sent by the user (the text on it) is also a basis: screen content mentioned in the answer comes from here. */
    fun noteUserScreen(screen: com.wangzan101.mika.core.screen.user.UserScreen) {
        if (screen.blocked || screen.lines.isEmpty()) return
        evidenceLog.observe(Observation(ObsKind.Read, screen.lines.joinToString("\n") { it.text }, source = CORE_SOURCE,
            place = screen.packageName?.let(com.wangzan101.mika.core.screen.observation.Place::app),
            trust = com.wangzan101.mika.core.screen.observation.Trust.Untrusted))
    }

    /** Task ended: each capability releases what it started during the task. */
    fun taskEnded() = capabilities.forEach { it.onTaskEnd(ctx) }

    fun noteUserAnswer(prompt: String, answer: String) {
        evidenceLog.observe(Observation(ObsKind.UserSaid, "问用户「${prompt.take(200)}」,用户答:$answer", source = CORE_SOURCE))
        capabilities.forEach { it.onUserAnswered(ctx) }
    }

    /**
     * Evidence for the checker: the most recently used capability takes another look ([Capability.freshLook], without affecting what the model holds), plus this task's evidence ledger and action list.
     * With [withImage], one screen image as well; screenshot-protected pages are not captured. When [fresh] is false, no new look (when only the ledger is needed for a literal check).
     */
    suspend fun evidence(withImage: Boolean = false, fresh: Boolean = true): Evidence {
        val e = evidenceLog
        // Even when the current state can't be seen, what was read earlier is still handed over, and the checker decides
        val look = if (fresh) capabilities.firstOrNull { it.id == surface }?.freshLook(ctx, withImage) else null
        return Evidence(look?.observations.orEmpty(), look?.image, e.ledger.copy(), e.actionLog.toList(), look?.protected == true, ctx.appOpened,
            e.takeovers.toList(), userFacts = e.userFacts.toList())
    }

    /** When on, the target element and anchors are taken before a write is executed (set by the loop when the replay switch is on). */
    var captureTargets: Boolean
        get() = surfaces.captureTargets
        set(v) { surfaces.captureTargets = v }

    /** For the run record: the port IDs that the model refs map to right now (given by the UI side; empty when there are none). */
    fun portRecord(tool: String, args: JsonObject): JsonObject = surfaces.portRecord(registry.declared(tool), args)

    /** Waits for the place in use right now to settle, at most [timeoutMs]; returns as usual even when the state can't be read. */
    suspend fun settle(timeoutMs: Long) = surfaces.settle(timeoutMs)

    /** Text visible at the place in use right now (one entry per element, without registering refs or changing what the model holds); empty when it can't be read. */
    suspend fun visibleText(): List<String> = surfaces.visibleText()

    /** Waits at the place in use right now until [until] holds (or something unexpected is seen, the time limit is hit, or [interrupted]); see [SurfaceLayer.waitUntil]. */
    suspend fun waitUntil(until: Until, clock: () -> Long, interrupted: () -> Boolean): UntilOutcome = surfaces.waitUntil(until, clock, interrupted)

    /** An outward action (send, submit) is about to happen on this screen: hand it to this screen's capability ([Capability.onOutwardStart]); it must always be followed by [outwardEnd]. */
    fun outwardStart(site: String) {
        capabilities.firstOrNull { it.id == surface }?.onOutwardStart(ctx, site)
    }

    /** The outward action finished ([done]: it succeeded). */
    fun outwardEnd(site: String, done: Boolean) {
        capabilities.firstOrNull { it.id == surface }?.onOutwardEnd(ctx, site, done)
    }

    /** An action that changes the screen is about to happen on this screen: first pause for a while according to the pace of this screen's capability ([Capability.beforeWrite]). */
    internal suspend fun beforeWrite(tool: String, outward: Boolean): Paced {
        suspend fun prepare() = capabilities.firstOrNull { it.id == surface }?.beforeWrite(ctx, verb(tool), outward) ?: Paced.NONE
        return manualControl?.automatic(observer = manualObserver) { prepare() } ?: prepare()
    }

    /** That action finished: hand it to this screen's capability ([Capability.afterWrite]). */
    internal fun afterWrite(tool: String, result: JsonObject) {
        capabilities.firstOrNull { it.id == surface }?.afterWrite(ctx, verb(tool), result)
    }

    /** The takeover outcome is only known after control is handed back; the loop then adds it to the action list (so the checker knows whether the takeover really happened). */
    fun noteTakeover(reason: String, back: HandBack) {
        val effect = when (back.outcome) {
            HandBackOutcome.complete -> if (back.userFinished) "用户说已自己办完(未核实)" else "用户已交回(未核实)"
            HandBackOutcome.skipped -> "接管被跳过"
            HandBackOutcome.timeout -> "接管超时,无人处理"
            HandBackOutcome.aborted -> "任务被取消"
        }
        evidenceLog.noteTakeover("${stepLabel()} ${ctx.tools.nameOf(Verb.HandToUser)}($reason) $effect")
        if (back.outcome == HandBackOutcome.complete) capabilities.forEach { it.onUserAnswered(ctx) }
    }

    /** "第 N 步" (step N) in the action list matches the loop's turns (the steps of a batch belong to the same turn); replay has no turn. */
    private fun stepLabel() = if (ctx.currentStep > 0) "第${ctx.currentStep}步" else "回放"

    /** An image sent to the main model, encoded uniformly through [ModelImage]; [screenshotId] is the recall ID of the screen image. */
    fun modelImage(img: ByteArray, screenshotId: Int?): Part.Image = ModelImage.part(img, imageOps, screenshotId)

    /**
     * When the main model can see images, one screen image of the place in use right now plus its ID (can be recalled); not given for protected pages and payment pages, null when nothing is open yet or it can't be obtained.
     * Used when replay hands back.
     */
    suspend fun imageNow(): Pair<ByteArray, Int>? = surfaces.imageNow()

    /** What it looks like at this moment: content for the model ([content], with refs registered like a read) together with the screen image from the same moment ([image], null when there is none). */
    class Glance(val content: JsonObject, val image: ByteArray?, val imageId: Int, val observations: List<Observation> = emptyList())

    /** When the main model can see images, another look after an action: content and screen image are from the same moment; null when nothing is open. What is read is recorded in the ledger. */
    suspend fun lookNow(): Glance? = surfaces.viewNow()?.let { v -> Glance(v.content, v.image, v.imageId, remember(v.observations, surface)) }

    /** Whether the link-opening tool would allow these arguments right now (only checks the link rules and reference material, does not execute). */
    fun linkAllowed(action: String?, uri: String?, pkg: String?): Boolean =
        LinkPolicy.check(action, uri, pkg) == null && (action != null || ctx.linkListed(uri, pkg))

    /** Registers these links when the loop gives the model reference material that contains links. */
    fun allowLinks(links: List<Link>) {
        links.forEach { ctx.allowedLinks += it.uri to it.packageName }
    }

    /** Same as above, for a whole piece of reference material: links listed verbatim, plus web links on this app's own site (opened by its package). */
    fun allowLinks(e: KnowledgeEntry) {
        allowLinks(e.links)
        e.packages.forEach { p -> e.webDomains.forEach { d -> ctx.linkSites += p to d } }
    }

    /** What memory_save / memory_edit wrote in this task (the result card shows the changes and allows undoing them). */
    val savedChanges: List<Change> get() = ctx.savedChanges

    private companion object {
        /** The field in the result that explains a group was opened. */
        const val MORE_TOOLS = "moreTools"
    }

    /** For tests: whether recall records still keep images. */
    internal fun keepsRecallImages(): Boolean = shots.recalls.any { it.png != null }
}
