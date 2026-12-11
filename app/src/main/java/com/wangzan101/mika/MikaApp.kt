// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika

import com.wangzan101.mika.diag.MikaLog
import android.app.Application
import android.content.ComponentCallbacks2
import android.net.Uri
import android.util.Log
import com.wangzan101.mika.R
import com.wangzan101.mika.voice.ondevice.OnDeviceEngines
import com.wangzan101.mika.cap.phone.PhoneServices
import com.wangzan101.mika.cap.sandbox.AndroidSandbox
import com.wangzan101.mika.cap.sandbox.AttachmentLimits
import com.wangzan101.mika.cap.sandbox.Attachments
import com.wangzan101.mika.cap.sandbox.RuntimePreparer
import com.wangzan101.mika.cap.sandbox.SandboxDirs
import com.wangzan101.mika.cap.sandbox.SandboxOwner
import com.wangzan101.mika.cap.sandbox.SandboxState
import com.wangzan101.mika.cap.sandbox.ShareExporter
import com.wangzan101.mika.cap.sandbox.SkillsSync
import com.wangzan101.mika.cap.sandbox.WorkspaceKey
import com.wangzan101.mika.cap.web.SiteRegistry
import com.wangzan101.mika.cap.web.WebFiles
import com.wangzan101.mika.cap.web.WebOwner
import com.wangzan101.mika.cap.web.cdp.WebDevtools
import com.wangzan101.mika.capsule.AppForeground
import com.wangzan101.mika.capsule.CapsuleController
import com.wangzan101.mika.chat.AndroidBranchWorkspace
import com.wangzan101.mika.chat.AutoArchive
import com.wangzan101.mika.chat.ConversationDeleter
import com.wangzan101.mika.chat.ConversationStore
import com.wangzan101.mika.chat.CurrentChat
import com.wangzan101.mika.chat.ProjectDeleter
import com.wangzan101.mika.chat.ProjectEnvStore
import com.wangzan101.mika.chat.ProjectStore
import com.wangzan101.mika.chat.SharedDraftStore
import com.wangzan101.mika.chat.WorkspaceResolver
import com.wangzan101.mika.frontdesk.DeskRegistry
import com.wangzan101.mika.task.ConfirmationNotifier
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.cap.sandbox.SandboxStatus
import com.wangzan101.mika.core.run.Outbox
import com.wangzan101.mika.core.run.RunStore
import com.wangzan101.mika.core.model.usage.UsageLedger
import com.wangzan101.mika.core.workspace.SandboxTree
import com.wangzan101.mika.i18n.AppLanguage
import com.wangzan101.mika.i18n.ResourceTexts
import com.wangzan101.mika.i18n.UiText
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.memory.AppLearningActions
import com.wangzan101.mika.memory.MemoryRuntime
import com.wangzan101.mika.record.DetailedTraces
import com.wangzan101.mika.knowledge.FileRouteStore
import com.wangzan101.mika.settings.ApprovalControl
import com.wangzan101.mika.settings.ApprovalStore
import com.wangzan101.mika.settings.FeatureFlags
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.settings.proactiveTarget
import com.wangzan101.mika.settings.proactiveTargeted
import com.wangzan101.mika.settings.ttsModel
import com.wangzan101.mika.task.FileChildRunStore
import com.wangzan101.mika.task.FileOutboxStore
import com.wangzan101.mika.task.FileRunStateStore
import com.wangzan101.mika.task.LocalChannel
import com.wangzan101.mika.task.RemoteTaskHub
import com.wangzan101.mika.task.ResourceScheduler
import com.wangzan101.mika.task.RunRecovery
import com.wangzan101.mika.task.TaskCenterState
import com.wangzan101.mika.task.TaskEnvironment
import com.wangzan101.mika.task.TaskRecovery
import com.wangzan101.mika.task.TaskService
import com.wangzan101.mika.task.TriggerOutcomes
import com.wangzan101.mika.task.TriggerRuntime
import com.wangzan101.mika.teach.TeachRuntime
import com.wangzan101.mika.chat.ui.AttachFiles
import com.wangzan101.mika.chat.ui.ChatCopy
import com.wangzan101.mika.chat.ui.ChatViewModel
import com.wangzan101.mika.chat.ui.TaskActions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * App container: services shared across the process are built once here and handed to the Android entry points (UI, services, broadcasts, providers) through their Owner interfaces;
 * the rest of the code gets them through constructor parameters. The helper process (HelperMain, ShellService) has no such object and uses none of these services.
 */
class MikaApp : Application(), WebOwner, SandboxOwner, TaskEnvironment.Owner, PhoneServices.Owner,
    MemoryRuntime.Owner, ProviderStore.Owner, FileRouteStore.Owner, TaskRecovery.Owner,
    com.wangzan101.mika.settings.VoiceSettings.Owner {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** A scope that outlives pages: wrap-up work that must finish after a page is destroyed (such as writing back the call transcript) goes here. */
    val appScope: CoroutineScope get() = scope

    /** Phone capability services: the built-in helper, the shared shell connection, pairing, the "Open settings" hints. */
    override val phone: PhoneServices by lazy { PhoneServices(this) }

    /** DevTools session entry point for web tabs: one per process; when it can't connect, the built-in helper connects on its behalf. */
    override val webDevtools: WebDevtools by lazy { WebDevtools(phone.hub::openDevtoolsSocket) }

    /** Cap on the total number of tabs, shared by the tab pools of all tasks. */
    val resources = ResourceScheduler()
    val detailedTraces by lazy { DetailedTraces(this) }

    val remoteTasks by lazy { RemoteTaskHub(this) }
    internal fun workflowInterrupted(attemptId: String) {
        scope.launch(Dispatchers.IO) { workflows.complete(attemptId, false, "", "interrupted") }
    }
    /** The user had paused Mika by the time this step reached the task service: record a failure, the workflow stops at pending, and the user decides after resuming. */
    internal fun workflowPaused(attemptId: String) {
        scope.launch(Dispatchers.IO) { workflows.complete(attemptId, false, "", com.wangzan101.mika.core.run.PauseFlag.REASON) }
    }
    val workflows by lazy {
        com.wangzan101.mika.workflow.WorkflowRuntime(
            com.wangzan101.mika.workflow.WorkflowStore(
                java.io.File(filesDir, com.wangzan101.mika.workflow.WorkflowStore.FILE),
                com.wangzan101.mika.settings.KeystoreKeyCipher("mika-workflows"),
            ),
            com.wangzan101.mika.settings.MikaPause.get(this),
        ) { dispatch -> TaskService.startWorkflow(this, dispatch.attemptId) }
    }


    /** Calls: the settings page handles the switch and credentials; CallRuntime hosts the local state and realtime voice, and AndroidPhoneCallPort is the tool entry point handed to the model. */
    private val callRuntime = lazy { com.wangzan101.mika.calls.CallRuntime(this) }
    val calls by callRuntime
    internal val runningCalls get() = if (callRuntime.isInitialized()) calls else null
    val callPort by lazy { com.wangzan101.mika.calls.AndroidPhoneCallPort(calls) }

    /** App-side implementation of the phone data tools (SMS, call log, contacts, calendar, health, settings...). */
    val phoneData by lazy {
        val phone = com.wangzan101.mika.cap.phone.PhoneServices.of(this)
        com.wangzan101.mika.cap.phonedata.AndroidPhoneData(this, { phone.shellManager.commandRunner }, { phone.hub.shell.value })
    }

    /** Conversations and running tasks read by the web console; read-only, not involved in running tasks. */
    val remoteCompanion by lazy {
        com.wangzan101.mika.chat.RemoteConversationReader(conversations) { taskState.runs.value }
    }

    /** WeChat channel: credentials, listener and channel adapter, one per process; tasks are still run by TaskService. */
    val wechat by lazy {
        com.wangzan101.mika.wechat.WechatRuntime(this,
            com.wangzan101.mika.wechat.WechatStore(java.io.File(filesDir, "wechat"),
                com.wangzan101.mika.settings.KeystoreKeyCipher("mika-wechat-account")))
    }

    /** Telegram Bot channel: encrypted token, long-polling monitor, and Channel adapter. */
    val telegram by lazy {
        com.wangzan101.mika.telegram.TelegramRuntime(this,
            com.wangzan101.mika.telegram.TelegramStore(java.io.File(filesDir, "telegram"),
                com.wangzan101.mika.settings.KeystoreKeyCipher("mika-telegram-account")))
    }

    /** Discord channel: Bot Token, Gateway listener and channel adapter; tasks are still run by TaskService. */
    val discord by lazy { com.wangzan101.mika.discord.DiscordRuntime(this) }

    /** Slack channel: Bot/App Token, Socket Mode listener and channel adapter; tasks are still run by TaskService. */
    val slack by lazy { com.wangzan101.mika.slack.SlackRuntime(this) }

    /**
     * Remote channel registry: finding a channel by id, asking whether it may unlock, starting at launch and stopping on a full quit all go through here.
     * To add a channel, add one line here (plus one line each for the settings entry point, the service in the manifest and the encrypted file in the backup list).
     */
    val channels by lazy {
        com.wangzan101.mika.channel.RemoteChannels(listOf(
            com.wangzan101.mika.channel.RemoteChannel(com.wangzan101.mika.wechat.WechatChannel.ID) { wechat },
            com.wangzan101.mika.channel.RemoteChannel(com.wangzan101.mika.telegram.TelegramChannel.ID) { telegram },
            com.wangzan101.mika.channel.RemoteChannel(com.wangzan101.mika.discord.DiscordChannel.ID) { discord },
            com.wangzan101.mika.channel.RemoteChannel(com.wangzan101.mika.slack.SlackChannel.ID) { slack },
        ))
    }

    /** Main-screen wake/unlock authorized on this phone; the computer connection and unattended scheduled tasks share the same deterministic flow. */
    val deviceAccess by lazy { com.wangzan101.mika.device.AndroidDeviceAccess(this) { phone.hub.shell.value } }

    /**
     * Computer connection (MCP): switch, access token (stored encrypted like provider keys), listener. The local network kind is off by default;
     * the USB kind is turned on by the computer via adb and only lasts until this shutdown (the boot number is the same as what `settings get global boot_count` reads in the shell).
     */
    val mcp by lazy {
        val settingsDir = java.io.File(filesDir, "settings")
        val settings = com.wangzan101.mika.settings.McpSettings(settingsDir, com.wangzan101.mika.settings.KeystoreKeyCipher("mika-mcp-token"),
            migrateTaskOwner = { remoteTasks.migrateOwner(it, com.wangzan101.mika.core.remote.RemoteOwnership.NETWORK) })
        val history = com.wangzan101.mika.task.PhoneHistory(conversations, com.wangzan101.mika.record.RunStore(this), detailedTraces.store,
            allowed = { settings.historyEnabled.value }, live = { remoteTasks.list(100) })
        com.wangzan101.mika.mcp.McpRuntime(this, settings,
            com.wangzan101.mika.settings.McpUsbSettings(settingsDir,
                bootId = { android.provider.Settings.Global.getString(contentResolver, android.provider.Settings.Global.BOOT_COUNT) ?: "null" },
                infoFile = { getExternalFilesDir(null)?.let { java.io.File(it, com.wangzan101.mika.core.mcp.McpUsb.INFO_FILE) } },
                migrateTaskOwner = { remoteTasks.migrateOwner(it, com.wangzan101.mika.core.remote.RemoteOwnership.USB) }),
            remoteTasks, deviceAccess,
            com.wangzan101.mika.settings.RelaySettings(settingsDir, com.wangzan101.mika.settings.KeystoreKeyCipher("mika-remote-relay")),
            history, callPort, remoteCompanion)
    }
    val childRuns by lazy { FileChildRunStore(java.io.File(filesDir, "children-v3.json")) }

    /** Settings of external MCP servers (separate from the inbound settings of "Connect a computer"). */
    val mcpServers by lazy {
        com.wangzan101.mika.settings.McpServerStore(
            java.io.File(filesDir, "settings"),
            com.wangzan101.mika.settings.KeystoreKeyCipher("mika-mcp-servers"),
            stdio = com.wangzan101.mika.core.cap.mcp.McpStdioLauncher { workspace, argv, environment ->
                val process = AndroidSandbox(this, SandboxState.get(this)).openProcess(workspace, argv, null, environment)
                object : com.wangzan101.mika.core.cap.mcp.McpStdioProcess {
                    override val stdin get() = process.stdin
                    override val stdout get() = process.stdout
                    override val stderr get() = process.stderr
                    override fun close() = process.close()
                }
            },
            catalog = com.wangzan101.mika.settings.McpCatalogAssets.load(this),
            packageProvisioner = com.wangzan101.mika.mcp.McpPackageManager(AndroidSandbox(this, SandboxState.get(this))),
        )
    }
    /** Installed plugins: zip install, enable/disable and read-only skills; each task gets a fixed snapshot of the skill directory when it starts. */
    val plugins by lazy {
        com.wangzan101.mika.plugin.PluginRegistry(filesDir, scope,
            log = { msg, e -> MikaLog.w("MikaPlugin", msg, e) })
    }

    /** Personas: named custom prompt layers, stored in the settings directory; not encrypted, no keys in them. */
    val personas by lazy { com.wangzan101.mika.settings.PersonaStore(java.io.File(filesDir, "settings")) }
    override val tabBudget get() = resources.tabBudget

    /** The page that keeps running in the background after the task ends; when it is closed, the reason is recorded in that turn of the source conversation (the chat screen shows "Background page closed" under that turn). */
    override val pageKeeper: com.wangzan101.mika.cap.web.PageKeeper by lazy {
        com.wangzan101.mika.cap.web.PageKeeper(this, tabBudget).also { k ->
            k.onClosed = { p, reason ->
                p.runId?.let { runId ->
                    scope.launch(Dispatchers.IO) {
                        runCatching { conversations.updateTurn(p.conversationId, runId) { it.copy(keptPageClosed = reason.wire) } }
                            .onFailure { MikaLog.w("MikaApp", "could not note the kept page closing", it) }
                    }
                }
            }
        }
    }

    /** Memory, personal skills, switches and result card hints. */
    override val memory: MemoryRuntime by lazy { MemoryRuntime(this) }

    /** Token usage ledger on this phone: every call of every model built from the model configuration is recorded here. */
    val usage: UsageLedger by lazy { UsageLedger(java.io.File(filesDir, "usage-v1.json")) }

    /** Model configuration and keys; every model built is wrapped with metering and recorded to [usage]. */
    override val providers: ProviderStore by lazy {
        ProviderStore.create(this, usage, "Mika/${BuildConfig.VERSION_NAME}", usage::providerTokensToday,
            proactiveUsage = usage::proactiveTokensToday, proactiveLimit = { FeatureFlags.get(this).proactiveDailyTokenBudget() },
            proactiveCalls = usage::proactiveCallsToday,
            externalConfigReferences = {
                conversations.referencedModelConfigIds() +
                    com.wangzan101.mika.voice.model.VoiceModelEnvironment.referencedThinkConfigIds(this)
            },
        ).also { store ->
            voiceSettings.reconcileTtsChoice(store)
            scope.launch(Dispatchers.Main.immediate) {
                store.providers.collect { voiceSettings.reconcileTtsChoice(store) }
            }
        }
    }

    /** Speech-to-text choice: one per process, so the composer sees a change on the settings page right away (two instances would not see each other's set). */
    val speech: com.wangzan101.mika.voice.SpeechSettings by lazy { com.wangzan101.mika.voice.SpeechSettings.get(this) }

    /** Voice input entry point, shared by the composer and the floating capsule. */
    val voice: com.wangzan101.mika.voice.VoiceInput by lazy { com.wangzan101.mika.voice.VoiceInput(this, speech, providers) }

    /** Sign in with ChatGPT: runs in the app scope, with a foreground service keeping the process alive meanwhile (see [com.wangzan101.mika.settings.ChatGptSignIns]). */
    val chatGptSignIn by lazy {
        com.wangzan101.mika.settings.ChatGptSignIns(scope,
            keepAlive = { com.wangzan101.mika.settings.ChatGptSignInService.start(this) },
            log = { msg, e -> MikaLog.w("MikaChatGpt", msg, e) })
    }

    /** Learned routes. */
    override val routes: FileRouteStore by lazy { FileRouteStore.create(this) }

    /** Recovery of system changes left behind after an abnormal exit; running tasks are registered here. */
    override val taskRecovery: TaskRecovery by lazy { TaskRecovery(this, phone.sharedShell) }

    /** Run ledger and delivery ledger: one per process, shared by the task service and recovery at startup (the same file can't have two instances). */
    val runStore: RunStore by lazy { FileRunStateStore(java.io.File(filesDir, "runs-v3.json")) }
    // When the delivery ledger is trimmed, keep the receipts that the aftercare of runs not yet settled needs to check (see RunRecovery.receiptsToKeep)
    val outbox: Outbox by lazy {
        Outbox(FileOutboxStore(java.io.File(filesDir, "outbox-v3.json"), kept = { RunRecovery.receiptsToKeep(runStore.all()) }))
    }

    /** Persistent queue of the next task in the same conversation: tasks the user explicitly queued and steer messages that fell back to it are both here; shared by the task service and the UI. */
    val followUpQueue: com.wangzan101.mika.task.FollowUpQueue by lazy {
        com.wangzan101.mika.task.FollowUpQueue(
            com.wangzan101.mika.task.FileFollowUpQueueStore(java.io.File(filesDir, "followups-v1.json")),
        )
    }

    /** Aftercare of unfinished runs (mark interrupted, deliver late, notify): done only once per process; both app startup and task service startup call it. */
    val runRecovery: RunRecovery by lazy {
        val app = this
        fun localChannel(scheduled: Boolean) = LocalChannel { _, delivery ->
            TaskService.ensureChannels(app)
            TaskService.notifyDelivery(app, delivery, TaskService.nextResultId(), scheduled)
        }
        val local = localChannel(scheduled = false)
        val labels = com.wangzan101.mika.ui.ToolLabels()
        RunRecovery(runStore, outbox, { id -> if (id == LocalChannel.ID) local else channels.channelFor(id) }, object : TriggerOutcomes {
            override fun interrupted(key: String, reason: String) = TriggerRuntime.interrupted(app, key, reason)
            override fun delivered(key: String) = TriggerRuntime.delivered(app, key)
            override fun actionFailed(key: String, reason: String) = TriggerRuntime.actionFailed(app, key, reason)
        }, conversations, scope, records = com.wangzan101.mika.record.RunStore(app).reader(), label = labels::label,
            appLabel = { com.wangzan101.mika.task.ConfirmationNotifier.appLabel(app, it) },
            languageTag = { com.wangzan101.mika.i18n.AppLanguage.resolved(app).tag },
            scheduledLocalChannel = localChannel(scheduled = true),
            // The "Needs you" notifications a task in the previous process posted while waiting for the user: the task is gone, so clear them too
            clearStaleNotices = { TaskService.clearStaleAttention(app) })
    }

    /** Site registry (websites signed in to and the like): shared by the settings page and the tab pool. */
    override val webSites: SiteRegistry by lazy { SiteRegistry(java.io.File(filesDir, "web")) }

    /** Tree lock of `files/sandbox/`: installs, resets, commands, downloads and attachments all write under its permission. */
    override val sandboxTree = SandboxTree()

    /** What the task gets from the app: model source, evaluation hooks, the screen image switch. */
    override val tasks = TaskEnvironment()

    /** Sandbox state: updated by the install service; the settings page and the agent see the same one. */
    override val sandboxState: SandboxState by lazy { SandboxState(this) }

    /** Conversation records: one per process, shared by the task service, the chat UI and the buttons of result cards. */
    val conversations: ConversationStore by lazy { ConversationStore(this) }

    /**
     * Requests from a call not answered yet: the question is written into the conversation it belongs to, and the owner answers in the conversation or in the notification; whichever comes first counts.
     * Writing to the conversation runs on a separate IO lane, so questions and answers are persisted to disk in order.
     */
    val ownerQuestions: com.wangzan101.mika.calls.OwnerQuestions by lazy {
        val io = kotlinx.coroutines.Dispatchers.IO.limitedParallelism(1)
        com.wangzan101.mika.calls.OwnerQuestions(
            write = { id, turn -> scope.launch(io) { runCatching { conversations.append(id, turn) } } },
            askedLine = { question, notified ->
                tr(R.string.calls_owner_ask_line, question) + if (notified) "" else "\n" + tr(R.string.calls_owner_ask_notify_off)
            },
            answeredLine = { tr(R.string.calls_owner_ask_answered) },
            withdrawnLine = { tr(R.string.calls_owner_ask_withdrawn) },
        )
    }

    /** Project definitions: one per process. */
    val projects: ProjectStore by lazy { ProjectStore(this) }

    /** Project-level environment variables (encrypted): every command run in the project workspace gets them. */
    val projectEnv: ProjectEnvStore by lazy {
        ProjectEnvStore(
            java.io.File(filesDir, ProjectEnvStore.DIRECTORY),
            com.wangzan101.mika.settings.KeystoreKeyCipher(ProjectEnvStore.KEY_ALIAS),
        )
    }

    /** Environment variables that come with sandbox workspace [wire]: a project workspace gets the project's, a conversation's own workspace has none. */
    fun workspaceEnv(wire: String): Map<String, String> =
        (WorkspaceKey.parse(wire) as? WorkspaceKey.Project)?.let { projectEnv.get(it.id) }.orEmpty()

    /** Resolver from conversation ID to workspace (does not depend on [chat], to avoid a lazy cycle). */
    val workspaceResolver: WorkspaceResolver by lazy { WorkspaceResolver(conversations, projects) }

    /** Draft from a system share that has not been sent yet, with private copies of its attachments. */
    val sharedDrafts: SharedDraftStore by lazy { SharedDraftStore(java.io.File(filesDir, "shared-drafts")) }

    /** Terminals the user opens (per workspace): entered only from the UI, never handed to any task, and no run records are written. */
    val terminals: com.wangzan101.mika.terminal.TerminalHub by lazy {
        com.wangzan101.mika.terminal.TerminalHub(this, conversations, projects)
    }

    /** Delete a project: stop the current tasks of its conversations, delete the conversations in the project and the project definition, and clear the shared workspace `p-<id>`. */
    val projectDeleter: ProjectDeleter by lazy {
        val app = this
        ProjectDeleter(
            projects, conversations, taskState.activeConversations,
            cancelTasks = { id -> taskState.runs.value.filter { it.conversationId == id }.forEach { TaskService.cancel(app, it.key) } },
            schedulesOf = { id -> TriggerRuntime.list(app).filter { it.threadId == id }.map { it.id } },
            deleteProjectWorkspace = { pid -> SandboxDirs(app).deleteWorkspace(WorkspaceKey.Project(pid)) },
            forgetRemoteTasks = { id ->
                if (com.wangzan101.mika.core.remote.RemoteTaskService.isConversation(id)) remoteTasks.forget(id)
            },
            onDeleted = { pid, ids ->
                val imports = com.wangzan101.mika.task.DeviceImportStore.get(app)
                imports.removeWorkspace(WorkspaceKey.Project(pid).wire)
                ids.forEach(imports::removeConversation)
                projectEnv.delete(pid)
            },
        )
    }

    private val deskRegistry = lazy { DeskRegistry(this) }

    /** One resident front desk per conversation: the chat screen, voice calls and other entry points get the same front desk, its tool executor and its background here. */
    val desks: DeskRegistry by deskRegistry

    /**
     * Asked by the task service: when run runKey wraps up with end, is a front desk following this run that will tell the outcome (see [DeskRegistry.reportsEnding]);
     * if so, the task no longer sends "Task done" itself. When no front desk has been built yet, none is built just for this question.
     */
    val deskReportsEnding: (runKey: String, end: TaskState) -> Boolean =
        { runKey, end -> deskRegistry.isInitialized() && desks.reportsEnding(runKey, end) }

    /** Delete a conversation (long press in the sidebar): stop its current task and delete its workspace (conversations of the same project keep the shared workspace); scheduled tasks are kept. */
    val conversationDeleter: ConversationDeleter by lazy {
        val app = this
        ConversationDeleter(
            conversations, taskState.activeConversations,
            forgetRemoteTasks = { id ->
                if (com.wangzan101.mika.core.remote.RemoteTaskService.isConversation(id)) remoteTasks.forget(id)
            },
            cancelTasks = { id -> taskState.runs.value.filter { it.conversationId == id }.forEach { TaskService.cancel(app, it.key) } },
            schedulesOf = { id -> TriggerRuntime.list(app).filter { it.threadId == id }.map { it.id } },
            deleteWorkspace = { id ->
                // The workspace holds attachments, screens the user sent and files the task wrote; commands in the sandbox can reach it, so deletion is mutually exclusive with commands, imports and resets
                SandboxDirs(app).deleteWorkspace(WorkspaceKey.Conversation(id))
            },
            isSharedWorkspace = { id -> workspaceResolver.isShared(id) },
            onDeleted = { id -> com.wangzan101.mika.task.DeviceImportStore.get(app).removeConversation(id) },
        )
    }

    /** Screens sent by the user (stored in the workspace along with their own conversation). */
    val userScreens: com.wangzan101.mika.chat.UserScreenFiles by lazy { com.wangzan101.mika.chat.UserScreenFiles(this) }

    /** Global Ask / Autonomous: one per process, shared by the settings page and all tasks. */
    val approvals: ApprovalStore by lazy { ApprovalStore(java.io.File(filesDir, "approvals.json")) }

    val appAccess: com.wangzan101.mika.settings.AppAccessStore by lazy {
        com.wangzan101.mika.settings.AppAccessStore(java.io.File(filesDir, "app-access.json"))
    }

    // Must be declared before [proactive]: delegates are taken in declaration order at construction
    private val proactiveLazy = lazy {
        com.wangzan101.mika.proactive.ProactiveRuntime.create(this,
            { com.wangzan101.mika.proactive.AppGate.of(appAccess.current()) },
            appAccess.state.map { com.wangzan101.mika.proactive.AppGate.of(it) }.distinctUntilChanged(),
            com.wangzan101.mika.proactive.TriageHooks(
            target = { providers.proactiveTarget() }, model = { call -> providers.proactiveTargeted(call) },
            tokensToday = { usage.proactiveTokensToday() }, callsToday = { usage.proactiveCallsToday() },
            usageVersion = { usage.version }, busy = taskState.busy,
        ),
            // While a mini app's notification data source is on, the listener must stay connected (also when Proactive is off and when the screen is locked)
            keepBound = { com.wangzan101.mika.miniapp.NoticeFeedListener.keepBound(this) },
        ) { phone.shellManager.commandRunner }
    }

    /** Proactive: notification allow list, listener and local inbox. */
    val proactive by proactiveLazy

    /** Whether [proactive] has been built. When Proactive is off and it hasn't been built yet, the notification listener does not build it just for a notification data source. */
    val proactiveCreated: Boolean get() = proactiveLazy.isInitialized()

    /** Recommended tasks on the home page. When the file does not exist yet, the UI initializes it once with the built-in examples in the current language. */
    val recommendedTasks: com.wangzan101.mika.settings.RecommendedTaskStore by lazy {
        com.wangzan101.mika.settings.RecommendedTaskStore(java.io.File(filesDir, com.wangzan101.mika.settings.RecommendedTaskStore.FILE))
    }

    val savedChecklists by lazy {
        com.wangzan101.mika.chat.SavedChecklistStore(
            java.io.File(filesDir, com.wangzan101.mika.chat.SavedChecklistStore.FILE),
            com.wangzan101.mika.settings.KeystoreKeyCipher("mika-saved-checklists"),
        )
    }

    /** Global Ask / Autonomous and each task's own setting; "Autonomous mode" in developer options changes it through this. */
    val approvalControl: ApprovalControl by lazy { ApprovalControl(approvals) }

    /** Each Run's queue and display state follow the app process; when the Service is recreated it keeps using the same one. */
    val taskState: TaskCenterState by lazy {
        TaskCenterState(getSystemService(android.app.ActivityManager::class.java).isLowRamDevice)
    }

    /** Long-lived personal main conversation and its independent tasks, held by the process. */
    val personal by lazy { com.wangzan101.mika.personal.PersonalRuntime(this) }

    /** Whether Mika's own UI is visible right now. */
    val foreground = AppForeground()

    /** In-process UI requests from self-operation (open a Mika page/file); sent by the task service, handled by MainActivity. */
    val selfUi = com.wangzan101.mika.self.SelfUi()

    /** Update mirrors: the user can add, delete, edit and reorder them; checking for updates and downloading both follow it, with the official GitHub always as the last resort. */
    val updateMirrors: com.wangzan101.mika.about.UpdateMirrorStore by lazy {
        com.wangzan101.mika.about.UpdateMirrorStore(java.io.File(filesDir, com.wangzan101.mika.about.UpdateMirrorStore.FILE))
    }

    /** Update check: the new version found follows the process; the red dots in the sidebar, on the settings home and on the About page look at the same one. */
    val updates: com.wangzan101.mika.about.UpdateChecker by lazy {
        com.wangzan101.mika.about.UpdateChecker(java.io.File(filesDir, "update-v1.json"), BuildConfig.VERSION_NAME,
            mirrorSettings = updateMirrors::snapshot,
            deviceAbis = android.os.Build.SUPPORTED_ABIS.toList())
    }

    internal val apkUpdater by lazy {
        com.wangzan101.mika.about.ApkUpdater(this, mirrorSettings = updateMirrors::snapshot)
    }
    internal val automaticUpdates by lazy { com.wangzan101.mika.about.AutomaticUpdates(this, apkUpdater) }

    /** The floating capsule that floats over other apps. */
    val capsule: CapsuleController by lazy { CapsuleController(this, taskState, foreground, resources.takeoverQueue) }

    /** Mika's own read-aloud player: one for the whole process, shared by "Read aloud" in chat and the test on the settings page. */
    val voicePlayer by lazy { com.wangzan101.mika.voice.VoicePlayer(this) }
    override val voiceSettings by lazy {
        com.wangzan101.mika.settings.VoiceSettings(getSharedPreferences(FeatureFlags.PREFS, MODE_PRIVATE))
    }

    /** Play an audio clip from the workspace (a generated result); does nothing when it can't be read. */
    private suspend fun playWorkspaceAudio(conversationId: String, path: String) {
        val prefix = com.wangzan101.mika.core.workspace.SandboxPaths.WORKSPACE + "/"
        if (!path.startsWith(prefix)) return
        val rel = path.removePrefix(prefix)
        if (rel.isEmpty() || rel.split('/').any { it.isEmpty() || it == "." || it == ".." }) return
        val dirs = com.wangzan101.mika.cap.sandbox.SandboxDirs(this)
        val key = workspaceResolver.resolve(conversationId)
        val bytes = dirs.tree.shared {
            dirs.gate.openRead(dirs.workspace(key), rel).use { g ->
                if (g.size > 20L * 1024 * 1024) null else g.read(0, g.size.toInt())
            }
        } ?: return
        val mime = android.webkit.MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(path.substringAfterLast('.', "").lowercase())
            ?.takeIf { it.startsWith("audio/") } ?: "audio/wav"
        voicePlayer.play(bytes, mime)
    }

    /** Synthesize a sentence and play it on this phone; skipped when turned off or not configured, and failures are handed to the chat screen to show. */
    internal suspend fun speak(
        text: String,
        synthesize: suspend (String) -> Unit = { words ->
            val voiceModels = com.wangzan101.mika.voice.model.VoiceModelEnvironment.get(this)
            if (voiceModels.tts.migrated) {
                com.wangzan101.mika.media.readAloudMigrated(
                    words,
                    voiceSettings,
                    this,
                    voiceModels.tts,
                    play = { model, requests, streaming -> voicePlayer.playRequests(model, requests, streaming) },
                )
            } else {
                com.wangzan101.mika.media.readAloud(
                    words,
                    voiceSettings,
                    model = { choice, caps -> ProviderStore.get(this).ttsModel(choice, caps) },
                    play = { model, requests, streaming -> voicePlayer.playRequests(model, requests, streaming) },
                )
            }
        },
    ) = synthesize(text)

    /**
     * Open a video from the workspace in the system player: it is copied through the gate into a transit area in the cache and handed out from there; the workspace itself is not exposed.
     * The transit area keeps only the most recent copy (the previous one is deleted when another clip is played), and the rest are cleared at startup.
     */
    private suspend fun playWorkspaceVideo(conversationId: String, path: String) {
        val dirs = com.wangzan101.mika.cap.sandbox.SandboxDirs(this)
        val root = java.io.File(cacheDir, VIDEO_PLAY_DIR)
        val staging = com.wangzan101.mika.cap.web.UploadStaging(
            root,
            dirs.gate,
            maxFileBytes = com.wangzan101.mika.media.AndroidVideoPort.MAX_BYTES,
            maxTotalBytes = com.wangzan101.mika.media.AndroidVideoPort.MAX_BYTES,
        )
        val staged = dirs.tree.shared {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                root.listFiles()?.forEach { it.deleteRecursively() }
                staging.stage(dirs.workspace(workspaceResolver.resolve(conversationId)), listOf(path))
            }
        }
        val file = (staged as? com.wangzan101.mika.cap.web.UploadStaging.Result.Ok)?.staged?.files?.firstOrNull() ?: return
        val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.videoplay", file)
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW)
            .setDataAndType(uri, "video/*")
            .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(intent) }
    }

    /** Take the first frame of a workspace video as the chat card cover (decoded directly on the gate handle, without copying the video); null when it can't be read. */
    private suspend fun videoPoster(conversationId: String, path: String): android.graphics.Bitmap? =
        com.wangzan101.mika.media.AndroidVideoPort(this, conversationId).poster(path, maxSide = 320)

    /** Human demonstration. Built in onCreate; accessibility events before that are not captured. */
    lateinit var teach: TeachRuntime
        private set
    val teachReady: Boolean get() = ::teach.isInitialized

    /** The chat screen state follows the process: when the UI is closed and opened again, the steps of the running task are still there. */
    val chat: ChatViewModel by lazy {
        val app = this
        ChatViewModel(
            CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            taskState.state,
            taskState.takeoverStage,
            object : TaskActions {
                override fun start(goal: String, conversationId: String) = TaskService.start(app, goal, conversationId)
                override fun steer(conversationId: String, messageId: String, text: String) = TaskService.start(app, text, conversationId, messageId)
                override fun enqueueFollowUp(conversationId: String, messageId: String, text: String, startIfIdle: Boolean) =
                    TaskService.enqueueFollowUp(app, conversationId, messageId, text, startIfIdle = startIfIdle)
                override fun cancelFollowUp(conversationId: String, messageId: String): Boolean =
                    app.followUpQueue.cancel(messageId) != null
                override fun drainFollowUps(conversationId: String) = TaskService.drainFollowUps(app, conversationId)
                override fun withdrawSteer(conversationId: String, messageId: String) = taskState.run(conversationId)?.withdrawSteer(messageId) ?: false
                override fun cancel() = TaskService.cancel(app)
                override fun resume() = TaskService.resume(app)
                override fun takeOver() = TaskService.takeOver(app)
                override fun handBack() = TaskService.handBack(app)
                override fun finishedMyself() = TaskService.finishedMyself(app)
                override fun skip() = TaskService.skip(app)
                override fun answer(text: String) = TaskService.answer(app, text)
                override fun approve(key: Int) = TaskService.approve(app, key)
                override fun approveForTask(key: Int) = TaskService.approveForTask(app, key)
                override fun decline(key: Int) = TaskService.decline(app, key)
                override fun show(conversationId: String) = taskState.show(conversationId)

                // Switch to the ID of that conversation's task at the moment of the press: if the conversation is switched or that task changes afterwards, the action still won't land on another task
                private fun key(conversationId: String) = taskState.run(conversationId)?.key
                override fun cancelIn(conversationId: String) { key(conversationId)?.let { TaskService.cancel(app, it) } }
                override fun resumeIn(conversationId: String) { key(conversationId)?.let { TaskService.resume(app, it) } }
                override fun takeOverIn(conversationId: String) { key(conversationId)?.let { TaskService.takeOver(app, runKey = it) } }
                override fun handBackIn(conversationId: String) { key(conversationId)?.let { TaskService.handBack(app, runKey = it) } }
                override fun finishedMyselfIn(conversationId: String) { key(conversationId)?.let { TaskService.finishedMyself(app, runKey = it) } }
                override fun skipIn(conversationId: String) { key(conversationId)?.let { TaskService.skip(app, runKey = it) } }
                override fun answerIn(conversationId: String, text: String) { key(conversationId)?.let { TaskService.answer(app, text, it) } }
                override fun approveIn(conversationId: String, key: Int) { key(conversationId)?.let { TaskService.approve(app, key, it) } }
                override fun approveForTaskIn(conversationId: String, key: Int) { key(conversationId)?.let { TaskService.approveForTask(app, key, it) } }
                override fun declineIn(conversationId: String, key: Int) { key(conversationId)?.let { TaskService.decline(app, key, it) } }
                override fun togglePipSoundIn(conversationId: String) { taskState.run(conversationId)?.togglePipSound() }
            },
            conversations,
            mainModels = com.wangzan101.mika.chat.ui.ProviderMainModelCatalog(providers),
            // While a call is waiting for the owner's reply, the next message in this conversation is the reply
            ownerAnswer = { id, text -> ownerQuestions.answerIn(id, text) },
            followUps = followUpQueue.changes,
            appLabel = { ConfirmationNotifier.appLabel(app, it) },
            // An app has been opened on the virtual display, or the built-in browser is in use: only then does picture-in-picture have something to show (a display that was only built empty does not count)
            screenOpen = tasks.previewOpen
                .stateIn(scope, SharingStarted.Eagerly, tasks.agentAppShown.value || tasks.webScreenOpen.value),
            endedRunId = taskState.endedRunId,
            // Take each conversation's own task, not the one the service exposes (with parallel tasks that one is another task being shown)
            liveRunId = { taskState.run(it)?.runId?.value },
            endedRunIds = taskState.endedRunIds,
            shownTask = taskState.shownTask,
            activeConversations = taskState.activeConversations,
            // The line shown to people (see TaskRun.shownGoal): a data source Run shows its name, a condition check shows the condition text, others show goal
            runGoal = { taskState.run(it)?.shownGoal },
            runState = { taskState.run(it)?.state },
            runStage = { taskState.run(it)?.takeoverStage },
            runNotes = memory.notes,
            learning = AppLearningActions(app, memory),
            memoryItems = memory.items(),
            // Attachments go into the conversation's workspace and don't need the runtime environment to be ready: offer the attachment button whenever the device supports it
            sandboxReady = SandboxState.get(app).status.map { it !is SandboxStatus.Unsupported }
                .stateIn(scope, SharingStarted.Eagerly, SandboxState.get(app).status.value !is SandboxStatus.Unsupported),
            sharedFiles = taskState.sharedFiles,
            generatedAudios = taskState.audios,
            generatedVideos = taskState.videos,
            generatedMiniApps = taskState.miniapps,
            playAudio = { id, path -> playWorkspaceAudio(id, path) },
            generatedPhotos = taskState.photos,
            playVideo = { id, path -> playWorkspaceVideo(id, path) },
            videoPosterLoader = { id, path -> videoPoster(id, path) },
            activities = taskState.activities,
            steers = taskState.steers,
            summarizing = taskState.summarizing,
            importAttachments = { id, uris ->
                val sandbox = AndroidSandbox(app, SandboxState.get(app))
                val dirs = SandboxDirs(app)
                val key = workspaceResolver.resolve(id)
                val flags = FeatureFlags.get(app)
                Attachments.importInto(app, uris.map(Uri::parse), dirs.workspace(key), dirs.gate, dirs.tree,
                    freeBytes = sandbox::freeBytes, workspaceBytes = { sandbox.workspaceBytes(key) },
                    limits = AttachmentLimits(flags.attachmentMaxBytes(), flags.workspaceMaxBytes()))
            },
            describeAttachments = { uris -> AttachFiles.describe(app, uris) },
            deletionImpact = conversationDeleter::impact,
            removeConversation = { id -> followUpQueue.dropConversation(id); conversationDeleter.delete(id) },
            keptPage = pageKeeper.page,
            closeKept = { pageKeeper.close(com.wangzan101.mika.core.cap.web.KeptPageClose.User) },
            branchWorkspace = AndroidBranchWorkspace(app),
            // Append the "branch" suffix in the current UI language to the title; when the source title is too long, shorten it first and keep the suffix
            branchTitle = { base -> ChatCopy.branchTitle(base, tr(R.string.chat_branch_title_suffix)) },
            sharedDrafts = sharedDrafts,
            sharedDraftUri = { attachment ->
                sharedDrafts.attachmentFile(attachment.fileName)?.let { file ->
                    androidx.core.content.FileProvider.getUriForFile(
                        app, com.wangzan101.mika.chat.AttachFilesProvider.authority(app.packageName), file, attachment.name,
                    ).toString()
                }.orEmpty()
            },
            paused = com.wangzan101.mika.settings.MikaPause.get(app)::paused,
            onPausedBlocked = {
                android.widget.Toast.makeText(app, tr(R.string.pause_blocked_task), android.widget.Toast.LENGTH_LONG).show()
            },
            teaching = { teach.blocksTasks() },
            onTeachingBlocked = {
                android.widget.Toast.makeText(app, tr(R.string.teach_blocked_task), android.widget.Toast.LENGTH_LONG).show()
            },
            voiceReady = voiceSettings.state.map { it.enabled && it.choice != null }
                .stateIn(scope, SharingStarted.Eagerly, voiceSettings.state.value.enabled && voiceSettings.state.value.choice != null),
            autoRead = voiceSettings.state.map { it.enabled && it.autoRead }
                .stateIn(scope, SharingStarted.Eagerly, voiceSettings.state.value.let { it.enabled && it.autoRead }),
            voicePlayback = voicePlayer.state,
            speakText = { text -> speak(text) },
            stopVoice = { voicePlayer.stop() },
            voiceFailed = voicePlayer::fail,
            projectStore = projects,
            projectDeletionImpact = projectDeleter::impact,
            removeProject = { pid ->
                projectDeleter.memberConversationIds(pid).forEach(followUpQueue::dropConversation)
                projectDeleter.delete(pid)
            },
            workspaceResolver = workspaceResolver,
            // Chat goes through the front desk: shares this conversation's front desk and ledger with calls; null when no thinking model is configured, and sending then leads to settings
            desk = com.wangzan101.mika.chat.ui.DeskChatDeps(
                desk = { id -> desks.desk(id) },
                executor = { id, words -> desks.executor(id, words) },
                brain = { id, mainOverride ->
                    com.wangzan101.mika.frontdesk.deskModel(app,
                        com.wangzan101.mika.core.model.ModelSession.of(id), mainOverride,
                        conversations.runReasoningEffort(id))?.let { model ->
                        com.wangzan101.mika.core.frontdesk.LlmBrain(
                            model,
                            com.wangzan101.mika.core.frontdesk.DeskPrompt.user(
                                spoken = false, persona = com.wangzan101.mika.frontdesk.deskPersona(app),
                                toolIndex = com.wangzan101.mika.core.assembly.DeskToolIndex.text,
                            ),
                            com.wangzan101.mika.core.frontdesk.DeskTools.specs(com.wangzan101.mika.core.frontdesk.DeskToolSet.User)
                                .map(com.wangzan101.mika.core.frontdesk.LlmBrain::toolSpec),
                            background = desks.background(id),
                            log = { MikaLog.w("MikaDesk", it) },
                        )
                    }
                },
                // New conversations taken by the front desk don't get a title from the task side, so one is made here once from the first message; light model first, main model as the last resort, usage recorded on this conversation
                title = { id, first ->
                    kotlinx.coroutines.withContext(conversations.meter(id)) {
                        com.wangzan101.mika.chat.ConversationTitler.ensure(conversations, id, first, {
                            val session = com.wangzan101.mika.core.model.ModelSession.of(id)
                            val models = tasks.modelSnapshot(session = session, context = this@MikaApp,
                                mainOverride = conversations.settings(id).main)
                            listOfNotNull(models.oneShotLight, models.oneShotMain)
                        }, language = AppLanguage.resolved(this@MikaApp).tag)
                    }
                },
            ),
        )
    }

    /**
     * When system memory is tight, release the on-device recognition model (hundreds of MB) and load it again the next time it is used. The UI having just gone to the background (UI_HIDDEN) does not count as tight:
     * voice input in the floating capsule is still using it.
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW && level != ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            OnDeviceEngines.shared.release()
        }
    }

    override fun onCreate() {
        super.onCreate()
        // Cold start metrics: the time of each step on the main thread, recorded into diagnostics when done (see StartupTimer)
        val t = com.wangzan101.mika.diag.StartupTimer()
        // Installed first, so errors in later startup work are recorded too; also records the previous exit the system noted (ANR, native crash, low memory) and counts whether it is crashing repeatedly
        t.step("log init") { MikaLog.init(filesDir) }
        t.step("crash guard") { com.wangzan101.mika.diag.CrashGuard.install(this) }
        // Write the ring log to disk periodically (nothing is written when there is nothing new)
        scope.launch(Dispatchers.IO) {
            while (true) {
                kotlinx.coroutines.delay(LOG_FLUSH_MS)
                MikaLog.flush()
            }
        }
        // One-time legacy voice migration before any migrated consumer is initialized; a failure retains legacy behavior.
        t.step("legacy voice migration") { runCatching { migrateLegacyVoice() } }
        scope.launch(Dispatchers.IO) {
            // Temp files left when the previous process exited in the middle of copying or binding a share draft; the directory keeps at most one valid draft. Attachments being imported are kept.
            runCatching { sharedDrafts.cleanup() }
            runCatching { updateMirrors.ensureLoaded() }
            runCatching { com.wangzan101.mika.task.AndroidDeviceFiles.cleanupStaging(SandboxDirs(this@MikaApp)) }
                .onFailure { MikaLog.w("MikaImport", "Could not clean device import staging", it) }
            // Offline voice packs: staging left by an unfinished download, old versions, packs no longer in the manifest
            runCatching {
                // Uses the same storage and manifest as the voice catalog (see VoiceModelEnvironment)
                val voice = com.wangzan101.mika.voice.model.VoiceModelEnvironment.get(this@MikaApp)
                val packs = voice.voicePacks
                if (packs != null) {
                    val catalog = voice.voicePackCatalog!!()
                    packs.cleanup(catalog)
                    // Killed last time between commit and writing into the voice catalog: the files are installed but the catalog has no model, so add it
                    com.wangzan101.mika.voice.ondevice.VoicePackInstaller.restoreInstalled(catalog, packs, voice.catalog)
                }
            }.onFailure { MikaLog.w("MikaVoice", "Could not clean voice packs", it) }
        }
        // Text outside the UI (notifications, services, floating capsule) follows the app language
        t.step("app language") { AppLanguage.applyDefaultLocale(this) }
        UiText.source = ResourceTexts { AppLanguage.resources(this) }
        // core's task failure and stop reasons get text in the current language by failure code
        com.wangzan101.mika.core.agent.FailureTexts.localized = { com.wangzan101.mika.task.failureText(it) }
        // 한국향 포크: 답을 확인하는 단계의 문구(확인 중 표시, 확인하지 못한 사유)도 화면 언어로 고른다
        com.wangzan101.mika.core.safety.verify.VerifyTexts.localized = { com.wangzan101.mika.task.verifyText(it) }
        com.wangzan101.mika.i18n.ClockFormat.uses24Hour = { android.text.format.DateFormat.is24HourFormat(this) }
        t.step("teach recover") {
            teach = TeachRuntime(this, taskState)
            teach.recover()
        }
        registerActivityLifecycleCallbacks(foreground)
        val flags = t.step("feature flags") { FeatureFlags.get(this) }
        // The user tapped "Quit Mika completely": the process may be brought up again by the accessibility service. The capsule is still wired (its switch counts as off while quit, see CapsuleController),
        // but runtime environment preparation and aftercare of unfinished runs are skipped for now, so that a notification doesn't pop up right after quitting; they are done when the user next opens Mika (see [resumeAfterQuit]).
        val quit = flags.quitRequested()
        // Settings › Network proxy: Mika's own connections follow it from the first request on; the SOCKS proxy username and password are supplied through the process-wide authenticator
        t.step("net proxy") {
            com.wangzan101.mika.settings.NetProxyStore.get(this)
            com.wangzan101.mika.core.net.NetProxy.shared.installSocksAuth()
        }
        // Built-in browser: the proxy is set on WebView only when one is configured (reading the settings needs decryption, so it runs in the background; WebView is not loaded for this when no proxy is set)
        scope.launch(Dispatchers.IO) { runCatching { com.wangzan101.mika.cap.web.WebProxy.apply(this@MikaApp) } }
        t.step("capsule") { capsule.start() }
        // The real implementation of the built-in helper, and start watching the helper (once the Mika process is up, a helper that is still alive hands over its Binder by itself)
        t.step("shell manager") { phone.shellManager.start() }
        // As soon as the connection is usable, turn on the capabilities that are on by default
        t.step("phone recovery") { phone.recovery.start() }
        // Tell the built-in helper whether to bring Mika back up after it is killed (only when the capsule is always shown or a task is running; never while quit)
        t.step("restore wish") {
            com.wangzan101.mika.cap.phone.setup.RestoreWishSync(
                phone.hub, flags.capsuleModeChanges(), taskState.busy, phone.recoverySettings.consent,
                phone.recovery.accessibility,
                // Mika quit completely or paused: in both cases the helper must not bring Mika back up
                kotlinx.coroutines.flow.combine(flags.quitChanges(), com.wangzan101.mika.settings.MikaPause.get(this).state) { q, p -> q || p },
            ).start()
        }
        // Changes left by the last abnormal exit (apps muted) are restored here
        scope.launch { taskRecovery.recover() }
        // Runs not finished when the last process was killed: mark them interrupted and notify now, without waiting for the task service to start
        if (!quit) t.step("run recovery") { runRecovery.recover() }.let { if (it.isNotEmpty()) MikaLog.w("MikaTask", "${it.size} runs interrupted by process restart") }
        // When the user has bound and turned on the WeChat channel, resume listening; while quit completely, every run entry point uniformly refuses to restart it
        // Crashing repeatedly in a short time: hold off on automatically starting channels and Proactive (they are often the link that crashes again after being started); done when the user opens Mika by hand (see [resumeSkippedAutoStart])
        if (com.wangzan101.mika.diag.CrashGuard.crashLoop) skippedAutoStart = true
        else {
            t.step("channels") { channels.ensureRunning() }
            if (flags.proactive()) t.step("proactive") { proactive.start(paused = quit) }
        }
        // While a mini app's notification data source is on, enable the listener and ask the system to bind it (regardless of Proactive); not bound while quit, checked again on reopening
        if (!quit) scope.launch(Dispatchers.IO) { com.wangzan101.mika.miniapp.NoticeFeedListener.sync(this@MikaApp) }
        // First sync the device time zone; no alarms are scheduled while quit, they are scheduled again on reopening
        if (!quit) scope.launch(Dispatchers.IO) { runCatching { TriggerRuntime.syncTimeZone(this@MikaApp); TriggerRuntime.rearm(this@MikaApp) } }
        // Auto archive: conversations with no new messages for too long go into the archive (runs only when it is on in settings); while quit it waits for the next open
        if (!quit) t.step("auto archive") { autoArchiveNow() }
        // The "Connect via USB" script for the computer to run; also clears the USB connection info left from the previous boot
        scope.launch(Dispatchers.IO) { runCatching { mcp.writeUsbScript() }.onFailure { MikaLog.w("MikaMcp", "cannot write USB script", it) } }
        // Empty placeholder entries left when the last export was killed halfway through writing
        scope.launch { runCatching { ShareExporter(this@MikaApp).cleanPending() } }
        // Empty placeholder entries left when the last save to the music library was killed halfway through writing
        scope.launch { runCatching { com.wangzan101.mika.cap.audio.AudioExporter(this@MikaApp).cleanPending() } }
        scope.launch { runCatching { com.wangzan101.mika.media.AudioShareExporter(this@MikaApp).cleanPending() } }
        // Empty placeholder entries left when the last save to the photo gallery was killed halfway through writing
        scope.launch { runCatching { com.wangzan101.mika.cap.image.ImageExporter(this@MikaApp).cleanPending() } }
        // Empty placeholder entries left when the last image or video share was killed halfway through copying
        scope.launch { runCatching { com.wangzan101.mika.media.ShareFileExporter(this@MikaApp).cleanPending() } }
        // Empty placeholder entries left when the last save to the video library was killed halfway through writing
        scope.launch { runCatching { com.wangzan101.mika.media.VideoExporter(this@MikaApp).cleanPending() } }
        // Web upload copies left by the previous process
        scope.launch { runCatching { WebFiles.clearStale(this@MikaApp, SandboxDirs(this@MikaApp).gate) } }
        // Video playback copies left by the previous process
        scope.launch(Dispatchers.IO) { runCatching { java.io.File(cacheDir, VIDEO_PLAY_DIR).deleteRecursively() } }
        // Generated videos the previous process was halfway through downloading
        scope.launch(Dispatchers.IO) { runCatching { java.io.File(cacheDir, com.wangzan101.mika.media.AndroidVideoGenerationPort.CACHE_DIR).deleteRecursively() } }
        // Recording temp files left when the process was killed during the last call (the two raw audio streams, unencrypted)
        scope.launch(Dispatchers.IO) { runCatching { com.wangzan101.mika.calls.CallRecordings.cleanupTemp(java.io.File(filesDir, "call-recordings")) } }
        // Once the update is installed, the installer package downloaded on the About page
        scope.launch(Dispatchers.IO) { runCatching { apkUpdater.dropInstalled() } }
        // When the runtime environment is not ready (first launch, after a Mika upgrade), prepare it in the background, without network and invisible to the user
        if (!quit) t.step("runtime preparer") { RuntimePreparer.ensure(this) }
        // Files of imported skills are synced into the sandbox together with the bundled scripts
        SkillsSync.imported = { memory.skills().importedFiles() }
        // Once the sandbox is ready (already ready at startup, or just installed), check the skill directory once: scripts that came with an app update can be used right away
        scope.launch {
            SandboxState.get(this@MikaApp).status.first { it is SandboxStatus.Ready }
            val state = SandboxState.get(this@MikaApp)
            runCatching { SkillsSync.sync(SandboxDirs(this@MikaApp)) { state.status.value is SandboxStatus.Ready } }
        }
        val sinceProcessStart = android.os.SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime()
        com.wangzan101.mika.diag.StartupReport.last = t.finish(sinceProcessStart).also { android.util.Log.i("MikaStartup", it.summary()) }
    }

    /**
     * Move conversations with no new messages for too long into the archive, per the settings: runs once at startup, and again when the number of days is changed in settings.
     * Conversations with a running task and the conversation the user is looking at right now are left alone; when a new turn is written in later, it is unarchived automatically.
     */
    fun autoArchiveNow() {
        val days = FeatureFlags.get(this).autoArchiveDays()
        if (days <= 0) return
        scope.launch(Dispatchers.IO) {
            runCatching {
                AutoArchive.run(
                    conversations, days,
                    running = taskState.activeConversations.value,
                    currentId = (conversations.currentChat() as? CurrentChat.Open)?.id,
                    isRunning = { it in taskState.activeConversations.value },
                )
            }.onFailure { MikaLog.w("MikaChat", "could not auto archive conversations", it) }
        }
    }

    /** One-time legacy voice migration; builds the read-only snapshot without initializing [calls]. */
    private fun migrateLegacyVoice() {
        val environment = com.wangzan101.mika.voice.model.VoiceModelEnvironment.get(this)
        val source = com.wangzan101.mika.voice.model.LegacyVoiceSnapshotSource {
            val profileStore = com.wangzan101.mika.calls.CallVoiceProfileStore.create(this)
            val activeProfileId = com.wangzan101.mika.calls.CallSettings.create(this).state.value.activeVoiceProfileId
            com.wangzan101.mika.voice.model.LegacyVoiceSnapshot(
                speech = speech.legacySnapshot(),
                tts = voiceSettings.legacySnapshot(),
                realtime = profileStore.legacySnapshot(activeProfileId),
            )
        }
        environment.migrateLegacy(source)
    }

    /** This process skipped the automatic starts at launch because of repeated crashes; [resumeSkippedAutoStart] does them after the user opens Mika by hand. */
    @Volatile private var skippedAutoStart = false

    /** The user opened Mika by hand: now do the automatic starts skipped at launch because of repeated crashes (channels and the computer connection are restarted by the UI itself). */
    fun resumeSkippedAutoStart() {
        if (!skippedAutoStart) return
        skippedAutoStart = false
        val flags = FeatureFlags.get(this)
        if (flags.proactive()) proactive.start(paused = flags.quitRequested())
    }

    /** The user opened Mika again: do the startup work skipped while quit (see [com.wangzan101.mika.MikaQuit]). */
    fun resumeAfterQuit() {
        runRecovery.recover()
        RuntimePreparer.ensure(this)
        autoArchiveNow()
        mcp.ensureRunning()
        channels.ensureRunning()
        if (FeatureFlags.get(this).proactive()) proactive.start(paused = false)
        scope.launch(Dispatchers.IO) { com.wangzan101.mika.miniapp.NoticeFeedListener.sync(this@MikaApp) }
        scope.launch(Dispatchers.IO) {
            runCatching {
                TriggerRuntime.syncTimeZone(this@MikaApp)
                TriggerRuntime.rearm(this@MikaApp)
            }.onFailure { MikaLog.w("MikaTrigger", "could not restore schedules after quit", it) }
        }
    }
}

/** Directory of playback copies made when a chat video card is opened (under cacheDir); matches res/xml/video_playback_files.xml. */
private const val VIDEO_PLAY_DIR = "videoplay"

/** How often the ring log is written to disk. */
private const val LOG_FLUSH_MS = 5 * 60_000L
