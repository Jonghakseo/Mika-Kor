// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings.ui

import com.wangzan101.mika.core.device.shell.HelperRestart
import com.wangzan101.mika.ChineseUi
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.wangzan101.mika.capsule.CapsuleMode
import com.wangzan101.mika.core.agent.SpeedFlags
import com.wangzan101.mika.core.cap.sandbox.SandboxStatus
import com.wangzan101.mika.core.device.shell.BuiltinShellStatus
import com.wangzan101.mika.core.device.shell.ShellTransport
import com.wangzan101.mika.core.device.shell.ShizukuPlatformState
import com.wangzan101.mika.settings.AccessibilityState
import com.wangzan101.mika.settings.Problem
import com.wangzan101.mika.settings.SystemStatus
import com.wangzan101.mika.settings.WebSearchConfig
import com.wangzan101.mika.task.ParallelCapability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import androidx.compose.ui.Modifier
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import org.junit.runner.RunWith
import com.wangzan101.mika.core.cap.phone.OperatingPace
import com.wangzan101.mika.capsule.ui.CapsuleScreen
import com.wangzan101.mika.ui.awaitOne
import com.wangzan101.mika.ui.clickInDialog

@RunWith(AndroidJUnit4::class)
class SettingsScreenTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()

    @get:Rule val compose = createComposeRule()

    private val ready = SystemStatus(34, BuiltinShellStatus.Running, AccessibilityState.On, notificationsAllowed = true)

    private fun home(
        status: SystemStatus = ready,
        mainModel: String? = "DeepSeek",
        onProblem: (Problem) -> Unit = {},
        opened: MutableList<String> = mutableListOf(),
    ) {
        compose.setContent {
            SettingsContent(
                status = status, androidRelease = "14", mainModel = mainModel, onBack = {}, onProblem = onProblem,
                onOpenModels = { opened += "models" }, onOpenPhoneOps = { opened += "phone" }, onOpenDuringWork = { opened += "work" },
                onOpenMessagingChannels = { opened += "messaging" }, onOpenProactive = { opened += "proactive" },
                capsuleMode = CapsuleMode.DuringTasks, onOpenCapsule = { opened += "capsule" }, onOpenNotifications = { opened += "notifications" },
                onOpenLanguage = { opened += "language" }, onOpenAppAccess = { opened += "access" },
                onOpenMemory = { opened += "memory" }, onOpenAdvanced = { opened += "advanced" },
                versionName = "0.1.0", onOpenAbout = { opened += "about" },
            )
        }
    }

    /** The page is one scrolling column: scroll this row into the viewport before asserting or tapping. */
    private fun scrollTo(text: String) {
        compose.awaitOne(text).performScrollTo()
        compose.waitForIdle()
    }

    @Test
    fun homeShowsGroupsStatusAndValues() {
        home()
        compose.onNodeWithText("一切就绪").assertIsDisplayed()
        compose.onNodeWithText("常用").assertIsDisplayed()
        // The home page shows only common status such as model, phone control, notifications and version.
        for (v in listOf("DeepSeek", "可用", "正常", "0.1.0")) {
            scrollTo(v)
            compose.onNodeWithText(v).assertIsDisplayed()
        }
    }

    @Test
    fun homeOmitsStaticEntrySubtitles() {
        compose.setContent {
            SettingsContent(
                status = ready, androidRelease = "14", mainModel = "DeepSeek", onBack = {}, onProblem = {}, onOpenModels = {},
                onOpenCalls = {}, onOpenMessagingChannels = {}, onOpenProactive = {}, onOpenAppAccess = {}, onOpenSmsLogin = {},
                onOpenDuringWork = {}, capsuleMode = CapsuleMode.Always, onOpenCapsule = {}, onOpenNotifications = {},
                onOpenMemory = {}, onOpenBackup = {}, onOpenRecommendations = {}, onOpenPersonas = {}, onOpenAdvanced = {},
                versionName = "0.1.0", onOpenAbout = {}, onPersonalStart = {}, autoArchiveDays = 7, onOpenAutoArchive = {},
            )
        }
        val staticCopy = listOf(
            "模型已配置 · 手机操作可用",
            "模型、服务商与 Token 用量",
            "实时语音 · 运营商电话",
            "在微信里给 Mika 安排任务",
            "读取所选 App 的通知",
            "自主模式、操作节奏、步数上限与声音",
            "用别的 App 时，在屏幕上看任务进展",
            "选择 Mika 和你说话的方式",
            "什么时候弹出、去系统里改",
            "把个人助手设为 Mika 首屏",
            "记忆、技能、操作路线与网站登录",
            "把全部数据导出成一个 ZIP 文件，或从 ZIP 恢复",
            "太久没有新消息的对话自动收进归档",
            "管理常用任务的名称和内容",
            "按应用设置禁用和屏幕分享许可",
            "默认关闭 · 本机可信配置",
            "扩展、网络、运行环境与维护",
        )
        for (text in staticCopy) compose.onAllNodesWithText(text).assertCountEquals(0)
        for (value in listOf("DeepSeek", "可用", "正常", "7 天", "0.1.0")) {
            scrollTo(value)
            compose.onNodeWithText(value).assertIsDisplayed()
        }
    }

    @Test
    fun homeRowsOpenTheirPages() {
        val opened = mutableListOf<String>()
        home(opened = opened)
        // "Proactive" sits between "WeChat" and "Task running"
        for (t in listOf("模型", "手机操作", "微信", "主动能力", "任务运行", "悬浮胶囊", "语言与外观", "通知", "记忆与数据", "应用访问", "高级与其他", "关于 Mika")) {
            scrollTo(t)
            compose.onNodeWithText(t).performClick()
        }
        assertEquals(listOf("models", "phone", "wechat", "proactive", "work", "capsule", "language", "notifications", "memory", "access", "advanced", "about"), opened)
    }

    /** Advanced gathers the connection, maintenance and engineering entry points; each row still opens its original subpage. */
    @Test
    fun advancedRowsOpenTheirPages() {
        val opened = mutableListOf<String>()
        compose.setContent {
            AdvancedSettingsContent(
                onBack = {}, proxy = "", onOpenProxy = { opened += "proxy" },
                sandbox = SandboxStatus.Ready(network = false), onOpenSandbox = { opened += "sandbox" },
                onOpenRecovery = { opened += "recovery" },
                computerAccess = false, onOpenComputerAccess = { opened += "computer" },
                mcpServersCount = 0, onOpenMcpServers = { opened += "mcp" },
                showDeveloper = true, onOpenDeveloper = { opened += "dev" },
                onQuit = { opened += "quit" },
            )
        }
        for (t in listOf("网络代理", "文件与计算环境", "连接电脑", "MCP 服务器", "恢复与修复")) {
            scrollTo(t)
            compose.onNodeWithText(t).performClick()
        }
        compose.onNodeWithText("开发者选项").performScrollTo().performClick()
        scrollTo("完全退出 Mika")
        compose.onNodeWithText("完全退出 Mika").performClick()
        assertEquals(listOf("proxy", "sandbox", "computer", "mcp", "recovery", "dev", "quit"), opened)
    }

    /** In the release build, Advanced has no Developer options. */
    @Test
    fun developerRowHiddenInRelease() {
        compose.setContent { AdvancedSettingsContent(onBack = {}, showDeveloper = false) }
        compose.onAllNodesWithText("开发者选项").assertCountEquals(0)
    }

    /** When something is wrong, the status card turns into a prompt, and its button hands the problem to onProblem. */
    @Test
    fun statusCardTurnsIntoFixPrompt() {
        val clicked = mutableListOf<Problem>()
        home(
            SystemStatus(34, BuiltinShellStatus.WirelessDebuggingOff, AccessibilityState.On, notificationsAllowed = true),
            onProblem = { clicked += it },
        )
        compose.onNodeWithText("无线调试关着").assertIsDisplayed()
        compose.onAllNodesWithText("一切就绪").assertCountEquals(0)
        compose.onNodeWithText("需要处理").assertIsDisplayed()
        compose.awaitOne("去打开").performClick()
        assertEquals(listOf<Problem>(Problem.PhoneHelper(BuiltinShellStatus.WirelessDebuggingOff)), clicked)
    }

    @Test
    fun noModelAndOldSystem() {
        home(SystemStatus(30, BuiltinShellStatus.Running, AccessibilityState.EnabledNotRunning, notificationsAllowed = false), mainModel = null)
        compose.onNodeWithText("手机操作不可用").assertIsDisplayed()
        compose.onNodeWithText("未设置").assertIsDisplayed()
        compose.onNodeWithText("不支持").assertIsDisplayed()
    }

    @Test
    fun phoneOpsPageShowsPermissionRowsAndPairing() {
        var repaired = 0
        compose.setContent {
            PhoneOpsScreen(
                SystemStatus(34, BuiltinShellStatus.WirelessDebuggingOff, AccessibilityState.On, notificationsAllowed = true),
                "14", onProblem = {}, onRepair = { repaired++ }, onUnpair = {}, onBack = {},
            )
        }
        compose.onNodeWithText("无障碍服务").assertIsDisplayed()
        compose.onNodeWithText("已开启").assertIsDisplayed()
        compose.onNodeWithText("无线调试已关").assertIsDisplayed()
        compose.onNodeWithText("安卓 14").assertIsDisplayed()
        compose.onNodeWithText(PhoneSetupCopy.usageNote(HelperRestart.None)).performScrollTo().assertExists()
        compose.onNodeWithText(PhoneSetupCopy.REPAIR).performScrollTo().performClick()
        assertEquals(1, repaired)
    }

    /** Notifications page: with the master switch allowed, one channel turned down and progress off, each row shows its status and tapping a row hands it to onFix. */
    @Test
    fun notificationsPageShowsChannelsAndOpensThem() {
        val fixes = mutableListOf<Fix>()
        compose.setContent {
            NotificationsScreen(
                ready.copy(attentionImportance = 4, resultImportance = 2, progressImportance = 0), onFix = { fixes += it }, onBack = {},
            )
        }
        compose.onNodeWithText("已允许").assertIsDisplayed()
        compose.onNodeWithText("需要你接管、确认、回答时").assertIsDisplayed()
        compose.onNodeWithText("会弹出").assertIsDisplayed()
        compose.onNodeWithText("只进通知栏").assertIsDisplayed()
        compose.onNodeWithText("已关闭").assertIsDisplayed()
        compose.onNodeWithText(StatusCopy.NOTIF_FOOTER).assertExists()
        compose.onNodeWithText("实时任务通知").assertDoesNotExist()
        compose.onNodeWithText("需要你处理").performClick()
        compose.onNodeWithText("任务结果").performClick()
        compose.onNodeWithText("任务进度").performClick()
        assertEquals(listOf(Fix.OpenAttentionChannel, Fix.OpenResultChannel, Fix.OpenProgressChannel), fixes)
    }

    @Test
    fun notificationsPageOpensLiveUpdatesOnAndroid16() {
        val fixes = mutableListOf<Fix>()
        compose.setContent { NotificationsScreen(ready.copy(sdkInt = 36), onFix = { fixes += it }, onBack = {}) }
        compose.onNodeWithText("实时任务通知").performScrollTo().performClick()
        assertEquals(listOf(Fix.OpenLiveTaskSettings), fixes)
    }

    /** Master switch off: offers "Turn on", and all three channels show as off. */
    @Test
    fun notificationsPageWhenAppOff() {
        val fixes = mutableListOf<Fix>()
        compose.setContent { NotificationsScreen(ready.copy(notificationsAllowed = false), onFix = { fixes += it }, onBack = {}) }
        compose.onAllNodesWithText("已关闭").assertCountEquals(3)
        compose.onNodeWithText("去打开").performClick()
        assertEquals(listOf(Fix.AllowNotifications), fixes)
    }

    @Test
    fun unpairAsksFirst() {
        var unpaired = 0
        compose.setContent { PhoneOpsScreen(ready, "14", onProblem = {}, onRepair = {}, onUnpair = { unpaired++ }, onBack = {}) }
        compose.onNodeWithText(PhoneSetupCopy.UNPAIR).performScrollTo().performClick()
        assertEquals(0, unpaired)
        compose.clickInDialog(PhoneSetupCopy.UNPAIR_CONFIRM)
        assertEquals(1, unpaired)
    }

    /** The "Phone tasks at once" row that the Task running page always has: cases that don't test it get the default 2 seats. */
    private val seats get() = ParallelSetting(2, ParallelCapability.detect(34, lowRam = false, userMax = 2))

    /** When the device doesn't support several tasks operating the phone at once: the row is greyed out, states the reason, and offers no plus/minus. */
    @Test
    fun parallelDisabledShowsReason() {
        compose.setContent {
            DuringWorkScreen(
                keepScreenOn = true, onKeepScreenOn = {}, muteTarget = true, onMuteTarget = {},
                parallel = ParallelSetting(2, ParallelCapability.detect(33, lowRam = false, userMax = 2)),
                onParallelMax = {}, onBack = {},
            )
        }
        compose.onNodeWithText("同时操作手机的任务").assertIsDisplayed()
        compose.onNodeWithText("同时操作手机需要安卓 14 或更新的系统").assertIsDisplayed()
        compose.onNodeWithText("1 个").assertIsDisplayed()
        compose.onNodeWithText("+").assertDoesNotExist()
    }

    @Test
    fun parallelMaxAdjustable() {
        val picked = mutableListOf<Int>()
        var max by mutableStateOf(2)
        compose.setContent {
            DuringWorkScreen(
                keepScreenOn = true, onKeepScreenOn = {}, muteTarget = true, onMuteTarget = {},
                parallel = ParallelSetting(max, ParallelCapability.detect(34, lowRam = false, userMax = max)),
                onParallelMax = { max = it; picked += it }, onBack = {},
            )
        }
        compose.onNodeWithText("屏幕保持常亮").assertIsDisplayed()
        compose.onNodeWithText("2 个").assertIsDisplayed()
        compose.onNodeWithText("+").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("3 个").assertIsDisplayed()
        compose.onNodeWithText("−").performClick()
        assertEquals(listOf(3, 2), picked)
    }

    /** The two "While working" items are on by default and the user can turn them off: tapping the switch calls back with the new value. */
    @Test
    fun duringWorkTogglesCanBeTurnedOff() {
        val changes = mutableListOf<String>()
        compose.setContent {
            DuringWorkScreen(
                keepScreenOn = true, onKeepScreenOn = { changes += "screen:$it" },
                muteTarget = true, onMuteTarget = { changes += "mute:$it" },
                parallel = seats, onParallelMax = {}, onBack = {},
            )
        }
        compose.onNodeWithTag("work-keep-screen-on").performClick()
        compose.onNodeWithTag("work-mute-target").performClick()
        assertEquals(listOf("screen:false", "mute:false"), changes)
    }

    /** While working › Operating pace: one of three, Fast (default), Standard, Human-like; tapping calls back with the new value. */
    @Test
    fun operatingPaceIsOneChoiceOfThree() {
        val picked = mutableListOf<OperatingPace>()
        compose.setContent {
            DuringWorkScreen(true, {}, true, {}, parallel = seats, onParallelMax = {}, onBack = {}, onOperatingPace = { picked += it })
        }
        compose.onNodeWithText("操作节奏").assertIsDisplayed()
        compose.onNodeWithText("快（默认）").assertIsDisplayed()
        compose.onNodeWithText("标准").assertIsDisplayed()
        compose.onNodeWithText("像人").performClick()
        compose.onNodeWithText("快（默认）").performClick()
        assertEquals(listOf(OperatingPace.HUMAN, OperatingPace.FAST), picked)
    }

    /** The "Floating capsule" row on the home page shows the current choice. */
    @Test
    fun capsuleRowShowsCurrentChoice() {
        compose.setContent {
            SettingsContent(status = ready, androidRelease = "14", mainModel = "m", onBack = {}, onProblem = {}, onOpenModels = {}, capsuleMode = CapsuleMode.Always)
        }
        compose.awaitOne("一直显示").assertIsDisplayed()
    }

    /** The floating capsule subpage offers three choices, and choosing calls back with the new value; the footer says it uses the accessibility service. */
    @Test
    fun capsulePageOffersThreeChoices() {
        var mode by mutableStateOf(CapsuleMode.DuringTasks)
        val picked = mutableListOf<CapsuleMode>()
        compose.setContent { CapsuleScreen(mode, onMode = { picked += it; mode = it }, onBack = {}) }
        compose.awaitOne("有任务时显示").assertIsDisplayed()
        compose.onNodeWithText("关闭").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("贴边自动隐藏").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("全屏时隐藏胶囊").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("允许添加到快捷设置").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("几秒没碰后的显示程度", substring = true).assertDoesNotExist()
        compose.onNodeWithText("前台应用铺满屏幕", substring = true).assertDoesNotExist()
        // The footnote is below the three options; on short screens or with large fonts it takes a scroll to see it
        compose.onNodeWithText("无障碍服务", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("一直显示").performScrollTo().performClick()
        compose.onNodeWithText("关闭").performScrollTo().performClick()
        assertEquals(listOf(CapsuleMode.Always, CapsuleMode.Off), picked)
    }

    /** "Clear all" asks first; after confirming it empties, the count becomes 0 and the button disappears; cancelling changes nothing. */
    @Test
    fun clearRoutesAsksThenEmpties() {
        val route = com.wangzan101.mika.core.learn.replay.Route(
            id = "r", template = "去京东签到", slots = 0, packages = emptyList(), appVersions = emptyMap(), steps = emptyList(), lastUsedMs = 0L,
        )
        var routes by mutableStateOf(List(3) { route.copy(id = "r$it") })
        var cleared = 0
        compose.setContent { RoutesScreen(routes, onClear = { cleared++; routes = emptyList() }, onBack = {}) }
        compose.onNodeWithText("已记住的操作路线").assertIsDisplayed()
        compose.onNodeWithText("3 条", substring = true).assertIsDisplayed()
        compose.onNodeWithText("全部清除").performClick()
        compose.clickInDialog("取消")
        assertEquals(0, cleared)
        compose.onNodeWithText("全部清除").performClick()
        compose.awaitOne("清除全部已记住的操作路线?", inDialog = true).assertIsDisplayed()
        compose.clickInDialog("清除")
        assertEquals(1, cleared)
        compose.onNodeWithText("0 条", substring = true).assertIsDisplayed()
        compose.onNodeWithText("全部清除").assertDoesNotExist()
    }

    /** Disabled routes are visible in the list, marked disabled, and can be enabled again; deleting one deletes only that one, after asking first. */
    @Test
    fun routesShowDisabledAndAllowDeleteAndRestore() {
        val route = com.wangzan101.mika.core.learn.replay.Route(
            id = "r", template = "去京东签到", slots = 0, packages = emptyList(), appVersions = emptyMap(), steps = emptyList(), lastUsedMs = 0L,
        )
        var routes by mutableStateOf(listOf(route.copy(id = "a", template = "路线甲"), route.copy(id = "b", template = "路线乙", disabled = true)))
        val deleted = mutableListOf<String>()
        val restored = mutableListOf<String>()
        compose.setContent {
            RoutesScreen(routes, onClear = {}, onBack = {},
                onDelete = { r -> deleted += r.id; routes = routes.filterNot { it.id == r.id } },
                onRestore = { r -> restored += r.id; routes = routes.map { if (it.id == r.id) it.copy(disabled = false) else it } })
        }
        compose.onNodeWithText("路线乙").assertIsDisplayed()
        compose.onNodeWithText("多次对不上,已自动停用。重新启用前不会自己照着做。").assertIsDisplayed()
        // Tap one to open the action sheet; only the disabled one has "Enable again"
        compose.onNodeWithText("路线乙").performClick()
        compose.awaitOne("重新启用").performClick()
        compose.runOnIdle { assertEquals(listOf("b"), restored) }
        // Tap the next one after the sheet has closed with the gesture
        compose.waitUntil(5_000) { compose.onAllNodesWithText("删除").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("路线甲").performClick()
        compose.awaitOne("删除").assertIsDisplayed()
        compose.onNodeWithText("重新启用").assertDoesNotExist()
        // Delete one: ask first, cancelling changes nothing; after confirming, only this one is gone
        compose.onNodeWithText("删除").performClick()
        compose.awaitOne("删除这条路线?", inDialog = true).assertIsDisplayed()
        compose.clickInDialog("取消")
        compose.runOnIdle { assertTrue(deleted.isEmpty()) }
        compose.onNodeWithText("路线乙").performClick()
        compose.awaitOne("删除").performClick()
        compose.clickInDialog("删除")
        compose.runOnIdle { assertEquals(listOf("b"), deleted) }
        compose.onNodeWithText("路线乙").assertDoesNotExist()
        compose.onNodeWithText("1 条", substring = true).assertIsDisplayed()
    }

    /** Developer options: two groups of switches, Speed and Experiments; one tap turns on the matching item. */
    @Test
    fun developerOptionsHasTwoGroupsAndToggles() {
        val changed = mutableListOf<SpeedFlags>()
        var flags by mutableStateOf(SpeedFlags.OFF)
        compose.setContent { DeveloperOptionsScreen(flags, onSpeed = { flags = it; changed += it }, onBack = {}) }
        compose.onNodeWithText("速度").assertIsDisplayed()
        for (t in listOf("先读元素，必要时看图", "操作后带回屏幕变化", "有把握时连做几步", "直接打开要去的页面", "简单步骤交给轻量模型")) {
            scrollTo(t)
            compose.onNodeWithText(t).assertIsDisplayed()
        }
        scrollTo("实验")
        compose.onNodeWithText("实验").assertIsDisplayed()
        scrollTo("照着上次的做法做")
        compose.onNodeWithText("照着上次的做法做").performClick()
        assertEquals(listOf(SpeedFlags(replay = true)), changed)
        scrollTo("长任务的摘要分条写")
        compose.onNodeWithText("长任务的摘要分条写").assertIsDisplayed()
        compose.onAllNodesWithText("不同对话同时进行").assertCountEquals(0)
    }

    @Test
    fun deviceFilesExperimentalSwitchToggles() {
        val toggled = mutableListOf<Boolean>()
        var enabled by mutableStateOf(false)
        compose.setContent {
            DeveloperOptionsScreen(SpeedFlags.OFF, onSpeed = {}, onBack = {}, deviceFiles = enabled,
                onDeviceFiles = { enabled = it; toggled += it })
        }
        scrollTo("导入手机文件")
        compose.onNodeWithTag("dev-device-files").assertIsOff().performClick()
        compose.onNodeWithTag("dev-device-files").assertIsOn()
        compose.onNodeWithText("导入手机文件").performClick()
        compose.onNodeWithTag("dev-device-files").assertIsOff()
        assertEquals(listOf(true, false), toggled)
    }

    /** "Autonomous mode" comes first in Task running and is off by default; tapping the switch or the whole row toggles it. */
    @Test
    fun autonomousSwitchComesFirstAndToggles() {
        val toggled = mutableListOf<Boolean>()
        var on by mutableStateOf(false)
        compose.setContent {
            DuringWorkScreen(
                keepScreenOn = true, onKeepScreenOn = {}, muteTarget = true, onMuteTarget = {},
                parallel = seats, onParallelMax = {}, onBack = {}, autonomous = on, onAutonomous = { toggled += it; on = it },
            )
        }
        compose.onNodeWithText(AutonomyCopy.GROUP).assertIsDisplayed()
        compose.onNodeWithText(AutonomyCopy.TITLE).assertIsDisplayed()
        compose.onNodeWithTag("work-autonomous").assertIsOff().performClick()
        compose.onNodeWithTag("work-autonomous").assertIsOn()
        compose.onNodeWithText(AutonomyCopy.TITLE).performClick()
        compose.onNodeWithTag("work-autonomous").assertIsOff()
        assertEquals(listOf(true, false), toggled)
    }

    /** "Vision grounding verified" moved to Developer options: it appears only when there is a vision model, and tapping toggles it. */
    @Test
    fun groundingSwitchShowsOnlyWithVisionModel() {
        val toggled = mutableListOf<Boolean>()
        var grounding by mutableStateOf<GroundingSetting?>(null)
        compose.setContent {
            DeveloperOptionsScreen(SpeedFlags.OFF, onSpeed = {}, onBack = {}, grounding = grounding, onGrounding = { toggled += it })
        }
        compose.onNodeWithText(GroundingCopy.TITLE).assertDoesNotExist()
        grounding = GroundingSetting("qwen-vl-max", verified = false)
        scrollTo(GroundingCopy.TITLE)
        compose.onNodeWithText(GroundingCopy.TITLE).performClick()
        assertEquals(listOf(true), toggled)
    }

    private class Calls { var reset = 0; val network = mutableListOf<Boolean>() }

    private fun advanced(status: SandboxStatus, network: Boolean = false, isolationIssue: Boolean = false): Calls {
        val c = Calls()
        compose.setContent {
            Column {
                AdvancedSection(
                    status = status, networkAllowed = network, isolationIssue = isolationIssue,
                    onNetworkChange = { c.network += it }, onReset = { c.reset++ },
                )
            }
        }
        return c
    }

    @Test
    fun unsupportedHidesAdvanced() {
        advanced(SandboxStatus.Unsupported("此设备不支持(需要 arm64)"))
        compose.onAllNodesWithText(SandboxCopy.NETWORK_TITLE).assertCountEquals(0)
        compose.onAllNodesWithText("重置运行环境").assertCountEquals(0)
    }

    @Test
    fun advancedHasNoInstallOrSandboxWording() {
        advanced(SandboxStatus.NotInstalled)
        compose.onNodeWithText(SandboxCopy.NETWORK_TITLE).assertIsDisplayed()
        compose.onNodeWithText("重置运行环境").assertIsDisplayed()
        for (t in listOf("沙箱", "安装沙箱", "软件源", "清空工作区")) compose.onAllNodesWithText(t, substring = true).assertCountEquals(0)
    }

    @Test
    fun resetAsksFirst() {
        val c = advanced(SandboxStatus.Ready(network = false))
        compose.onNodeWithText("重置运行环境").performClick()
        assertEquals(0, c.reset)
        compose.onNodeWithText(SandboxCopy.RESET_BODY).assertIsDisplayed()
        compose.onNodeWithText("取消").performClick()
        assertEquals(0, c.reset)
        compose.onNodeWithText("重置运行环境").performClick()
        compose.onNodeWithText("重置").performClick()
        assertEquals(1, c.reset)
    }

    @Test
    fun isolationIssueShown() {
        advanced(SandboxStatus.Ready(network = true), network = true, isolationIssue = true)
        compose.onNodeWithText(SandboxCopy.NETWORK_EXPLAIN).assertIsDisplayed()
        compose.onNodeWithText(SandboxCopy.ISOLATION_UNAVAILABLE).assertIsDisplayed()
    }

    @Test
    fun networkToggleReportsChange() {
        val c = advanced(SandboxStatus.Ready(network = false))
        compose.onNodeWithTag("sandbox-network").performClick()
        assertTrue(c.network == listOf(true))
    }

    /** Space used: one row per conversation workspace; ones with a running task say they can't be cleared and can't be tapped; clearing asks for confirmation first and calls back only after confirming. */
    @Test
    fun usageClearsAWorkspaceOnlyAfterConfirming() {
        val usage = com.wangzan101.mika.cap.sandbox.SandboxUsage(
            runtime = 300L shl 20, skills = 2L shl 20,
            workspaces = listOf(
                com.wangzan101.mika.cap.sandbox.WorkspaceUsage("c-a", "a", "查快递", 5L shl 20, busy = true),
                com.wangzan101.mika.cap.sandbox.WorkspaceUsage("c-b", "b", "整理表格", 1L shl 20, busy = false),
                com.wangzan101.mika.cap.sandbox.WorkspaceUsage("c-gone", null, null, 1024, busy = false),
            ),
        )
        val cleared = mutableListOf<String>()
        var all = 0
        compose.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                AdvancedSection(
                    status = SandboxStatus.Ready(network = false), networkAllowed = false, isolationIssue = false,
                    onNetworkChange = {}, onReset = {}, usage = usage,
                    onClearWorkspace = { cleared += it.dirName }, onClearAll = { all++ },
                )
            }
        }
        compose.onNodeWithText(SandboxCopy.USAGE_TITLE).assertExists()
        compose.onNodeWithText("已删除的对话").assertExists()
        compose.onNodeWithText("这个对话有任务在跑，暂时不能清理").assertExists()
        compose.onNodeWithText("查快递").performScrollTo().performClick()
        compose.onAllNodesWithText(SandboxCopy.CLEAR_TITLE).assertCountEquals(0)
        compose.onNodeWithText("整理表格").performScrollTo().performClick()
        compose.onNodeWithText(SandboxCopy.CLEAR_TITLE).assertIsDisplayed()
        assertEquals(emptyList<String>(), cleared)
        compose.onNodeWithText(SandboxCopy.CLEAR).performClick()
        assertEquals(listOf("c-b"), cleared)
        compose.onNodeWithText(SandboxCopy.CLEAR_ALL).performScrollTo().performClick()
        compose.onNodeWithText(SandboxCopy.CLEAR_ALL_BODY).assertIsDisplayed()
        compose.onNodeWithText(SandboxCopy.CLEAR).performClick()
        assertEquals(1, all)
    }

    @Test
    fun phoneOpsPageShowsShizukuStatusTransportChipsAndGuide() {
        var statusState by mutableStateOf(
            ready.copy(
                shellTransport = ShellTransport.Auto,
                shizuku = ShizukuPlatformState(installed = false, running = false, permissionGranted = false),
                wirelessPaired = false,
            ),
        )
        var selectedTransport: ShellTransport? = null
        var grants = 0
        var guides = 0
        var refreshes = 0
        compose.setContent {
            PhoneOpsScreen(
                status = statusState,
                androidRelease = "14",
                onProblem = {},
                onRepair = {},
                onUnpair = {},
                onBack = {},
                onSelectTransport = { selectedTransport = it; statusState = statusState.copy(shellTransport = it) },
                onGrantShizuku = { grants++ },
                onOpenShizukuGuide = { guides++ },
                onRefreshShizuku = { refreshes++ },
            )
        }
        compose.onNodeWithTag("phone-shizuku-status").assertExists()
        compose.onNodeWithText("Not installed").assertExists()
        compose.onNodeWithTag("phone-shizuku-guide").performScrollTo().performClick()
        assertEquals(1, guides)

        compose.onNodeWithTag("phone-transport-Shizuku").performScrollTo().performClick()
        assertEquals(ShellTransport.Shizuku, selectedTransport)

        statusState = statusState.copy(
            shizuku = ShizukuPlatformState(installed = true, running = false, permissionGranted = false),
        )
        compose.onNodeWithText("Installed · Not running").assertExists()
        compose.onNodeWithTag("phone-shizuku-guide").performScrollTo().assertExists()

        statusState = statusState.copy(
            shizuku = ShizukuPlatformState(installed = true, running = true, permissionGranted = false),
        )
        compose.onNodeWithText("Running · Permission needed").assertExists()
        compose.onNodeWithTag("phone-shizuku-guide").assertDoesNotExist()
        compose.onNodeWithTag("phone-shizuku-action").performScrollTo().performClick()
        assertEquals(1, grants)

        statusState = statusState.copy(
            shizuku = ShizukuPlatformState(installed = true, running = true, permissionGranted = true),
        )
        compose.onNodeWithText("Running · Permission granted").assertExists()
        assertTrue(refreshes >= 1)
    }

    /** Phone control: the jargon subtitles and the directory note on repairing the connection are removed, the system version shows the version number instead of "met", and the note on dangerous consequences stays. */
    @Test
    fun phoneOpsOmitsRedundantSubtitles() {
        compose.setContent { PhoneOpsScreen(ready, "14", onProblem = {}, onRepair = {}, onUnpair = {}, onBack = {}) }
        compose.onAllNodesWithText("读取和操作", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("换了手机设置", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("满足").assertCountEquals(0)
        compose.onNodeWithText("安卓 14").assertIsDisplayed()
    }

    /** When Shizuku is ready, the diagnostic disk read is hidden; when it isn't ready, it still appears. */
    @Test
    fun phoneOpsShizukuReadyHidesDiagnostic() {
        var status by mutableStateOf(ready.copy(shizuku = ShizukuPlatformState(installed = true, running = true, permissionGranted = true)))
        compose.setContent { PhoneOpsScreen(status, "14", onProblem = {}, onRepair = {}, onUnpair = {}, onBack = {}) }
        compose.onAllNodesWithText("已安装", substring = true).assertCountEquals(0)
        status = status.copy(shizuku = ShizukuPlatformState(installed = false, running = false, permissionGranted = false))
        compose.onAllNodesWithText("已安装", substring = true).assertCountEquals(1)
    }

    /** Task running: the subtitles explaining the plain switches and costs are removed; the 4 limit values are still shown (moved to the row end). */
    @Test
    fun duringWorkOmitsRedundantSubtitles() {
        compose.setContent {
            DuringWorkScreen(true, {}, true, {}, parallel = seats, onParallelMax = {}, onBack = {},
                stepLimit = null, triggerRunMinutes = null, sandboxBudgetMinutes = 30, tokenBudget = null)
        }
        for (t in listOf("屏幕不熄灭", "不出声", "按人民币估算", "在小窗里点")) {
            compose.onAllNodesWithText(t, substring = true).assertCountEquals(0)
        }
        // The 4 limit values are still shown: steps/scheduled/Token show "No limit", sandbox shows "30 minutes"
        compose.onAllNodesWithText("不限制").assertCountEquals(3)
        compose.onNodeWithText("30 分钟").performScrollTo().assertIsDisplayed()
    }

    /** Notifications: the restating notes for the master switch and quiet hours are removed; the channel trigger timing stays. */
    @Test
    fun notificationsOmitsRedundantSubtitles() {
        compose.setContent { NotificationsScreen(ready, onFix = {}, onBack = {}) }
        compose.onAllNodesWithText("允许 Mika 发通知").assertCountEquals(0)
        compose.onAllNodesWithText("静默显示在通知栏", substring = true).assertCountEquals(0)
        compose.onNodeWithText("需要你接管、确认、回答时").assertIsDisplayed()
    }

    /** Floating capsule: the two slider notes are removed; the note on how the three modes differ stays. */
    @Test
    fun capsuleOmitsSliderDetails() {
        compose.setContent { CapsuleScreen(CapsuleMode.DuringTasks, onMode = {}, onBack = {}) }
        compose.onAllNodesWithText("几秒没碰后", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("整体缩放", substring = true).assertCountEquals(0)
        compose.onNodeWithText("有任务时显示").assertIsDisplayed()
    }

    /** Advanced: the directory note for web search is removed (the row-end value is still shown). */
    @Test
    fun advancedOmitsWebSearchSubtitle() {
        compose.setContent { AdvancedSettingsContent(onBack = {}, webSearch = WebSearchConfig(), onOpenWebSearch = {}) }
        compose.onAllNodesWithText("可选搜索服务", substring = true).assertCountEquals(0)
        compose.onNodeWithText("网页搜索").assertExists()
    }
}

