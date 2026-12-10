// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.frontdesk

import com.wangzan101.mika.core.agent.FailKind
import com.wangzan101.mika.core.agent.GateReason
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.safety.gate.ConfirmationRequest
import com.wangzan101.mika.core.safety.gate.IrrevAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FrontDeskTest {
    /** Fake port that only gives states and queue positions; dispatching, adding and the like are not used by the front desk here. */
    private class FakePort : DeskTaskPort {
        val states = HashMap<String, MutableStateFlow<TaskState>>()
        val positions = HashMap<String, Int>()

        fun add(taskId: String, state: TaskState = TaskState.Idle) = MutableStateFlow(state).also { states[taskId] = it }

        override fun dispatch(words: String, note: String, parentConversation: String): DispatchOutcome = error("unused")
        override fun state(taskId: String): StateFlow<TaskState>? = states[taskId]
        override fun queuePosition(taskId: String): Int? = positions[taskId]
        override fun steer(taskId: String, words: String) = false
        override fun answer(taskId: String, words: String) = false
        override fun cancel(taskId: String) = false
    }

    /** Records the reports it receives; [online] false means not online; when [gate] is non-null every delivery suspends until it lets it through (simulating speaking). */
    private class FakeSurface(var online: Boolean = true) : DeskSurface {
        val delivered = mutableListOf<DeskReport>()
        val gates = ArrayDeque<CompletableDeferred<Unit>>()
        var hold = false

        override suspend fun deliver(report: DeskReport): Boolean {
            if (hold) CompletableDeferred<Unit>().also { gates.addLast(it) }.await()
            if (online) delivered += report
            return online
        }
    }

    private class FakeSink : DeskSink {
        val recorded = mutableListOf<Pair<String, DeskReport>>()
        override suspend fun record(conversationId: String, report: DeskReport) {
            recorded += conversationId to report
        }
    }

    private val port = FakePort()
    private val ledger = DeskLedger()
    private val sink = FakeSink()
    private var now = 0L

    private fun TestScope.desk() = FrontDesk("c1", backgroundScope, port, ledger, ReportPolicy(clock = { now }), sink, clock = { now })

    private fun running(narration: String? = null) = TaskState.Running(step = 1, note = "", narration = narration)

    @Test
    fun trackSubscribesAndEmitsReportsToSurface() = runTest {
        val state = port.add("t1")
        val desk = desk()
        val surface = FakeSurface()
        desk.attach(surface)
        desk.track("t1", "订会议室")
        runCurrent()

        state.value = TaskState.WaitingInput("订几点的?", listOf("十点", "十一点"))
        runCurrent()

        assertEquals(listOf(DeskReport(DeskEvent.NeedsAnswer("t1", "订几点的?", listOf("十点", "十一点")), "订会议室")), surface.delivered)
        assertTrue(sink.recorded.isEmpty())
        assertEquals(DeskTaskPhase.NeedsYou, desk.active.value.single().state)
    }

    @Test
    fun reportsFallBackToSinkWhenNoSurface() = runTest {
        val state = port.add("t1")
        val desk = desk()
        desk.track("t1", "订会议室")
        runCurrent()
        state.value = TaskState.WaitingInput("订几点的?")
        runCurrent()

        val offline = FakeSurface(online = false)
        desk.attach(offline)
        state.value = TaskState.Failed("会议室都满了", FailKind.GaveUp)
        runCurrent()

        assertEquals(
            listOf(
                "c1" to DeskReport(DeskEvent.NeedsAnswer("t1", "订几点的?", null), "订会议室"),
                "c1" to DeskReport(DeskEvent.Failed("t1", "会议室都满了"), "订会议室"),
            ),
            sink.recorded,
        )
        assertTrue(offline.delivered.isEmpty())
    }

    @Test
    fun reportWaitsForCurrentReplyAndIsDeliveredOnce() = runTest {
        val state = port.add("t1")
        port.positions["t1"] = 1
        val desk = desk()
        val first = FakeSurface().apply { hold = true }
        desk.attach(first)
        desk.track("t1", "订会议室")
        runCurrent()

        port.positions.remove("t1")
        state.value = running()
        runCurrent()
        state.value = TaskState.WaitingInput("订几点的?")
        runCurrent()
        state.value = TaskState.WaitingConfirmation(confirmation())
        runCurrent()
        // The first is being spoken, the next two are queued, and none has been delivered yet.
        assertEquals(1, first.gates.size)
        assertTrue(first.delivered.isEmpty())

        first.gates.removeFirst().complete(Unit)
        runCurrent()
        first.gates.removeFirst().complete(Unit)
        runCurrent()
        assertEquals(
            listOf(DeskEvent.Started("t1"), DeskEvent.NeedsAnswer("t1", "订几点的?", null)),
            first.delivered.map { it.event },
        )

        // The third is interrupted halfway: the entry point that takes over receives it again, and neither the original entry point nor the sink receives it again.
        val second = FakeSurface()
        desk.attach(second)
        first.gates.removeFirst().completeExceptionally(CancellationException("用户开口了"))
        runCurrent()
        assertEquals(listOf(DeskEvent.NeedsAction("t1", ActionKind.Confirm)), second.delivered.map { it.event })
        assertEquals(2, first.delivered.size)
        assertTrue(sink.recorded.isEmpty())

        // If no new entry point attaches when it is interrupted, it goes to the sink, also only once.
        second.hold = true
        state.value = TaskState.Succeeded("订好了十点的会议室")
        runCurrent()
        desk.attach(FakeSurface(online = false)).close()
        second.gates.removeFirst().completeExceptionally(CancellationException("用户开口了"))
        runCurrent()
        assertEquals(listOf(DeskEvent.Succeeded("t1", "订好了十点的会议室")), sink.recorded.map { it.second.event })
        assertEquals(1, second.delivered.size)
    }

    // Shows who holds it at this moment: a new entry point replaces the previous one; the previous one closing its own handle does not affect the new one, and once the new one closes it is free.
    @Test
    fun attachedShowsWhoHoldsTheDesk() = runTest {
        val desk = desk()
        val first = FakeSurface()
        val second = FakeSurface()
        assertEquals(null, desk.attached.value)
        val a = desk.attach(first)
        assertTrue(desk.attached.value === first)
        val b = desk.attach(second)
        a.close()
        assertTrue(desk.attached.value === second)
        b.close()
        assertEquals(null, desk.attached.value)
    }

    @Test
    fun terminalStopsSubscriptionAndActiveDropsAfterDone() = runTest {
        val state = port.add("t1", running("打开日历"))
        val desk = desk()
        val surface = FakeSurface()
        desk.attach(surface)
        desk.track("t1", "订会议室")
        runCurrent()
        assertEquals(DeskTaskView("t1", "订会议室", DeskTaskPhase.Running, "打开日历", null, listOf("打开日历"), startedAt = 0L, steps = listOf(DeskStep("打开日历", 0L))), desk.active.value.single())

        state.value = TaskState.Succeeded("订好了")
        runCurrent()
        state.value = TaskState.Failed("不该再看到", FailKind.GaveUp)
        runCurrent()

        assertEquals(listOf(DeskEvent.Succeeded("t1", "订好了")), surface.delivered.map { it.event })
        assertEquals(DeskTaskPhase.Done, desk.active.value.single().state)
    }

    /**
     * Started right at dispatch (never queued): the dispatch result already said it is in progress, so the front desk no longer reports "started";
     * the quiet period for progress still counts from the start, so a progress report does not follow right at the beginning.
     */
    @Test
    fun taskStartedRightAwayIsNotReportedAsStarted() = runTest {
        val state = port.add("t1")
        val desk = desk()
        val surface = FakeSurface()
        desk.attach(surface)
        desk.track("t1", "订会议室")
        runCurrent()

        state.value = running("打开日历")
        runCurrent()
        now = 10_000
        state.value = running("找日程")
        runCurrent()
        assertTrue(surface.delivered.isEmpty())

        now = 90_000
        state.value = running("选时间")
        runCurrent()
        assertEquals(listOf(DeskEvent.Progress("t1", "选时间")), surface.delivered.map { it.event })
    }

    @Test
    fun activeKeepsLastThreeDistinctCleanedProgressLines() = runTest {
        val state = port.add("t1", running("打开「日历」 [10,20]"))
        val desk = desk()
        desk.track("t1", "订会议室")
        runCurrent()
        assertEquals(listOf("打开"), desk.active.value.single().recent)

        // A line that differs only in coordinates or quote details is not a new line; a repeated one moves to the end and is not recorded twice.
        for (narration in listOf("打开「日程」 [1,2]", "找日程", "选时间", "找日程", "填标题")) {
            state.value = running(narration)
            runCurrent()
        }
        val view = desk.active.value.single()
        assertEquals(listOf("选时间", "找日程", "填标题"), view.recent)
        assertEquals("填标题", view.line)

        state.value = TaskState.WaitingInput("要订哪一间?", null)
        runCurrent()
        assertEquals(listOf("找日程", "填标题", "要订哪一间?"), desk.active.value.single().recent)
    }

    @Test
    fun activeKeepsEveryStepWithItsTimeAndWhatItWaitsOn() = runTest {
        ledger.add(DeskTaskEntry("t1", "订会议室", "帮我订明天十点的会议室", 0L))
        now = 1_000L
        val state = port.add("t1", running("打开「日历」 [10,20]"))
        val desk = desk()
        desk.track("t1", "订会议室")
        runCurrent()
        for ((at, narration) in listOf(3_000L to "打开「日程」 [1,2]", 5_000L to "找日程", 9_000L to "选时间", 12_000L to "找日程")) {
            now = at
            state.value = running(narration)
            runCurrent()
        }
        now = 15_000L
        state.value = TaskState.WaitingInput("要订「三楼」还是「五楼」那间?", listOf("三楼", "五楼"))
        runCurrent()

        val view = desk.active.value.single()
        assertEquals("帮我订明天十点的会议室", view.goal)
        assertEquals(1_000L, view.startedAt)
        // One that differs only in details is not a new step; coming back to it after something else counts as a new step
        assertEquals(
            listOf(DeskStep("打开", 1_000L), DeskStep("找日程", 5_000L), DeskStep("选时间", 9_000L), DeskStep("找日程", 12_000L),
                DeskStep("要订还是那间?", 15_000L)),
            view.steps,
        )
        assertEquals(DeskNeed("要订「三楼」还是「五楼」那间?", listOf("三楼", "五楼")), view.need)
        assertEquals(15_000L, view.updatedAt)
        // On the task board the front desk sees, the question is verbatim (quoted text and options all there), not the stripped sentence
        assertTrue(DeskBoard.render(desk.active.value)!!, "要订「三楼」还是「五楼」那间? (options: 三楼 | 五楼)" in DeskBoard.render(desk.active.value)!!)

        now = 20_000L
        state.value = TaskState.WaitingTakeover("pay", "要你本人确认付款")
        runCurrent()
        assertEquals(DeskNeed("要你本人确认付款", action = ActionKind.Takeover), desk.active.value.single().need)

        state.value = TaskState.Succeeded("x".repeat(DESK_RESULT_MAX_CHARS + 5))
        runCurrent()
        val done = desk.active.value.single()
        assertEquals(null, done.need)
        assertEquals(6, done.steps.size)
    }

    @Test
    fun seatWaitLineKeepsHolderTitleAndJumpTarget() = runTest {
        port.add("t3", TaskState.Held(GateReason.waitingSeat("等「买菜」用完手机", "c2")))
        val desk = desk()
        desk.track("t3", "订票")
        runCurrent()
        val view = desk.active.value.single()
        assertEquals("等「买菜」用完手机", view.line)
        assertEquals("c2", view.jumpTo)
    }

    @Test
    fun queuedTaskShowsPositionAndReportsStartWhenItsTurnComes() = runTest {
        val state = port.add("t2", TaskState.Held(GateReason.queued("前面还有 1 个")))
        port.positions["t2"] = 1
        val desk = desk()
        val surface = FakeSurface()
        desk.attach(surface)
        desk.track("t2", "查快递")
        runCurrent()
        assertEquals(DeskTaskView("t2", "查快递", DeskTaskPhase.Queued, null, 1), desk.active.value.single().copy(line = null))

        port.positions.remove("t2")
        state.value = running()
        runCurrent()
        assertEquals(listOf(DeskEvent.Started("t2")), surface.delivered.map { it.event })
        assertEquals(DeskTaskView("t2", "查快递", DeskTaskPhase.Running, null, null, startedAt = 0L), desk.active.value.single())
    }

    /**
     * Just dispatched, not yet picked up by the task service (state still Idle) and not in the start queue: it is starting, not queued.
     * If it were recorded as queued, the card would first flash "Queued", and the front desk, looking at the task board, would also tell the user it is "still queued".
     */
    @Test
    fun startingTaskIsNotShownAsQueued() = runTest {
        val state = port.add("t1")
        val desk = desk()
        desk.track("t1", "看设置首页")
        runCurrent()
        assertEquals(DeskTaskView("t1", "看设置首页", DeskTaskPhase.Running, null, null, startedAt = 0L), desk.active.value.single())

        state.value = running()
        runCurrent()
        assertEquals(DeskTaskPhase.Running, desk.active.value.single().state)
    }

    /** Tasks being followed (dispatched or taken back) give true for [FrontDesk.tracks]; ones the port does not know or that were never handed to it give false. */
    @Test
    fun tracksOnlyTasksItFollows() = runTest {
        port.add("t1")
        val desk = desk()
        assertFalse(desk.tracks("t1"))
        desk.track("t1", "看设置首页")
        desk.track("nope", "不认识")
        assertTrue(desk.tracks("t1"))
        assertFalse(desk.tracks("nope"))
    }

    /** Predicted to queue right at dispatch (the port gave a position): when Idle it is still queued, with the position. */
    @Test
    fun idleTaskWithAQueuePositionIsQueued() = runTest {
        port.add("t2")
        port.positions["t2"] = 2
        val desk = desk()
        desk.track("t2", "查快递")
        runCurrent()
        assertEquals(DeskTaskView("t2", "查快递", DeskTaskPhase.Queued, null, 2), desk.active.value.single())
    }

    @Test
    fun restoreResubscribesRunningTasks() = runTest {
        val live = port.add("t1", running("打开日历"))
        port.add("t2", TaskState.Succeeded("查到了"))
        port.add("t3", TaskState.Failed("没网", FailKind.GaveUp))
        val entries = listOf(
            DeskTaskEntry("t1", "订会议室", "帮我订会议室", 1),
            DeskTaskEntry("t2", "查快递", "查一下快递", 2),
            DeskTaskEntry("t3", "看天气", "明天天气", 3),
        )
        val desk = desk()
        val surface = FakeSurface()
        desk.attach(surface)
        desk.restore(entries)
        runCurrent()

        assertEquals(
            listOf(DeskTaskPhase.Running, DeskTaskPhase.Done, DeskTaskPhase.Failed),
            desk.active.value.map { it.state },
        )
        assertEquals(listOf("t1", "t2", "t3"), desk.active.value.map { it.taskId })
        assertTrue(surface.delivered.isEmpty())
        assertTrue(sink.recorded.isEmpty())
        assertEquals(entries, ledger.all())

        live.value = TaskState.WaitingInput("订几点的?")
        runCurrent()
        assertEquals(listOf(DeskReport(DeskEvent.NeedsAnswer("t1", "订几点的?", null), "订会议室")), surface.delivered)
    }

    @Test
    fun trackingATaskThatAlreadyEndedStillReportsItsResult() = runTest {
        port.add("t1", TaskState.Failed("没网", FailKind.GaveUp))
        val desk = desk()
        val surface = FakeSurface()
        desk.attach(surface)
        desk.track("t1", "看天气")
        runCurrent()

        assertEquals(listOf(DeskReport(DeskEvent.Failed("t1", "没网"), "看天气")), surface.delivered)
        assertEquals(DeskTaskPhase.Failed, desk.active.value.single().state)
    }

    @Test
    fun trackingTheSameTaskTwiceSubscribesOnce() = runTest {
        val state = port.add("t1")
        val desk = desk()
        val surface = FakeSurface()
        desk.attach(surface)
        desk.track("t1", "订会议室")
        desk.track("t1", "订会议室")
        runCurrent()
        state.value = TaskState.WaitingInput("订几点的?")
        runCurrent()

        assertEquals(1, surface.delivered.size)
        assertEquals(1, desk.active.value.size)
        assertTrue(ledger.all().isEmpty())
    }

    private fun confirmation() = ConfirmationRequest(IrrevAction.order, target = "会议室", content = "十点", amount = null, app = "calendar")
}
