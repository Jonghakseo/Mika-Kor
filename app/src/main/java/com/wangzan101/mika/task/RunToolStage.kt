// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.core.screen.uistate.IdleScroll
import com.wangzan101.mika.core.cap.web.PagePacing
import com.wangzan101.mika.core.screen.uistate.PlacePace
import kotlin.random.Random
import com.wangzan101.mika.core.action.OutwardPacing
import com.wangzan101.mika.settings.ui.StatusCopy
import com.wangzan101.mika.cap.sandbox.GrantedFolderFiles
import com.wangzan101.mika.cap.sandbox.SandboxDirs
import com.wangzan101.mika.cap.phone.setup.RootShell
import com.wangzan101.mika.cap.root.RootCommands
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.core.agent.AgentLoop
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.run.RunOrigin
import com.wangzan101.mika.core.run.Attendance
import com.wangzan101.mika.core.cap.sandbox.FolderFileImporter
import com.wangzan101.mika.core.cap.channel.explicitOwnerChannelRequest
import com.wangzan101.mika.channel.AndroidChannelOwnerPort
import com.wangzan101.mika.core.run.ChildAgentRunner
import com.wangzan101.mika.core.screen.vision.VisionService
import com.wangzan101.mika.record.RunStore
import com.wangzan101.mika.settings.FeatureFlags
import com.wangzan101.mika.media.BitmapImageOps
import com.wangzan101.mika.cap.web.LazyWebPort
import com.wangzan101.mika.cap.web.WebStack
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import com.wangzan101.mika.core.assembly.toolDispatcher
import com.wangzan101.mika.core.cap.web.WEB

// Run assembly: the tool dispatcher
internal suspend fun TaskRun.assembleTools(a: RunAssembly, m: RunModels, ph: RunPhone, mem: RunMemory, rec: RunRecord, pr: RunPrompt, web: LazyWebPort?): RunTools {
    var smsLogin by a::smsLogin
    var webStack by a::webStack
    var dispatcher by a::dispatcher
    var approval by a::approval
    val resources = a.resources
    val approvalControl = a.approvalControl
    val side = a.side
    val model = m.model
    val vision = m.vision
    val visionFallbacks = m.visionFallbacks
    val appAccess = ph.appAccess
    val metrics = ph.metrics
    val pace = ph.pace
    val accessedPhone = ph.accessedPhone
    val privatePhone = ph.privatePhone
    val speed = mem.speed
    val memory = mem.memory
    val taskMemory = mem.taskMemory
    val utterances = mem.utterances
    val catalog = mem.catalog
    val sink = rec.sink
    val userScreens = pr.userScreens
    val basePrompt = pr.basePrompt
    val personaLabel = pr.personaLabel
    val runSpec = pr.runSpec
    // External MCP servers are connected only for the main task; subtasks/condition checks/evaluations don't connect, to avoid bypassing the parent task's approval and to keep evaluations reproducible
    if (!conditionCheck && !guest) {
        // Once connected, they belong to resources right away: closed together when the scope closes on finishing (including cancellation, failure, being stopped mid-connect), releasing stdio server processes and sandbox leases with them
        mcpConnections = (service.application as MikaApp).mcpServers.connectionsFor(
            resources,
            com.wangzan101.mika.mcp.ConversationMcpResultStore(SandboxDirs(service), workspaceKey),
            workspaceKey.wire,
        )
        // Connections that failed or did not connect within the overall time limit only get one line on the task card and do not interrupt the task; details are in the health status on the settings page
        mcpConnections?.failures?.takeIf { it.isNotEmpty() }?.let { failures ->
            val store = (service.application as MikaApp).mcpServers
            val names = store.servers.value.associate { it.id to it.name }
            (runState._state.value as? TaskState.Running)?.let {
                publish(it.copy(note = tr(R.string.mcp_servers_run_failed, failures.joinToString(", ") { f -> names[f.first] ?: f.first })))
            }
        }
    }
    // Which capabilities each origin gets is looked up in OriginCapabilities in one place; below, only this run's conditions are layered on top
    val allowed = OriginCapabilities.of(provenance.origin)
    // When the conversation has notification notices (third-party text), it is like a task handed over by the computer: whether or not Autonomous mode is on, payments still ask first
    val runApproval = approvalControl.start(alwaysAsk = allowed.alwaysAskPayments || noticeTainted).also { approval = it }
    // Plugins: environment variables, tool specs and prompt hooks share the same script entry point
    val pluginRunner = com.wangzan101.mika.plugin.PluginScriptRunner(
        envProvider = { com.wangzan101.mika.settings.EnvVarStore.get(service).all() })
    val pluginTools = (service.application as MikaApp).plugins.toolSpecs()
    val promptHook = com.wangzan101.mika.plugin.PluginPromptHook(
        (service.application as MikaApp).plugins, pluginRunner, { model.name },
        { com.wangzan101.mika.settings.EnvVarStore.get(service).all() })
    // Limit on the total time of sandbox commands in one task (Settings > Task running, 30 minutes by default); the main task and the subtasks it dispatches have the same level, each counted separately
    val sandboxBudgetMs = FeatureFlags.get(service).sandboxBudgetMinutes() * 60_000L
    // Mini apps (design doc §10.1): installed unless it is a condition check; once stored and written, a card is drawn in the conversation (run::addMiniApp).
    // Subtasks get this same one: their RunSpec is read-only, leaving only miniapp_open and miniapp_query, with the parent task's scope. If it can't be obtained it is treated as absent and does not block the task
    val miniApps = runCatching {
        val apps = com.wangzan101.mika.miniapp.MiniApps
        if (apps.toolsWanted(conditionCheck)) apps.get(service).taskPort(this::addMiniApp) else null
    }.onFailure { android.util.Log.w(TaskRun.TAG, "mini apps unavailable for this task", it) }.getOrNull()
    val searchSettings = com.wangzan101.mika.settings.WebSearchSettings.get(service)
    // Subagents (spawn_agent): given to conversations on the phone and to tasks handed over by the computer (MCP); subtasks use the same confirmations as the main task, and in MCP payments still ask first
    val childRunner = if (allowed.childAgents && web != null) ChildAgentRunner(
        create = { childSpec, childResources ->
            val childWeb = if (childSpec.parallelChild) {
                WebStack.childPort(service, childSpec.id.value, metrics.widthPixels, metrics.heightPixels,
                    metrics.densityDpi, childResources, env.evalHooks.webAssetLoaders)
            } else web
            val childTools = toolDispatcher(privatePhone, model.capabilities.vision,
                web = childWeb, webPacing = { PagePacing.human() }, webPlacePace = { PlacePace.of(catalog.sitePace(it)) },
                webIdleScroll = { IdleScroll(Random.Default) },
                appPacing = { pace.appPacing() }, appTempo = { pace.of(it).tempo }, appCapped = { pace.capped(it) }, appIdleScroll = { IdleScroll(Random.Default) },
                sandbox = sandbox, workspace = { workspaceKey.wire }, runSpec = childSpec,
                conversationId = conversationId, inlineScreen = speed.inlineScreen,
                sandboxBudgetMs = sandboxBudgetMs,
                adaptiveVision = speed.adaptiveVision,
                // Subagents can also search and read web pages without opening the browser: when researching in parallel they don't all have to fall back to the browser
                webSearch = searchSettings.service(), webFetch = searchSettings.fetch(),
                miniapps = miniApps)
            childTools.manualControl = manualControl
            AgentLoop(model, childTools, basePrompt, maxSteps = childSpec.stepBudget ?: AgentLoop.UNLIMITED_STEPS,
                // Subtasks follow Ask / Autonomous; in Ask they also go through the gate, and a step that spends money is never done in a subtask
                confirmations = runApproval.gate(), approvals = runApproval, autonomous = runApproval.startedAutonomous,
                promptTransform = { promptHook.transform(it) },
                reviewFinalAnswer = false, flags = speed, outwardPacing = OutwardPacing.human(), personaLabel = personaLabel)
        },
        store = (service.application as MikaApp).childRuns,
        ownerAlive = { job?.isActive == true },
    ).also { children = it } else null
    // Self port: only for UI main tasks on the phone with the user present; subtasks, condition checks, scheduled, channel and MCP runs don't have it.
    // Read-only status tools are always given; operating tools wait for the user to turn on "Let Mika operate its own screens".
    val selfPort = if (allowed.selfPort && !conditionCheck) {
        (service.application as? MikaApp)?.let { app -> com.wangzan101.mika.self.AndroidSelfPort(app, conversationId, key) }
    } else null
    val deviceImports = if (allowed.deviceImports &&
        provenance.attendance != Attendance.Unattended && !runSpec.readOnly) {
        DeviceWorkspaceImports(SandboxDirs(service), sandbox::freeBytes, DeviceImportStore.get(service),
            resolveWorkspace = { workspaceKey }, conversationIdFor = { conversationId },
            limits = { FeatureFlags.get(service).attachmentLimits() }) // The level is read fresh for each import, the same as for chat attachments
    } else null
    val folders = sandbox.folderFiles as? GrantedFolderFiles
    // Files found in the gallery are copied into the workspace: same permission as reading media; scheduled and channel tasks can use it too
    val mediaImports = deviceImports ?: if (!runSpec.readOnly) {
        DeviceWorkspaceImports(SandboxDirs(service), sandbox::freeBytes, DeviceImportStore.get(service),
            resolveWorkspace = { workspaceKey }, conversationIdFor = { conversationId },
            limits = { FeatureFlags.get(service).attachmentLimits() })
    } else null
    val tools = toolDispatcher(privatePhone, model.capabilities.vision, catalog, recordFrames = true,
        vision = vision?.let {
            VisionService(it, BitmapImageOps, fallbacks = visionFallbacks, onModelSwitch = { from, to, _ ->
                sink.event(RunEvent.State(System.currentTimeMillis(), "vision_fallback", "${from.name} -> ${to.name}"))
            })
        },
        smsLogin = if (allowed.smsLogin && !conditionCheck && !runSpec.readOnly) {
            com.wangzan101.mika.cap.phone.sms.AndroidSmsLogin(service, phoneServices.smsLogin, appAccess,
                accessedPhone, privatePhone) { phone?.screen }.also { smsLogin = it }
        } else null,
        phoneData = (service.application as MikaApp).phoneData.takeIf { !conditionCheck },
        mediaImporter = mediaImports?.takeIf { !conditionCheck }?.let { imports ->
            val phoneData = (service.application as MikaApp).phoneData
            com.wangzan101.mika.core.cap.phonedata.MediaImporter { id, workspace ->
                val (uri, name) = phoneData.mediaSource(id)
                imports.fromMedia(uri.toString(), name, workspace) {
                    service.contentResolver.openInputStream(uri) ?: throw java.io.FileNotFoundException(id)
                }
            }
        },
        phoneCalls = (service.application as MikaApp).callPort.takeIf {
            !conditionCheck && (service.application as MikaApp).calls.settings.state.value.enabled
        },
        // settings_list and settings_set are sent to the model only when settings allow Mika to change itself
        selfConfig = if (FeatureFlags.get(service).selfConfig()) {
            com.wangzan101.mika.settings.SelfConfigImpl(FeatureFlags.get(service))
        } else null,
        stableRefs = speed.inlineScreen, inlineScreen = speed.inlineScreen,
        adaptiveVision = speed.adaptiveVision,
        deepLinks = speed.deepLinks, memory = memory, profile = if (memory != null) memoryRuntime.profile() else null,
        taskMemory = taskMemory,
        utterances = utterances, conversationId = conversationId,
        web = web,
        // Viewing the same website page after page: make up the dwell time before switching pages, instead of opening them one after another in a second
        webPacing = { PagePacing.human() },
        // While dwelling, scroll the page gently a few times, like a person
        webIdleScroll = { IdleScroll(Random.Default) },
        // Operating step by step in an app: pause a moment between actions; apps that limit browsing speed get longer pauses and a cap on the number of screens
        // (global level + per-app overrides in settings)
        appPacing = { pace.appPacing() },
        appTempo = { pace.of(it).tempo },
        appCapped = { pace.capped(it) },
        appIdleScroll = { IdleScroll(Random.Default) },
        // Uploads only accept regular files in the current workspace (the same path rules as the sandbox); the skills directory and anything outside the workspace are always out of bounds
        workspacePath = web?.let { { p: String -> sandbox.uploadCheck(workspaceKey, p) } },
        // Conversations in the same project share p:<projectId>; the rest are isolated per conversation
        sandbox = sandbox, workspace = { workspaceKey.wire },
        sandboxBudgetMs = sandboxBudgetMs,
        deviceFiles = if (deviceImports != null && FeatureFlags.get(service).deviceFiles()) {
            AndroidDeviceFiles(phoneServices.hub, com.wangzan101.mika.settings.DeviceDirectoryStore.get(service), deviceImports)
        } else null,
        folderFileImporter = if (deviceImports != null && folders != null) {
            FolderFileImporter { path, workspace -> deviceImports.fromFolder(path, workspace, folders::openForImport) }
        } else null,
        audio = audioPort,
        image = imagePort,
        imageSaveEnabled = imageSettings.state.value.saveEnabled,
        imageAskBeforeSave = imageSettings.state.value.askBeforeSave,
        imageMaxPerTask = imageSettings.state.value.maxPerTask,
        video = videoPort,
        videoGeneration = videoGenerationPort,
        videoMaxPerTask = videoSettings.state.value.maxPerTask,
        videoDurationSec = videoSettings.state.value.durationSec,
        videoAspect = videoSettings.state.value.aspect,
        videoResolution = videoSettings.state.value.resolution,
        transcribeProvider = ::transcribePort,
        audioSaveEnabled = audioSettings.state.value.saveEnabled,
        audioAskBeforeSave = audioSettings.state.value.askBeforeSave,
        audioSpeakTool = audioSettings.state.value.speakTool,
        onSandboxCommand = { phoneRuntime.sandboxNote(StatusCopy.sandboxCommand(it, phoneRuntime.sandboxOnline())) },
        onSandboxProgress = { phoneRuntime.sandboxNote(StatusCopy.sandboxProgress(it, phoneRuntime.sandboxOnline())) },
        onSandboxPreparing = { phoneRuntime.sandboxNote(StatusCopy.RUNTIME_PREPARING) },
        onSandboxScript = { phoneRuntime.sandboxNote(StatusCopy.sandboxScript(phoneRuntime.sandboxOnline())) },
        imageOps = BitmapImageOps, runSpec = runSpec,
        userScreens = userScreens,
        // Scheduled plans: can be created on the phone and in messaging channels; ones created in a channel record the channel, and results are sent back there when due
        scheduleTrigger = when {
            !allowed.schedule -> null
            provenance.origin != RunOrigin.Channel -> { trigger -> TriggerRuntime.schedule(service, trigger) }
            else -> channelPeer?.let { peer -> { trigger -> TriggerRuntime.schedule(service, trigger.copy(channelPeer = peer)) } }
        },
        scheduleAdmin = if (allowed.scheduleAdmin) LocalScheduleAdmin(service) else null,
        childHost = childRunner,
        // Write or rewrite personal skills when the user asks (kept in the same place as those accepted from self-learning, visible in settings right away)
        personalSkills = memoryRuntime.skills(),
        // Import someone else's skill when the user gives a link in the conversation (goes to To review)
        skillFetch = com.wangzan101.mika.skills.SkillSources.fetch,
        // Run records of earlier turns in this conversation (read-only; history_read only accepts this conversation's turns in runSpec)
        runRecords = RunStore(service).reader(),
        // Notification text from the last two days and the stored daily, weekly and monthly digests (collected by Proactive): only for tasks the user started on the phone; when Proactive is off it is not touched
        notices = if (allowed.notices && !conditionCheck && FeatureFlags.get(service).proactive()) {
            (service.application as MikaApp).proactive.noticeSource()
        } else null,
        // Result push to the owner: only for phone UI main tasks where the user explicitly says "send it to my WeChat / Telegram / Discord / Slack"; the binding snapshot, re-check and same-text idempotence are all on the sender side
        channelOwner = if (allowed.channelOwner && !conditionCheck && explicitOwnerChannelRequest(goal)) {
            AndroidChannelOwnerPort(service.application as MikaApp, key)
        } else null,
        mcpServers = mcpEndpoints(),
        // General search is offered only when the user explicitly configured and enabled it; otherwise browser search is still used.
        webSearch = searchSettings.service(),
        // Reading web pages without opening the browser: always given (fetched directly); when Ollama is chosen for web search, it fetches through Ollama first
        webFetch = searchSettings.fetch(),
        // Root tools are registered only on a rooted phone where the user turned on "Allow Mika to run root commands" (not given to subtasks or condition checks)
        root = phoneServices.shellManager.root.takeIf { !conditionCheck && it.commandsAllowed() }
            ?.let { r -> RootCommands(RootShell::su, r::commandsAllowed) { a -> if (a == null) r.suGone() else r.commandsDenied(a) } },
        // Viewing/operating Mika itself; when the switch is off only the read-only status is given
        self = selfPort,
        selfOperate = selfPort?.takeIf { FeatureFlags.get(service).selfOperate() },
        pluginTools = pluginTools, pluginScriptRunner = pluginRunner,
        pluginArgsDir = java.io.File(service.cacheDir, "plugin-args"),
        miniapps = miniApps)
    dispatcher = tools
    tools.manualControl = manualControl
    manualTargetNow = target@{
        if (stopPressed || job?.isActive != true || takeover?.handedOver == true) return@target null
        val frame = runState._frames.value ?: return@target null
        if (dispatcher?.surface == WEB) {
            val stack = webStack ?: return@target null
            val tab = stack.pool.current(key) ?: return@target null
            if (!runState._webOpen.value || stack.handedOver || stack.onBorrowedTab) return@target null
            TaskRun.ManualTarget(stack.screen, "web:${tab.id}", frame.width, frame.height, stack.host.width, stack.host.height)
        } else {
            val p = phone ?: return@target null
            val display = p.display.current ?: return@target null
            if (runState._webOpen.value || !a.previewAllowed()) return@target null
            TaskRun.ManualTarget(accessedPhone, "phone:${display.displayId}", frame.width, frame.height, display.width, display.height)
        }
    }
    side.launch { manualControl.state.collect { loop?.state?.value?.let(::publish) } }
    return RunTools(runApproval, promptHook, tools)
}
