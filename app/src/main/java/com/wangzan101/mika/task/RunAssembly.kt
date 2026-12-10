// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import android.os.IBinder
import android.util.DisplayMetrics
import com.wangzan101.mika.browser.PageLoans
import com.wangzan101.mika.cap.phone.a11y.LazyPhoneScreen
import com.wangzan101.mika.cap.web.WebStack
import com.wangzan101.mika.cap.web.WebTab
import com.wangzan101.mika.core.device.access.AppAccessDenied
import com.wangzan101.mika.core.agent.SpeedFlags
import com.wangzan101.mika.core.cap.phone.AppPacePlan
import com.wangzan101.mika.core.model.decision.DecisionModel
import com.wangzan101.mika.core.learn.knowledge.GuideCatalog
import com.wangzan101.mika.core.learn.knowledge.KnowledgeStore
import com.wangzan101.mika.core.learn.memory.MemoryStore
import com.wangzan101.mika.core.learn.memory.ProfileEntry
import com.wangzan101.mika.core.learn.memory.TaskMemoryStore
import com.wangzan101.mika.core.learn.memory.UserUtterances
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.run.record.RunSink
import com.wangzan101.mika.core.run.ResourceScope
import com.wangzan101.mika.core.run.trace.RunTrace
import com.wangzan101.mika.core.model.usage.RunUsageTally
import com.wangzan101.mika.core.model.usage.RunCost
import com.wangzan101.mika.core.run.RunSpec
import com.wangzan101.mika.core.tool.ToolDispatcher
import com.wangzan101.mika.core.screen.user.UserScreenSource
import com.wangzan101.mika.record.DetailedTraces
import com.wangzan101.mika.record.RunHandle
import com.wangzan101.mika.record.RunStore
import com.wangzan101.mika.settings.RunApproval
import com.wangzan101.mika.settings.MemorySwitches
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * State shared by the stages of one run assembly, to be released when finishing.
 * Each stage ([assembleModels], [assemblePhone]...) records what it built here; with no "build first, then store in a variable" step, a cancellation in between leaks nothing.
 */
internal class RunAssembly(
    val traces: DetailedTraces,
    // The whole run shares one reported token budget; subtasks reuse the one in the coroutine context and do not get an allowance of their own.
    val tokenBudget: Long?,
    showCost: Boolean,
    // Ask / Autonomous: taken once at the start, follows the switch when it is changed in developer options; handed back when finishing
    val approvalControl: com.wangzan101.mika.settings.ApprovalControl,
    // Side coroutines during the task (helper connection state, mute and moved-away watching, state publishing), all cancelled when the task ends
    val side: CoroutineScope,
) {
    // Virtual display, web display, etc.: owned by it right when built, all released together when finishing
    val resources = ResourceScope()
    val traceTicket = traces.ticket()
    // Metered model requests in this run (including side calls), written into the run record when finishing
    val tally = RunUsageTally(tokenBudget, if (showCost) RunCost() else null)
    // The phone side (built-in helper, accessibility service, virtual display) is only connected on the first launch_app: tasks that only use the web or the sandbox don't need them
    var connection: com.wangzan101.mika.cap.phone.shell.ShellBinding? = null
    var smsLogin: com.wangzan101.mika.cap.phone.sms.AndroidSmsLogin? = null
    var watcher: DeviceStateWatcher? = null
    var mute: AudioMute? = null
    // Whether each app stays or goes when the task ends, as marked by the model (on the phone port); handed to the built-in helper when finishing
    var afterTask: com.wangzan101.mika.core.screen.uistate.AfterTaskMarks? = null
    var shellDeath: IBinder.DeathRecipient? = null
    var shellBinder: IBinder? = null
    var record: RunHandle? = null
    var runStore: RunStore? = null
    // Only built when a URL is first opened; if never built, there is nothing to close
    var webStack: WebStack? = null
    // The current surface (phone/web) is decided by the dispatcher; the frame source of the picture-in-picture switches with it
    var dispatcher: ToolDispatcher? = null
    var mcpEvents: AutoCloseable? = null
    var liveFeed: AutoCloseable? = null
    var approval: RunApproval? = null
    // App access boundary: tools and the preview frame share one (built when the phone port is connected); when the window has not changed the check result is reused, so the preview need not ask about the window on every frame
    var accessGuard: com.wangzan101.mika.core.screen.uistate.AppAccessScreenPort? = null
    var smsPrivacy: com.wangzan101.mika.core.cap.phone.sms.SmsPrivateScreen? = null

    suspend fun previewAllowed(): Boolean {
        if (smsPrivacy?.imagesPrivate == true) return false
        val guard = accessGuard ?: return false
        return try {
            guard.checkAppAccess()
            true
        } catch (e: CancellationException) { throw e }
        catch (_: AppAccessDenied) { false }
    }
}

internal class RunModels(
    val model: ChatModel,
    // The user asked about a page in the browser page: that page is lent to this task as the current web tab
    val pageLoan: PageLoans.Loan<WebTab>?,
    val light: ChatModel?,
    val decision: DecisionModel?,
    val routedLight: ChatModel?,
    val vision: ChatModel?,
    val visionFallbacks: List<ChatModel>,
    val lightFallbacks: List<ChatModel>,
    val mainFallbacks: List<ChatModel>,
    val mainProviderIds: List<String?>,
    val knowledge: KnowledgeStore,
    val skills: GuideCatalog,
)

internal class RunPhone(
    val appAccess: com.wangzan101.mika.settings.AppAccessStore,
    val metrics: DisplayMetrics,
    val pace: AppPacePlan,
    val shellUp: MutableStateFlow<Boolean>,
    val states: DeviceStateWatcher,
    val phoneScreen: LazyPhoneScreen,
    val accessedPhone: com.wangzan101.mika.core.screen.uistate.AppAccessScreenPort,
    val privatePhone: com.wangzan101.mika.core.cap.phone.sms.SmsPrivateScreen,
)

internal class RunRecord(val sink: RunSink, val trace: RunTrace?)

internal class RunMemory(
    val apps: List<Pair<String, String>>,
    val speed: SpeedFlags,
    val switches: MemorySwitches,
    val memory: MemoryStore?,
    val taskMemory: TaskMemoryStore?,
    val profileSnapshot: List<ProfileEntry>,
    val utterances: UserUtterances,
    val catalog: GuideCatalog,
)

internal class RunPrompt(val userScreens: UserScreenSource, val basePrompt: String, val personaLabel: String?, val runSpec: RunSpec)

internal class RunTools(val runApproval: RunApproval, val promptHook: com.wangzan101.mika.plugin.PluginPromptHook, val tools: ToolDispatcher)
