// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.tool

import com.wangzan101.mika.core.screen.observation.Observation
import com.wangzan101.mika.core.safety.gate.GateTarget
import com.wangzan101.mika.core.action.Risk as ApprovalRisk
import kotlinx.serialization.json.JsonObject

/**
 * What a tool declares it will do to the outside world.
 * Read: read-only (reading the screen, reading web pages, searching memory, reporting failure and the like); read-only calls can be done directly;
 * Write: changes the screen, page or sandbox; only through the execution entry point;
 * External: besides changing the UI, may also send, pay or submit depending on the target element (the irreversibility judgment looks at its target).
 */
enum class Risk { Read, Write, External }

/** Entry tool: [Opens] opens its group after being called; [Alone] is enough on its own (list apps, read a URL's body), and calling it doesn't open anything. */
enum class Entry { Opens, Alone }

/** Whether it can run at the same time as other calls; one at a time by default. */
enum class Concurrency { Serial, ParallelSafe }

/**
 * What action a tool performs. Everything that judges by action (guards, trimming, routes, batching, model division of labor...) looks at this, not the tool name;
 * screen actions and screen reading each have a tool with the same verb on each kind of UI.
 */
enum class Verb {
    Observe, ListElements, Query, Collect, PhoneRun, DoEach, PhoneFind, PhoneExtract, PhoneDialog, PhoneEvent, PhoneGesture, PhoneCommand, Screenshot, ViewPastScreens, ViewUserScreen, Describe, FindVisually, Diagnose,
    Tap, TypeText, ClearText, Scroll, Swipe, Back, PressKey,
    ListApps, LaunchApp, OpenLink, ShareText, ShareAudio, ShareImage, ShareVideo, AppAfterTask, SmsLogin, TakeUserApp, PresentToUser,
    SetAlarm, SetTimer, ShowAlarms, AddCalendarEvent, BulkAddCalendarEvents, SetWheel,
    Navigate, ReadPage, EvaluateJs, SiteCommand, Tabs, Downloads, Upload, SiteMode, Script, Interact, Capture, WaitFor, KeepOpen,
    RunCommand, RunBundledScript, PluginScript, ReadFile, WriteFile, SearchFiles, ShareFile, ViewImage, ListFolderFiles,
    EditFile, ListFiles, JobStatus, JobOutput, JobStop,
    ListDeviceFiles, CopyDeviceFile, CopyMediaToWorkspace, SearchDeviceFiles, ListDeviceDirectoryHints, UpdateDeviceDirectoryDescription,
    AudioGenerate, AudioSave, AudioTranscribe, Speak,
    ImageGenerate, ImageEdit, ImageSave,
    VideoFrames, VideoInfo, VideoSave, VideoGenerate,
    MiniAppOpen, MiniAppQuery, MiniAppRun, MiniAppUndo, MiniAppSave,
    RootCommand,
    CallState, CallDial, CallAnswer, CallHangup, CallTakeover,
    Wait, AskUser, RequestConfirmation, HandToUser, HandleObstacle, EndNotDone,
    KnowledgeSearch, KnowledgeRead, SkillSearch, SkillRead, SkillSave, SkillImport, MemorySearch, MemorySave, MemoryEdit, ProfileEdit, HistoryRead, NoticesRead, WebSearch, WebFetch, ChannelSendOwner,
    TaskMemorySearch, TaskMemoryTimeline, TaskMemoryStep,
    ScheduleTask,
    PhoneDataRead, PhoneDataWrite, SmsSend,
    SpawnAgent, SettingsList, SettingsSet,
    SelfStatus, SelfOpenScreen, SelfOpenFile, SelfNotify, SelfCopy,
    SelfOpenBrowser, SelfSearch, SelfSites, SelfLogin, SelfConfirmLogin, SelfFavorites, SelfUserPage,
}

/** A tool declaration that can be looked up by name. */
interface ToolInfo {
    val name: String
    val verb: Verb
    /** The id of the capability it belongs to; null for core's own tools. */
    val capability: String?
    /** Can be put into one multi-step call (do_steps). */
    val batchable: Boolean
    /** Learned routes record it and replay it. */
    val routable: Boolean
    /** The wording in the UI; the tool name is shown when absent. */
    val label: String?
    /** `mika phone <operation>` in the sandbox can call it (phone capability, text result); everything else is always refused. */
    val sandboxCallable: Boolean get() = false
}

/**
 * Look up tool declarations by name; null for unknown names. [former] maps names from before a rename to current ones (used when reading old run records, see LegacyNames);
 * [names] only has the currently registered names.
 */
class ToolIndex(tools: Collection<ToolInfo>, private val former: (String) -> String? = { null }) {
    private val byName: Map<String, ToolInfo> = tools.associateBy { it.name }

    val names: Set<String> get() = byName.keys

    operator fun get(name: String?): ToolInfo? = name?.let { byName[it] ?: former(it)?.let(byName::get) }

    fun verb(name: String?): Verb? = get(name)?.verb

    /** The name of the tool that performs this action: when [capability] is given, only that capability's tools are searched (the group where core's tools are null); otherwise the one registered first. */
    fun nameOf(verb: Verb, capability: String? = null): String? =
        byName.values.firstOrNull { it.verb == verb && (capability == null || it.capability == capability) }?.name

    /** What the tool doing the same action as in screen capability [from]'s set is called in [to]'s set; null if none. */
    fun counterpart(name: String, to: String): String? = get(name)?.let { nameOf(it.verb, to) }
}

/**
 * A tool: definition (name, description, parameters) + declared risk + execution. A new tool = a new implementation registered in its capability; the dispatcher doesn't know concrete tools.
 * All state lives in [ToolContext]; tools themselves are stateless.
 */
internal interface AgentTool : ToolInfo {
    val def: ToolDef
    override val capability: String? get() = null
    override val batchable: Boolean get() = false
    override val routable: Boolean get() = false
    override val label: String? get() = null
    /** Doesn't touch the screen (sandbox and the like): skips the lock-screen gate, isn't subject to screen guards, and images in its result are files, not screen frames. */
    val offScreen: Boolean get() = false
    val risk: Risk
    /** A read tool may have an optional write mode; that invocation must use the execution entry point. */
    fun readOnly(args: JsonObject): Boolean = readOnly
    /** Non-UI capabilities may declare approval risk directly; UI tools are still judged by target and the current observation. */
    val approvalRisk: ApprovalRisk? get() = null
    /** Approval risk declared from this call's arguments (some calls of the same tool need asking and some don't, such as root commands); defaults to [approvalRisk]. */
    fun approvalRisk(args: JsonObject): ApprovalRisk? = approvalRisk
    val concurrency: Concurrency get() = Concurrency.Serial
    /** What the irreversibility judgment looks at as this call's target; External tools must give it, others are null (not judged). */
    val gateTarget: GateTarget? get() = null
    /** Doesn't touch the UI itself; the actions inside come back one by one through the execution entry point (page scripts): skips the lock-screen gate, and can't be a read-only call either. */
    val composite: Boolean get() = false
    /**
     * The actions inside each go through the execution entry point with their own time limits (page scripts, do_each, sandbox commands), or the inside is another complete task loop (subagent):
     * the outer layer no longer wraps the single-action total time limit ([com.wangzan101.mika.core.action.OriginPolicy.actionCapMs]), otherwise normal long containers would be cut off.
     */
    val boundedInside: Boolean get() = composite
    /**
     * An entry tool also offered while the capability group is folded (see [ToolGroups]): while folded it uses a short description (prompts/entries/<tool name>.md), swapped back to the full text once opened.
     * null when it is not an entry tool.
     */
    val entry: Entry? get() = null
    /** General tools that belong to no capability and are only offered when the groups with screens are open (takeover, reporting obstacles, looking back at frames). */
    val withScreens: Boolean get() = false
    /**
     * Calls that lose nothing when withdrawn (just waiting, or only asking the vision model without touching the UI): withdrawn as soon as the user steers,
     * the result reports [com.wangzan101.mika.core.run.SKIPPED_FOR_NEW_MESSAGE], and the model reads that message first and calls again if still needed.
     */
    val yieldsToSteer: Boolean get() = false

    override val name: String get() = def.name
    /** The definition sent to the model; tools that add parameters depending on how many screens this task has (surface) override it. */
    fun def(ctx: ToolContext): ToolDef = def
    /** Which file the description comes from (prompts/tools/<file>.md); same name by default, set separately when several tools share one template. */
    val promptFile: String get() = name
    val description: String get() = def.description
    /** The JSON schema of the parameters (the one sent to the model). */
    val params: String get() = def.spec().parametersJsonSchema

    /**
     * Which screen this call acts on (the screen capability's id): a screen tool's own screen; for general tools whose screen is set by arguments, from the arguments; null otherwise (unchanged).
     * The dispatcher uses this to note which screen is being operated before the call.
     */
    fun aimAt(o: JsonObject): String? = capability

    /** Whether this task can call it (by configuration: whether there is a vision model, a skills directory, a web port...). */
    fun available(ctx: ToolContext): Boolean = true

    /** Whether it is put into the tool list sent to the model right now; defaults to [available]. */
    fun offered(ctx: ToolContext): Boolean = available(ctx)

    suspend fun execute(a: Args, ctx: ToolContext): ToolExecution

    /** On success the result carries the screen after the action (when action-attached screens are on), and a main model that can see images also gets a frame. */
    val showsScreenAfter: Boolean get() = false

    /**
     * Actions that change the UI (tap, type, clear, key press, back, swipe...): the dispatcher looks at the screen once before and once after the action (element table + frame),
     * and writes the actual effect into the result's effect field (see ActionEffect on the UI state side). It only reads the screen and does no extra action.
     */
    val reportsEffect: Boolean get() = false

    /** Goes into the action list (actions on the phone, web or sandbox that change something or go somewhere); with [wideTarget] the target is kept a bit longer. */
    val logged: Boolean get() = false
    val wideTarget: Boolean get() = false
    /** The target written in the action list; to write out an element's name by ref, take this screen's latest screen read from [ctx]. */
    fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext): String? = null
    /** The typed text written out in the action list (only when certain it is not a password field). */
    fun logTyped(o: JsonObject, r: ToolExecution): String? = null

    /**
     * Observations in the result that the model may cite in its final answer but that weren't given separately during execution (which web page was opened, command output...); the dispatcher records them together with
     * the result's [ToolExecution.observations] into the verification material. [log] holds a little cross-tool state (app names listed, files written).
     */
    fun observations(o: JsonObject, r: ToolExecution, log: EvidenceLog): List<Observation> = emptyList()
}

/** Tools that change the screen or page state: must pass the lock-screen/pause gate. Computed from the declared risk; tools that don't touch the screen and page scripts are not among them. */
internal val AgentTool.writesScreen: Boolean get() = risk != Risk.Read && !offScreen && !composite

/** Whether it can be done as a read-only call: read-only, touches the screen (those that don't touch the screen have their own guards), and is not a page script. */
internal val AgentTool.readOnly: Boolean get() = risk == Risk.Read && !offScreen && !composite
