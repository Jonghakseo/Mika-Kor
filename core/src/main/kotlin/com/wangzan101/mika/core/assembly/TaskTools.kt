// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.assembly

import com.wangzan101.mika.core.agent.CoreSections
import com.wangzan101.mika.core.agent.DO_STEPS_TOOL
import com.wangzan101.mika.core.cap.phone.AppPacing
import com.wangzan101.mika.core.cap.phone.AppTempo
import com.wangzan101.mika.core.cap.phone.PHONE
import com.wangzan101.mika.core.cap.phone.PhoneCapability
import com.wangzan101.mika.core.cap.root.RootCapability
import com.wangzan101.mika.core.cap.root.RootGroup
import com.wangzan101.mika.core.cap.root.RootPort
import com.wangzan101.mika.core.cap.sandbox.SandboxCapability
import com.wangzan101.mika.core.cap.sandbox.SANDBOX
import com.wangzan101.mika.core.cap.sandbox.SANDBOX_BUDGET_MS
import com.wangzan101.mika.core.cap.sandbox.SandboxGroup
import com.wangzan101.mika.core.cap.sandbox.SandboxPort
import com.wangzan101.mika.core.cap.sandbox.FolderFileImporter
import com.wangzan101.mika.core.cap.devicefiles.DEVICE_FILES
import com.wangzan101.mika.core.cap.devicefiles.DeviceFilesCapability
import com.wangzan101.mika.core.cap.devicefiles.DeviceFilesGroup
import com.wangzan101.mika.core.cap.web.WEB
import com.wangzan101.mika.core.cap.web.WebCapability
import com.wangzan101.mika.core.cap.web.WebGroup
import com.wangzan101.mika.core.cap.web.WebPort
import com.wangzan101.mika.core.screen.uistate.IdleScroll
import com.wangzan101.mika.core.cap.web.PagePacing
import com.wangzan101.mika.core.screen.uistate.PlacePace
import com.wangzan101.mika.core.cap.mcp.McpConnection
import com.wangzan101.mika.core.tool.PluginCapability
import com.wangzan101.mika.core.tool.PluginScriptTool
import com.wangzan101.mika.core.tool.PluginToolSpec
import com.wangzan101.mika.core.tool.ScriptRunner
import com.wangzan101.mika.core.general.GeneralGroup
import com.wangzan101.mika.core.learn.knowledge.GuideCatalog
import com.wangzan101.mika.core.learn.memory.MemoryStore
import com.wangzan101.mika.core.run.record.RunRecords
import com.wangzan101.mika.core.learn.memory.ProfileStore
import com.wangzan101.mika.core.learn.memory.UserUtterances
import com.wangzan101.mika.core.learn.skills.PersonalSkills
import com.wangzan101.mika.core.screen.uistate.ScreenPort
import com.wangzan101.mika.core.tool.AgentTool
import com.wangzan101.mika.core.tool.LegacyNames
import com.wangzan101.mika.core.tool.ToolConfig
import com.wangzan101.mika.core.tool.ToolDispatcher
import com.wangzan101.mika.core.tool.ToolIndex
import com.wangzan101.mika.core.screen.vision.ImageOps
import com.wangzan101.mika.core.screen.vision.VisionService
import com.wangzan101.mika.core.workspace.WorkspacePathCheck
import com.wangzan101.mika.core.run.RunId
import com.wangzan101.mika.core.run.RunSpec
import com.wangzan101.mika.core.run.Attendance
import com.wangzan101.mika.core.run.RunOrigin
import com.wangzan101.mika.core.trigger.Scheduled
import com.wangzan101.mika.core.trigger.TriggerDefinition
import com.wangzan101.mika.core.trigger.ScheduleAdmin
import com.wangzan101.mika.core.run.ChildRunHost
import com.wangzan101.mika.core.screen.user.UserScreenSource
import java.io.File

private val helperFileTools = DeviceFilesGroup.withSearchAndCopy(searchAndCopyTools(DEVICE_FILES))

/**
 * The tools of one task: installs the phone, web and sandbox capabilities and the core tools. This is the only place that knows several capabilities at once.
 * Capabilities given no port are installed anyway (providing no tools), so their tools can still be found when looking up declarations by name. Root commands are the exception: with no port they are not installed at all.
 */
fun toolDispatcher(
    screen: ScreenPort,
    visionEnabled: Boolean = false,
    /** Read-only knowledge and skill directory; when empty, knowledge_search / knowledge_read / skill_search / skill_read are not provided. */
    skills: GuideCatalog? = null,
    /** When reading the screen, capture an extra frame for the run record (frames are kept even for models that can't view images). */
    recordFrames: Boolean = false,
    /** Vision model; when empty (no model in settings can view images), vision tools are not provided. */
    vision: VisionService? = null,
    /** Built-in browser; when empty, no web tools at all are provided, only the phone UI. */
    web: WebPort? = null,
    /** Workspace path check for web uploads (normalization and symlink resolution are done on the app side). */
    workspacePath: ((String) -> WorkspacePathCheck)? = null,
    /** The pace of viewing web pages one by one (dwell is topped up before changing pages, see [PagePacing]); no waiting by default. */
    webPacing: () -> PagePacing = { PagePacing.Off },
    /** A website's requirement on browsing speed (by host name); by default the pace in the site knowledge in [skills]. */
    webPlacePace: (String) -> PlacePace = { host -> PlacePace.of(skills?.sitePace(host)) },
    /** Gently scroll the page a few times while dwelling on a web page (see [IdleScroll]); no scrolling by default. */
    webIdleScroll: () -> IdleScroll? = { null },
    /** The pace of operating step by step in an app (dwell is topped up before actions that change the screen, see [AppPacing]); no waiting by default. */
    appPacing: () -> AppPacing = { AppPacing.Off },
    /** An app's actual operating tempo (by package name, see [AppTempo]); by default the pace in the app knowledge in [skills]. */
    appTempo: (String) -> AppTempo = { pkg -> AppTempo.of(skills?.appPace(pkg)) },
    /** Which apps limit browsing speed (by package name; screens are counted and capped); by default, like [appTempo], those marked careful in app knowledge. */
    appCapped: (String) -> Boolean = { pkg -> PlacePace.of(skills?.appPace(pkg)) == PlacePace.CAREFUL },
    /** Gently scroll a few times while dwelling on a new screen in an app (see [IdleScroll]); no scrolling by default. */
    appIdleScroll: () -> IdleScroll? = { null },
    /** Stable refs across screen reads: screen reads give the model refs and s<N>, translated back to port refs before an action. */
    stableRefs: Boolean = false,
    /** After a successful write operation, wait for the UI to settle and read the screen again, putting the diff from the previous screen into the result's screen field; implies [stableRefs]. */
    inlineScreen: Boolean = false,
    /** Give the model the element table first; attach an image automatically only when the element information is clearly insufficient. Actions still bring back element changes. */
    adaptiveVision: Boolean = false,
    /** Speed switch deepLinks: provides the tool for opening links. */
    deepLinks: Boolean = false,
    /** Memory; memory_search / memory_save / memory_edit are provided only when both this and [utterances] are given. */
    memory: MemoryStore? = null,
    profile: ProfileStore? = null,
    /** What the user said this time; quotes in memory_save / memory_edit are checked against it; AgentLoop adds to it. */
    utterances: UserUtterances? = null,
    /** The conversation this task belongs to; the provenance recorded with memories. */
    conversationId: String? = null,
    /** Linux sandbox; sandbox tools are provided when the device supports it (tool calls wait for it when it is not ready). */
    sandbox: SandboxPort? = null,
    /** This task's workspace (conversation ID). */
    workspace: () -> String = { "default" },
    /** When the sandbox starts running a command or script (the task card shows "Sandbox: ..."). */
    onSandboxCommand: (String) -> Unit = {},
    /** Progress reported by `mika progress` in the sandbox. */
    onSandboxProgress: (String) -> Unit = {},
    /** The sandbox tool is waiting for the runtime environment to be ready (the task card shows "Preparing"). */
    onSandboxPreparing: () -> Unit = {},
    /** When a skill script starts running; if not given, reported through [onSandboxCommand]. */
    onSandboxScript: ((String) -> Unit)? = null,
    /** The maximum total time sandbox commands may run in this task (Settings › working level); [SANDBOX_BUDGET_MS] by default. */
    sandboxBudgetMs: Long = SANDBOX_BUDGET_MS,
    /** Used to encode images sent to the main model uniformly; sent as is when empty. */
    imageOps: ImageOps? = vision?.ops,
    /** Capabilities allowed by the start-of-run constraints; old callers that don't pass it still get today's tools. */
    runSpec: RunSpec = RunSpec(RunId("legacy"), "legacy", "legacy"),
    /** All external MCP endpoints connected for this task (regardless of source, assembled by the caller in one place); each becomes a capability, distinguished by serverId. */
    mcpServers: List<McpConnection> = emptyList(),
    /** Saves a scheduled task and says whether it can run on time (see [Scheduled]). */
    scheduleTrigger: ((TriggerDefinition) -> Scheduled)? = null,
    scheduleAdmin: ScheduleAdmin? = null,
    childHost: ChildRunHost? = null,
    /** Screens the user sent in this conversation; view_user_screen is provided when given and this message or earlier turns carry a screen. */
    userScreens: UserScreenSource? = null,
    /** The user's personal skills; skill_save (writes or edits a personal skill when the user asks) is provided only when this, [skills] and [utterances] are all given. */
    personalSkills: PersonalSkills? = null,
    /** Allowlisted entry point for changing Mika's own settings; when empty, settings_list and settings_set are not provided (see [SelfConfig]). */
    selfConfig: com.wangzan101.mika.core.self.SelfConfig? = null,
    /** Stored run records; history_read (looking up what earlier turns read) is provided when given and this conversation has earlier turns with recorded runs. */
    runRecords: RunRecords? = null,
    /** Audio generation/saving; when empty the audio capability is not installed (no audio model configured or the user hasn't turned it on). */
    audio: com.wangzan101.mika.core.cap.audio.AudioPort? = null,
    /** The user allows saving audio to the music library; off by default. */
    audioSaveEnabled: Boolean = false,
    /** Whether to ask the user before each save; asks by default. */
    audioAskBeforeSave: Boolean = true,
    /** The user allows the model to speak on its own; off by default. */
    audioSpeakTool: Boolean = false,
    /** Video viewing/saving; when empty the video capability is not installed. */
    video: com.wangzan101.mika.core.cap.video.VideoPort? = null,
    /** Video generation; when empty, video_generate is not provided. */
    videoGeneration: com.wangzan101.mika.core.cap.video.VideoGenerationPort? = null,
    /** The maximum number of videos generated per task. */
    videoMaxPerTask: Int = 1,
    /** Default duration/aspect ratio/resolution for video generation when not specified (from user settings). */
    videoDurationSec: Int = 5,
    videoAspect: String = "16:9",
    videoResolution: String = "720p",
    /** Fixed audio transcription port; when empty and no [transcribeProvider] is given, the transcription capability is not installed. */
    transcribe: com.wangzan101.mika.core.cap.transcribe.TranscribePort? = null,
    /** Resolves the transcription port dynamically from the current STT choice; both the directory and execution check again, without rebuilding other state within the task. */
    transcribeProvider: (() -> com.wangzan101.mika.core.cap.transcribe.TranscribePort?)? = null,
    /** Image generation/editing/saving to the gallery; when empty the image capability is not installed (no image model configured or the user hasn't turned it on). */
    image: com.wangzan101.mika.core.cap.image.ImagePort? = null,
    /** The user allows saving images to the gallery; off by default. */
    imageSaveEnabled: Boolean = false,
    /** Whether to ask the user before each save; asks by default. */
    imageAskBeforeSave: Boolean = true,
    /** The maximum number of images generated per task; beyond that the tool refuses, rather than spending money with the provider. */
    imageMaxPerTask: Int = 8,
    /** Running commands as root (given only on a rooted phone where the user turned on "Allow Mika to run root commands"); when empty the root tools are not registered. */
    root: RootPort? = null,
    /** General web search configured and enabled by the user; when empty the existing browser search path is kept. */
    webSearch: com.wangzan101.mika.core.search.WebSearch? = null,
    /** Reading web pages without opening the browser (fetched directly; through Ollama first when Ollama is chosen for web search); when empty web_fetch is not provided and pages can only be read with the browser. */
    webFetch: com.wangzan101.mika.core.search.WebFetch? = null,
    /** Reading Mika's own state; given only to the main UI task on the phone with the user present. */
    self: com.wangzan101.mika.core.self.SelfPort? = null,
    /** Operating Mika's own UI/files/notifications/clipboard; given only when the user turns on "Let Mika operate its own screens". */
    selfOperate: com.wangzan101.mika.core.self.SelfPort? = null,
    phoneCalls: com.wangzan101.mika.core.calls.PhoneCallPort? = null,
    /** Reads and writes phone data directly (SMS, call log, contacts, calendar, health, settings...); not registered when empty. */
    phoneData: com.wangzan101.mika.core.cap.phonedata.PhoneDataPort? = null,
    /** Copies files found in the gallery into the workspace; when empty, copy_media_to_workspace is not provided. */
    mediaImporter: com.wangzan101.mika.core.cap.phonedata.MediaImporter? = null,
    smsLogin: com.wangzan101.mika.core.cap.phone.sms.SmsLoginPort? = null,
    /** Cross-session task summaries; task_memory_search / task_memory_timeline / task_memory_step are provided only when given. */
    taskMemory: com.wangzan101.mika.core.learn.memory.TaskMemoryStore? = null,
    /** The notification text of the last two days and the stored daily, weekly and monthly digests (collected by Proactive and good enough to bring into a task); notices_read is provided only when given. */
    notices: com.wangzan101.mika.core.proactive.NoticeSource? = null,
    /** Device files accessible when the user starts a task from the UI. */
    deviceFiles: com.wangzan101.mika.core.cap.devicefiles.DeviceFilesPort? = null,
    /** The outlet that delivers task results to the owner's bound channel; when empty (the task didn't explicitly ask to send to a channel), channel_send_owner is not provided. When nothing is bound the outlet still exists, and sending truthfully reports it as unavailable. */
    channelOwner: com.wangzan101.mika.core.cap.channel.ChannelOwnerPort? = null,
    /** Enabled plugin tools (names already composed as plugin_<id>_<name>); put into the task only when [pluginScriptRunner] is given. */
    pluginTools: List<PluginToolSpec> = emptyList(),
    /** Entry point for running plugin scripts inside the app process; when empty the plugin tools are not registered. */
    pluginScriptRunner: ScriptRunner? = null,
    /** Where temporary files for plugin script arguments go; the app uses cacheDir, JVM tests use java.io.tmpdir. */
    pluginArgsDir: File = File(System.getProperty("java.io.tmpdir"), "mika-plugin-args"),
    /** Streams a document from a system-granted folder to this task's workspace. */
    folderFileImporter: FolderFileImporter? = null,
    /** Mini apps; when empty (a condition check Run, or the port can't be obtained), the miniapp capability is not installed. */
    miniapps: com.wangzan101.mika.core.miniapp.MiniAppPort? = null,
    /** Downloads skills shared by others; skill_import is provided only when given. */
    skillFetch: com.wangzan101.mika.core.learn.skills.SkillFetch? = null,
): ToolDispatcher {
    val attendedUi = runSpec.provenance.origin == RunOrigin.Ui && runSpec.provenance.attendance != Attendance.Unattended
    val helper = deviceFiles?.takeIf { attendedUi && (runSpec.capabilities == null || DEVICE_FILES in runSpec.capabilities) }
    val screenshotStore = sandbox?.takeIf {
        it.status() !is com.wangzan101.mika.core.cap.sandbox.SandboxStatus.Unsupported &&
            !runSpec.readOnly && runSpec.provenance.origin != com.wangzan101.mika.core.run.RunOrigin.Child &&
            (runSpec.capabilities == null || "sandbox" in runSpec.capabilities)
    }?.let { com.wangzan101.mika.core.cap.sandbox.WorkspaceScreenshots(it, workspace) }
    val config = ToolConfig(visionEnabled, skills, recordFrames, vision, inlineScreen, adaptiveVision, memory, profile, utterances, conversationId,
        imageOps, scheduleTrigger, scheduleAdmin, runSpec, childHost, userScreens, personalSkills, selfConfig, runRecords, webSearch, self, selfOperate,
        screenshotStore?.let { store -> { path, png -> store.save(path, png) } }, taskMemory = taskMemory, notices = notices, skillFetch = skillFetch, webFetch = webFetch)
    val providers: List<CapabilityProvider> = listOf(
        object : CapabilityProvider {
            override val id = PHONE
            override fun open(spec: RunSpec) = PhoneCapability(screen, deepLinks, appPacing(), appTempo, appCapped, appIdleScroll(), smsLogin)
        },
        object : CapabilityProvider {
            override val id = WEB
            override fun open(spec: RunSpec) = WebCapability(web, workspacePath, webPacing(), webPlacePace, webIdleScroll())
        },
        object : CapabilityProvider {
            override val id = SANDBOX
            override fun open(spec: RunSpec) = SandboxCapability(sandbox, workspace, visionEnabled,
                onSandboxCommand, onSandboxProgress, onSandboxPreparing, onSandboxScript,
                folderAccess = attendedUi && !spec.readOnly,
                folderFileImporter = folderFileImporter,
                // When both sources are available, the helper group already registers the shared tools.
                folderTools = if (helper == null) searchAndCopyTools(SANDBOX) else emptyList(),
                budgetMs = sandboxBudgetMs)
        },
        // When the port is empty, the whole capability stays out of assembly (the task didn't explicitly ask to send to a channel)
        object : CapabilityProvider {
            override val id = com.wangzan101.mika.core.cap.channel.ChannelOwnerCapability.CHANNEL_OWNER
            override fun open(spec: RunSpec) =
                channelOwner?.let { com.wangzan101.mika.core.cap.channel.ChannelOwnerCapability(it) }
        },
    ) + listOfNotNull(video?.let { port ->
        object : CapabilityProvider {
            override val id = com.wangzan101.mika.core.cap.video.VIDEO
            override fun open(spec: RunSpec) = com.wangzan101.mika.core.cap.video.VideoCapability(port, videoGeneration, videoMaxPerTask, videoDurationSec, videoAspect, videoResolution)
        }
    }) + listOfNotNull(if (transcribe != null || transcribeProvider != null) {
        object : CapabilityProvider {
            override val id = com.wangzan101.mika.core.cap.transcribe.TRANSCRIBE
            override fun open(spec: RunSpec) = com.wangzan101.mika.core.cap.transcribe.TranscribeCapability(transcribe, transcribeProvider)
        }
    } else null) + listOfNotNull(audio?.let { port ->
        object : CapabilityProvider {
            override val id = com.wangzan101.mika.core.cap.audio.AUDIO
            override fun open(spec: RunSpec) = com.wangzan101.mika.core.cap.audio.AudioCapability(port, audioSaveEnabled, audioAskBeforeSave, audioSpeakTool)
        }
    }) + listOfNotNull(image?.let { port ->
        object : CapabilityProvider {
            override val id = com.wangzan101.mika.core.cap.image.IMAGE
            override fun open(spec: RunSpec) = com.wangzan101.mika.core.cap.image.ImageCapability(
                port, imageSaveEnabled, imageAskBeforeSave, imageMaxPerTask,
            )
        }
    }) + listOfNotNull(root?.let { port ->
        object : CapabilityProvider {
            override val id = RootCapability.KEY.name
            override fun open(spec: RunSpec) = RootCapability(port)
        }
    }, phoneCalls?.let { port ->
        object : CapabilityProvider {
            override val id = "calls"
            override fun open(spec: RunSpec) = com.wangzan101.mika.core.calls.PhoneCallsCapability(port, spec.threadId, spec.preauthorizedCallNumber)
        }
    }, phoneData?.let { port ->
        object : CapabilityProvider {
            override val id = com.wangzan101.mika.core.cap.phonedata.PHONE_DATA
            override fun open(spec: RunSpec) = com.wangzan101.mika.core.cap.phonedata.PhoneDataCapability(port, mediaImporter,
                if (mediaImporter != null) listOf(CopyMediaToWorkspace) else emptyList())
        }
    }, helper?.let { port ->
        object : CapabilityProvider {
            override val id = DEVICE_FILES
            override fun open(spec: RunSpec) = DeviceFilesCapability(port, workspace, helperFileTools)
        }
    }, miniapps?.let { port ->
        object : CapabilityProvider {
            override val id = com.wangzan101.mika.core.miniapp.MINIAPP
            override fun open(spec: RunSpec) = com.wangzan101.mika.core.miniapp.MiniAppCapability(port, spec) { name -> name in spec.goal }
        }
    }, pluginScriptRunner?.takeIf { pluginTools.isNotEmpty() }?.let { runner ->
        object : CapabilityProvider {
            override val id = "plugin"
            override fun open(spec: RunSpec) = PluginCapability(pluginTools.map { PluginScriptTool(it, runner, pluginArgsDir) })
        }
    }) + mcpServers.map(::McpClientProvider)
    return RunAssembler(providers).assemble(runSpec, config, stableRefs, FORMER_PREFIX, RENAMED, RETIRED, MOVED)
}

/** The tool name prefix of each capability before the rename: phone tools have no prefix, web tools have browser_. */
private val FORMER_PREFIX = mapOf(PHONE to "", WEB to "browser_")
/** How the verb part changed in the second rename of the screen tools (before → now), the same for the phone and web sets. */
private val SCREEN_VERBS_MOVED = mapOf(
    "dump_elements" to "list_elements", "locate_on_screen" to "find_visually",
    "screen_description" to "describe", "check_screen" to "diagnose",
)

/** Those whose other parts changed too, besides the prefix (current name → earliest name; screen tools renamed a second time earliest had the name shared by several screens). */
private val RENAMED = mapOf("web_wait_for" to "browser_wait") +
    SCREEN_VERBS_MOVED.flatMap { (old, now) -> listOf(PHONE, WEB).map { "${it}_$now" to old } }

/**
 * Those renamed entirely (former name → current name). One split into two, knowledge and skill, lists both: when the model calls the old name one is picked by the arguments (see [LegacyNames.replacements]),
 * and old names in text get both written.
 */
private val MOVED: Map<String, List<String>> = mapOf(
    "find_skills" to listOf("knowledge_search", "skill_search"),
    "skill_view" to listOf("knowledge_read", "skill_read"),
    "run_script" to listOf("run_bundled_script"),
    "report_barrier" to listOf("handle_obstacle"),
    "report_failure" to listOf("end_not_done"),
    "request_input" to listOf("ask_user"),
    "user_takeover" to listOf("hand_to_user"),
    "recall_screenshot" to listOf("view_past_screens"),
    "wechat_send_owner" to listOf("channel_send_owner"),
) + SCREEN_VERBS_MOVED.flatMap { (old, now) -> listOf(PHONE, WEB).map { "${it}_$old" to listOf("${it}_$now") } }

/** Removed with no replacement tool (former name → what to do now): results used to be handed over with a tool; now a reply without calls is the answer. */
private val RETIRED = mapOf(
    "finish" to "reply to the user with your answer as text, without calling any tool",
    "phone_ask_app_ai" to "read the app's own screens yourself (asking an app's built-in AI assistant is no longer available)",
)

/** Tool names before the rename → current names (used when reading old routes, run records and personal skills). */
fun legacyNames(): LegacyNames =
    LegacyNames(knownTools(), FORMER_PREFIX, RENAMED, retired = RETIRED, moved = MOVED)

/** Tool declarations for reading run records: old names recorded before the rename are also recognized as the current tools (same action and capability), so old records score the same as new ones. */
fun recordedTools(): ToolIndex = legacyNames().let { legacy -> ToolIndex(allTools()) { legacy.resolve(it) } }

/** All tools Mika may provide, in the order sent to the model. */
internal fun allTools(): List<AgentTool> =
    GeneralGroup.tools + PhoneCapability.tools() + WebGroup.tools + SandboxGroup.tools + com.wangzan101.mika.core.cap.audio.AudioGroup.tools + com.wangzan101.mika.core.cap.transcribe.TranscribeGroup.tools + com.wangzan101.mika.core.cap.image.ImageGroup.tools + com.wangzan101.mika.core.cap.video.VideoGroup.tools + com.wangzan101.mika.core.miniapp.MiniAppGroup.tools + RootGroup.tools + com.wangzan101.mika.core.calls.callAgentTools + com.wangzan101.mika.core.cap.phonedata.PhoneDataGroup.tools + CopyMediaToWorkspace + helperFileTools + com.wangzan101.mika.core.cap.channel.channelOwnerAgentTools

/** Declarations of all tools Mika may provide. */
fun knownTools(): ToolIndex = ToolIndex(allTools())

/** Names of all tools Mika may provide (tool names mentioned in skill docs are checked against them). */
fun knownToolNames(): Set<String> = knownTools().names + DO_STEPS_TOOL
