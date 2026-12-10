// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.tool

import com.wangzan101.mika.core.safety.gate.ConfirmationRequest
import com.wangzan101.mika.core.learn.knowledge.GuideCatalog
import com.wangzan101.mika.core.learn.memory.Change
import com.wangzan101.mika.core.learn.memory.MemoryStore
import com.wangzan101.mika.core.learn.memory.ProfileStore
import com.wangzan101.mika.core.learn.memory.UserUtterances
import com.wangzan101.mika.core.screen.vision.ImageOps
import com.wangzan101.mika.core.screen.vision.VisionService
import com.wangzan101.mika.core.screen.visual.Shots
import com.wangzan101.mika.core.capability.CapabilityKey
import com.wangzan101.mika.core.learn.knowledge.BundledScripts
import com.wangzan101.mika.core.model.takeWhole
import com.wangzan101.mika.core.trigger.Scheduled
import com.wangzan101.mika.core.trigger.TriggerDefinition
import com.wangzan101.mika.core.trigger.ScheduleAdmin
import com.wangzan101.mika.core.run.ChildRunHost
import com.wangzan101.mika.core.run.RunSpec

/** Configuration of this task (models, skills, memory, switches); each capability keeps its own ports and switches. */
internal class ToolConfig(
    val visionEnabled: Boolean,
    val skills: GuideCatalog?,
    val recordFrames: Boolean,
    val vision: VisionService?,
    val inlineScreen: Boolean,
    /** Elements first: for a readable page, no screenshot is sent to the main model; when it can't be read, an image is added automatically. */
    val adaptiveVision: Boolean,
    val memory: MemoryStore?,
    val profile: ProfileStore?,
    val utterances: UserUtterances?,
    val conversationId: String?,
    val imageOps: ImageOps?,
    /** Saves a scheduled task and says whether it can run on time (see [Scheduled]). */
    val scheduleTrigger: ((TriggerDefinition) -> Scheduled)? = null,
    val scheduleAdmin: ScheduleAdmin? = null,
    val runSpec: RunSpec? = null,
    val childHost: ChildRunHost? = null,
    /** Screens the user sent in this conversation; without them view_user_screen is not offered. */
    val userScreens: com.wangzan101.mika.core.screen.user.UserScreenSource? = null,
    /** The user's personal skills; skill_save is offered only when these are given (and there is a skill catalog and what the user said this time). */
    val personalSkills: com.wangzan101.mika.core.learn.skills.PersonalSkills? = null,
    /** Allowlisted entry point for changing Mika's own settings; when null (the user did not allow it), settings_list and settings_set are not offered. */
    val selfConfig: com.wangzan101.mika.core.self.SelfConfig? = null,
    /** Saved run records; history_read is offered when these are given and this conversation has earlier turns with a recorded run. */
    val runRecords: com.wangzan101.mika.core.run.record.RunRecords? = null,
    /** Web search configured and enabled by the user; when null, web_search is not offered. */
    val webSearch: com.wangzan101.mika.core.search.WebSearch? = null,
    /** Reading Mika's own state; given only to the main UI task on the phone with the user present. */
    val self: com.wangzan101.mika.core.self.SelfPort? = null,
    /** Operating Mika's own UI/files/notifications/clipboard; given only when the user turns on "Let Mika operate its own screens". */
    val selfOperate: com.wangzan101.mika.core.self.SelfPort? = null,
    /** Save a captured PNG in this task's workspace; screen tools do not depend on the sandbox capability. */
    val saveScreenshot: (suspend (String, ByteArray) -> String)? = null,
    /** Cross-session task summaries; task_memory_search / task_memory_timeline / task_memory_step are provided only when given. */
    val taskMemory: com.wangzan101.mika.core.learn.memory.TaskMemoryStore? = null,
    /** Notification text from the last couple of days and the saved daily, weekly and monthly digests (collected by Proactive); notices_read is offered only when this is given. */
    val notices: com.wangzan101.mika.core.proactive.NoticeSource? = null,
    /** Downloads skills shared by others (through Mika's network proxy); skill_import is offered only when this is given. */
    val skillFetch: com.wangzan101.mika.core.learn.skills.SkillFetch? = null,
    /** Fetches a page as text without opening a browser; when null, web_fetch is not offered and pages can only be read with the browser. */
    val webFetch: com.wangzan101.mika.core.search.WebFetch? = null,
)

/** Memory writes refused by the rules in one task do not count toward consecutive failures up to this many; beyond that they count as usual (see [ToolContext.noteMemoryRefusal]). */
internal const val MAX_QUIET_MEMORY_REFUSALS = 12

/**
 * What tools share while they run: configuration, verification material, what capabilities put in ([get]), and a little cross-tool state (refused payment declarations, links allowed to open...).
 * Tools themselves are stateless and take everything from here. The screen-reading state of capabilities with a UI is also one of the things put in here, used by the UI-state side.
 */
internal class ToolContext(
    val config: ToolConfig,
    val evidence: EvidenceLog,
    /** Declarations of every tool this task may offer (page scripts look up tools by action). */
    val tools: ToolIndex,
    /** The capability that can run skill scripts; null when there is none. */
    val scripts: BundledScripts?,
    val shots: Shots,
) {
    private val parts = HashMap<CapabilityKey<*>, Any>()

    /** What a capability put in at the start of the task; null if it put nothing. */
    @Suppress("UNCHECKED_CAST")
    operator fun <T : Any> get(key: CapabilityKey<T>): T? = parts[key] as T?

    operator fun <T : Any> set(key: CapabilityKey<T>, value: T) { parts[key] = value }

    /** The most recent refused payment declaration; when taking over a payment, it fills in the item and amount the model did not write. */
    var refusedPay: ConfirmationRequest? = null
    /** Whether an app was opened successfully in this task; if not, the checker knows there is no screen to compare against. */
    var appOpened = false
    /** ID of this call; actions inside a page script are numbered from it. */
    var callId = ""
    /** Which external MCP connector this call went through (its name in the configuration); non-null only while the dispatch is inside an MCP operation, and goes into the run record. */
    var mcpConnector: String? = null
    /** Notified once when an MCP call starts (the UI marks the task as "Calling X via MCP"); the returned closure is invoked when the call ends. */
    var onMcpCallStarted: ((String) -> (() -> Unit))? = null
    /** Actions inside tools that don't touch the UI themselves (page scripts) go back to the execution entry point through this; for read-only calls and in tests where it is not given, the actions inside are never done. */
    var sub: SubActions? = null
    /** Per-call approval for Mika's own tools; AgentLoop wires in the path that waits for the user's answer, tests replace it with a fake. */
    var ask: AskPort? = null
    /** How many notifications of its own this task has already sent (limit 3 per task). */
    var selfNotifies = 0
    /** How many user-browser actions this task has already done (open/search/sign in on the user's behalf, limit 5 per task). */
    var selfBrowserOps = 0
    /** The turn this call belongs to (the loop's "step N"). */
    var currentStep: Int
        get() = shots.step
        set(v) { shots.step = v }

    /** Links given to the model in reference material; open_link without an action can only open these (both uri and package name must match). */
    val allowedLinks = mutableSetOf<Pair<String, String?>>()

    /** (package name, domain) pairs given to the model in reference material: https links on these domains may be opened by that app (see [LinkPolicy.onSite]). */
    val linkSites = mutableSetOf<Pair<String, String>>()

    /** Whether a link without an action is within what the reference material gave: listed verbatim, or a web link on the own site of an app that was given. */
    fun linkListed(uri: String?, pkg: String?): Boolean =
        (uri to pkg) in allowedLinks || LinkPolicy.onSite(uri, pkg, linkSites)

    private val saved = mutableListOf<Change>()
    val savedChanges: List<Change> get() = synchronized(saved) { saved.toList() }
    fun noteSaved(c: Change) = synchronized(saved) { saved += c }

    /** Stable IDs returned by the most recent memory_search; null means this task has not searched yet, an empty list means the latest search found nothing. */
    @Volatile private var memoryCandidates: List<String>? = null
    fun noteMemorySearch(ids: List<String>) { memoryCandidates = ids }
    fun memorySearchCandidates(): List<String>? = memoryCandidates

    private val memoryRefusals = mutableSetOf<String>()
    /**
     * Records one memory write refused by the rules; returns whether this one still counts as "just a reply, not a consecutive failure": the first time this entry is refused,
     * and this task has refused no more than [MAX_QUIET_MEMORY_REFUSALS] so far. When the same entry is submitted again unchanged (the reply said not to retry) or too many refusals pile up,
     * it counts as a failure as usual and the consecutive-failure guard stops it; on the phone there is no step limit by default, so the step limit can't be relied on as a catch-all.
     */
    fun noteMemoryRefusal(key: String): Boolean =
        synchronized(memoryRefusals) { memoryRefusals.add(key) && memoryRefusals.size <= MAX_QUIET_MEMORY_REFUSALS }

    /** The dispatcher reports the actual effect of this call's tool: "no change" is said by the effect, so no extra hint here. */
    var reportsEffect = false

    /** Time the capability deliberately paused for pacing in this call (see [ToolExecution.waitMs]); the capability adds to it when it pauses, the dispatcher resets it on every call and puts it into the result. */
    var pacedWaitMs = 0L

    /** How many times the page was scrolled gently while dwelling in this call (see [com.wangzan101.mika.core.screen.uistate.IdleScroll]); like [pacedWaitMs] it is reset on every call and only goes into the run record. */
    var idleScrolls = 0
}

/** Declaration fields written by the model, shortened so the UI can show them as is. */
internal fun capField(s: String): String = s.trim().let { if (it.length <= CONFIRM_FIELD_MAX) it else it.takeWhole(CONFIRM_FIELD_MAX - 1) + "…" }
