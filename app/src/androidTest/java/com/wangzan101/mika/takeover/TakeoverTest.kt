// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.takeover

import com.wangzan101.mika.cap.phone.shell.AudioMuteLedger
import org.junit.Rule
import com.wangzan101.mika.ChineseUi
import com.wangzan101.mika.DeviceTaskState
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.view.Display
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.wangzan101.mika.cap.phone.a11y.DeviceSupport
import com.wangzan101.mika.cap.phone.a11y.DeviceSupport.SETTINGS
import com.wangzan101.mika.cap.phone.a11y.DeviceSupport.pollUntil
import com.wangzan101.mika.cap.phone.a11y.DeviceSupport.sh
import com.wangzan101.mika.core.agent.AgentLoop
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.model.Author
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import com.wangzan101.mika.shell.IMikaShell
import com.wangzan101.mika.task.ScriptedModel
import com.wangzan101.mika.task.TaskService
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import com.wangzan101.mika.task.testTasks
import com.wangzan101.mika.task.TaskEnvironment

/**
 * On-device test: the scripted model requests a takeover on a Settings subpage on the virtual display; "I'll handle it" moves Settings to the main screen and restores sound,
 * "Done" moves it back to the virtual display and mutes it again, and the Agent observes first in the next turn.
 * Briefly occupies the main screen (dedicated test device) and closes Settings on the main screen at the end. Requires the built-in helper running and Mika's accessibility service enabled.
 */
@RunWith(AndroidJUnit4::class)
class TakeoverTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var shell: IMikaShell
    private val model = ScriptedModel()
    private var settingsTask = -1
    private lateinit var priorAudio: String

    @Before
    fun setUp() {
        shell = DeviceSupport.shell()
        DeviceSupport.service()
        sh("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS")
        DeviceSupport.resetScreens()
        priorAudio = shell.getAudioMode(SETTINGS)!!
        testTasks.modelFactory = { _, _ -> model }
        testTasks.lightModelFactory = { _, _ -> null }
        testTasks.visionModelFactory = { _, _ -> null }
    }

    @After
    fun tearDown() {
        TaskService.cancel(context)
        pollUntil(10_000) { DeviceTaskState.state.value.takeIf { !it.running() } }
        // On cancel the app stays on the main screen (not pulled away from in front of the user); on the test device the test closes it itself
        if (settingsTask >= 0 && shell.topTaskId(Display.DEFAULT_DISPLAY) == settingsTask) sh("am force-stop $SETTINGS")
        testTasks.modelFactory = TaskEnvironment.defaultModelFactory
        testTasks.lightModelFactory = TaskEnvironment.defaultLightModelFactory
        testTasks.visionModelFactory = TaskEnvironment.defaultVisionModelFactory
    }

    private fun TaskState.running() = this !is TaskState.Succeeded && this !is TaskState.Failed && this !is TaskState.Cancelled

    private fun awaitState(predicate: (TaskState) -> Boolean): TaskState =
        pollUntil(10_000) { DeviceTaskState.state.value.takeIf(predicate) } ?: error("state never matched: ${DeviceTaskState.state.value}")

    /**
     * When this app has many notifications, the system automatically adds a group summary (no title, no buttons), which may reuse the same channel and must be skipped;
     * the earlier "gets an empty title when run after other tests" was exactly this summary being picked up.
     */
    private fun attentionRecord() = context.getSystemService(NotificationManager::class.java).activeNotifications
        .firstOrNull { it.notification.channelId == TaskService.CHANNEL_ATTENTION && it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0 }

    private fun attention(): Notification? = attentionRecord()?.notification

    private fun attentionActions(): List<String>? = attention()?.actions?.map { it.title.toString() }

    /**
     * Taps a notification button: the button should open the UI-less [TakeoverActivity] (so the notification shade collapses), which forwards it to the task service.
     * If the test process sends the button's PendingIntent itself, it is blocked by the background Activity start restriction (tapping from the notification shade isn't restricted),
     * so after checking the button's target, this starts it directly with the same Intent.
     */
    private fun tapAttentionAction(title: String, action: String) {
        val a = attention()?.actions?.firstOrNull { it.title.toString() == title } ?: error("no action $title: ${attentionActions()}")
        assertTrue(a.actionIntent.isActivity)
        context.startActivity(Intent(context, TakeoverActivity::class.java).setAction(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun attentionTitle(): String? = attention()?.extras?.getCharSequence("android.title")?.toString()

    @Test
    fun handOverMovesToMainAndBack() {
        TaskService.start(context, "测试接管")
        model.awaitCall()
        model.feed("phone_launch_app", """{"package":"$SETTINGS"}""")
        val launched = model.awaitCall()
        val displayId = testTasks.agentDisplayId.value
        assertTrue("no agent display; launch said: " + launched.messages.lastOrNull { it.role == Role.Tool }?.parts, displayId > 0)
        val appTask = shell.topTaskId(displayId)
        assertTrue(appTask >= 0)
        assertEquals(AudioMuteLedger.MUTED_MODE, pollUntil(5_000) { shell.getAudioMode(SETTINGS)?.takeIf { it == AudioMuteLedger.MUTED_MODE } })
        // After opening a Settings subpage, request a takeover on it. Some systems open subpages in another task (an app's sign-in and payment pages often do too),
        // and the takeover should move the topmost task on the virtual display, the one the user has to handle
        sh("am start --display $displayId -a android.settings.DISPLAY_SETTINGS")
        settingsTask = pollUntil(3_000) { shell.topTaskId(displayId).takeIf { it != appTask } } ?: appTask
        android.util.Log.i("TakeoverTest", "app task $appTask, sub-page task $settingsTask")

        model.feed("hand_to_user", """{"reason":"captcha","message":"请完成页面上的验证"}""")
        assertEquals(TaskState.WaitingTakeover("captcha", "请完成页面上的验证"), awaitState { it is TaskState.WaitingTakeover })
        assertEquals("需要你处理:验证码", pollUntil(5_000) { attentionTitle() })
        assertEquals(listOf("我来处理", "跳过", "取消任务"), pollUntil(5_000) { attentionActions() })

        // "I'll handle it": Settings is on top of the main screen and can make sound; this move is intentional and doesn't count as taken by the user
        tapAttentionAction("我来处理", TaskService.ACTION_TAKE_OVER)
        assertEquals(settingsTask, pollUntil(5_000) { shell.topTaskId(Display.DEFAULT_DISPLAY).takeIf { it == settingsTask } })
        assertEquals(priorAudio, pollUntil(5_000) { shell.getAudioMode(SETTINGS)?.takeIf { it == priorAudio } })
        assertEquals(listOf("处理好了", "我自己做完了", "取消任务"),
            pollUntil(5_000) { attentionActions()?.takeIf { it.size == 3 } })
        Thread.sleep(1_500) // Let the "moved away" polling run at least two rounds
        assertTrue(DeviceTaskState.state.value.toString(), DeviceTaskState.state.value is TaskState.WaitingTakeover)
        assertEquals(Takeover.Stage.HandedOver, DeviceTaskState.takeoverStage.value)

        // "Done" (the on-screen button goes through the same entry point): back to the virtual display, muted again, and the Agent gets a prompt to verify first
        TaskService.handBack(context)
        val history = model.awaitCall().messages
        assertEquals(settingsTask, pollUntil(5_000) { shell.topTaskId(displayId).takeIf { it == settingsTask } })
        assertTrue(shell.topTaskId(Display.DEFAULT_DISPLAY) != settingsTask)
        assertEquals(AudioMuteLedger.MUTED_MODE, shell.getAudioMode(SETTINGS))
        // The hand-back result is the tool result of hand_to_user: complete, and asks to verify first
        val last = history.last()
        assertEquals(Role.Tool, last.role)
        val text = last.parts.filterIsInstance<Part.ToolResult>().single().content
        assertTrue(text, "\"outcome\":\"complete\"" in text && AgentLoop.HANDBACK_NOTE in text)
        assertEquals(true, pollUntil(3_000) { if (attentionActions() == null) true else null })

        model.feed("phone_observe")
        val afterObserve = model.awaitCall().messages
        val result = afterObserve.last { it.role == Role.Tool }.parts.filterIsInstance<Part.ToolResult>().single()
        assertTrue(result.content, "\"currentApp\":\"$SETTINGS\"" in result.content)

        // The answer quotes the name of an element just read. On the product path answers aren't sent for a separate check (see TaskServiceTest.answerHandedOverWithoutReview), and the outcome is a completion handed over as is
        val quote = Regex("\"name\":\"([^\"\\\\]{2,40})\"").findAll(result.content).map { it.groupValues[1].substringBefore(',') }
            .firstOrNull { n -> n.count { it.isLetter() } >= 2 && n.none { it.isDigit() } } ?: error("no element name on screen: ${result.content}")
        val answer = "done,设置里有「$quote」"
        model.answer(answer)
        val end = pollUntil(15_000) { DeviceTaskState.state.value.takeIf { !it.running() } }
        assertTrue("$end", end is TaskState.Succeeded && end.answer == answer)
        // The state becomes ended first; restoring sound happens in the wrap-up, so wait for busy to turn back to false before checking
        pollUntil(10_000) { DeviceTaskState.busy.value.takeIf { !it } }
        assertEquals(priorAudio, shell.getAudioMode(SETTINGS))
    }

    /** Opens Settings and requests a takeover, waiting until the notification appears; returns the Agent's virtual display ID. */
    private fun requestTakeover(): Int {
        TaskService.start(context, "测试接管")
        model.awaitCall()
        model.feed("phone_launch_app", """{"package":"$SETTINGS"}""")
        val launched = model.awaitCall()
        val displayId = testTasks.agentDisplayId.value
        assertTrue("no agent display; launch said: " + launched.messages.lastOrNull { it.role == Role.Tool }?.parts, displayId > 0)
        settingsTask = shell.topTaskId(displayId)
        assertTrue(settingsTask >= 0)
        model.feed("hand_to_user", """{"reason":"login","message":"请在设置里看一下"}""")
        awaitState { it is TaskState.WaitingTakeover }
        pollUntil(5_000) { attentionActions() } ?: error("no takeover notification")
        return displayId
    }

    // The tool result may be followed by context Mika adds itself (this step's screen image, app knowledge); there must be no user words
    private fun lastToolResult(history: List<Message>): String {
        val i = history.indexOfLast { it.role == Role.Tool }
        assertTrue("no tool result: " + history.map { "${it.role}/${it.author}:" + it.parts.joinToString("|") { p -> p.toString().take(120) } }, i >= 0)
        assertTrue(history.drop(i + 1).toString(), history.drop(i + 1).all { it.author == Author.Mika })
        return history[i].parts.filterIsInstance<Part.ToolResult>().single().content
    }

    private fun mainWindows(): String = DeviceSupport.service().windowsOn(Display.DEFAULT_DISPLAY).joinToString {
        "${it.root?.packageName}@${Rect().also(it::getBoundsInScreen).toShortString()}"
    }

    @Test
    fun skipButtonPresent() {
        requestTakeover()
        assertEquals(listOf("我来处理", "跳过", "取消任务"), attentionActions())
        tapAttentionAction("跳过", TaskService.ACTION_SKIP)
        val text = lastToolResult(model.awaitCall().messages)
        assertTrue(text, "\"outcome\":\"skipped\"" in text && "\"reason\":\"takeover_skipped\"" in text)
        // Never taken over, so the app stayed on the virtual display the whole time
        assertTrue(shell.topTaskId(Display.DEFAULT_DISPLAY) != settingsTask)
    }

    @Test
    fun handBackReportsInputCount() {
        requestTakeover()
        tapAttentionAction("我来处理", TaskService.ACTION_TAKE_OVER)
        assertEquals(settingsTask, pollUntil(5_000) { shell.topTaskId(Display.DEFAULT_DISPLAY).takeIf { it == settingsTask } })
        assertEquals(Takeover.Stage.HandedOver, pollUntil(5_000) { DeviceTaskState.takeoverStage.value.takeIf { it == Takeover.Stage.HandedOver } })

        // The user taps that app twice on the main screen: open an entry, go back, open it again
        repeat(2) { i ->
            val target = pollUntil(5_000) { DeviceSupport.userTappable(Display.DEFAULT_DISPLAY, SETTINGS) } ?: error("tap $i: nothing clickable in settings on the main screen; windows: " + mainWindows() + "; clickables: " + DeviceSupport.describeClickables(Display.DEFAULT_DISPLAY, SETTINGS))
            assertTrue("tap landed on Mika's own window", DeviceSupport.tapAsUser(Display.DEFAULT_DISPLAY, target.centerX(), target.centerY()))
            Thread.sleep(1_000)
            if (i == 0) {
                sh("input -d ${Display.DEFAULT_DISPLAY} keyevent KEYCODE_BACK")
                Thread.sleep(1_000)
            }
        }

        TaskService.handBack(context)
        val text = lastToolResult(model.awaitCall().messages)
        assertTrue(text, "\"outcome\":\"complete\"" in text)
        val count = Regex("\"inputCount\":(\\d+)").find(text)?.groupValues?.get(1)?.toInt() ?: error("no inputCount: $text")
        assertTrue(text, count >= 2)
        assertTrue(text, "\"stoppedAt\":" in text)
    }
}
