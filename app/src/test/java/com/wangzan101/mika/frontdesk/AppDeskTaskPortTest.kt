// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.frontdesk

import com.wangzan101.mika.chat.ConversationStore
import com.wangzan101.mika.core.agent.FailKind
import com.wangzan101.mika.core.agent.GateReason
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.agent.Turn
import com.wangzan101.mika.core.frontdesk.DispatchOutcome
import com.wangzan101.mika.task.TaskCapacity
import com.wangzan101.mika.task.TaskCenterState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class AppDeskTaskPortTest {
    @get:Rule val tmp = TemporaryFolder()

    private class FakeRun(override val conversationId: String, initial: TaskState, override val key: String = "run-$conversationId") : DeskRun {
        val flow = MutableStateFlow(initial)
        override val state: StateFlow<TaskState> get() = flow
        val steered = mutableListOf<String>()
        val answered = mutableListOf<String>()
        var cancelled = false
        override fun steer(words: String): Boolean { steered += words; return true }
        override fun answer(words: String) { answered += words }
        override fun cancel() { cancelled = true }
    }

    private data class Start(val words: String, val conversationId: String, val brief: String?)

    private inner class Rig(scope: TestScope, limit: Int = 2, timeoutMs: Long = 60_000) {
        val store = ConversationStore(tmp.newFolder())
        val runs = MutableStateFlow<List<DeskRun>>(emptyList())
        val starts = mutableListOf<Start>()
        val port = AppDeskTaskPort(store, runs, { runs.value }, { w, c, b -> starts += Start(w, c, b) }, { limit },
            scope.backgroundScope, { "没开始" }, { "中断了" }, timeoutMs)
    }

    @Test fun dispatchCreatesLinkedChildAndStartsWithBrief() = runTest {
        val rig = Rig(this)
        val outcome = rig.port.dispatch("帮我订明早的票", "用户偏好靠窗", "p")
        val child = (outcome as DispatchOutcome.Started).taskId
        assertEquals("p", rig.store.deskParent(child))
        assertEquals(listOf(Start("帮我订明早的票", child, "用户偏好靠窗")), rig.starts)
        // Every task goes into a newly created empty child conversation, never into an existing task's conversation where it would be taken as a steer.
        val second = rig.port.dispatch("查天气", "", "p") as DispatchOutcome.Started
        assertTrue(second.taskId != child)
        assertNull(rig.starts.last().brief)
    }

    // Files sent earlier in the front desk conversation go with the task into the child conversation; the description lists the paths so the background can open them directly.
    @Test fun dispatchCarriesEarlierFilesIntoChild() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val starts = mutableListOf<Start>()
        val carried = mutableListOf<Pair<String, String>>()
        val port = AppDeskTaskPort(store, MutableStateFlow(emptyList()), { emptyList() }, { w, c, b -> starts += Start(w, c, b) }, { 2 },
            backgroundScope, { "没开始" }, { "中断了" }, carryFiles = { p, c -> carried += p to c; listOf("/workspace/inbox/a.pdf" to 2048L) })
        val child = (port.dispatch("检查这个 PDF", "用 pdf 技能", "p") as DispatchOutcome.Started).taskId
        assertEquals(listOf("p" to child), carried)
        val brief = starts.single().brief!!
        assertTrue(brief.startsWith("用 pdf 技能\n\n$CARRIED_FILES"))
        assertTrue("/workspace/inbox/a.pdf" in brief)
    }

    // Child conversations dispatched by a front desk conversation in a project (the same for both dispatch paths) join the same project, and the task uses the project's shared workspace; those not in a project stay unbound as before.
    @Test fun childrenJoinTheParentsProject() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val pid = java.util.UUID.randomUUID().toString()
        val port = AppDeskTaskPort(store, MutableStateFlow(emptyList()), { emptyList() }, { _, _, _ -> }, { 4 },
            backgroundScope, { "没开始" }, { "中断了" }, projectOf = { if (it == "p") pid else null })
        val plain = (port.dispatch("查天气", "", "p") as DispatchOutcome.Started).taskId
        val withFiles = (port.dispatchWithFiles("p") { "看看这个文件" } as DispatchOutcome.Started).taskId
        val elsewhere = (port.dispatch("查天气", "", "q") as DispatchOutcome.Started).taskId
        assertEquals(pid, store.projectId(plain))
        assertEquals(pid, store.projectId(withFiles))
        assertNull(store.projectId(elsewhere))
    }

    @Test fun noteIsCappedAtThisLayer() = runTest {
        val rig = Rig(this)
        rig.port.dispatch("查天气", "说".repeat(DESK_NOTE_MAX_CHARS + 50), "p")
        assertEquals(DESK_NOTE_MAX_CHARS, rig.starts.single().brief!!.length)
    }

    // Truncation does not split the two halves of a character (emoji and the like take two chars).
    @Test fun noteCapKeepsSurrogatePairsWhole() = runTest {
        val rig = Rig(this)
        rig.port.dispatch("查天气", "a" + "\uD83D\uDE00".repeat(DESK_NOTE_MAX_CHARS), "p")
        val brief = rig.starts.single().brief!!
        assertEquals(DESK_NOTE_MAX_CHARS - 1, brief.length)
        assertFalse(brief.last().isHighSurrogate())
    }

    @Test fun queuedWhenParallelLimitReached() = runTest {
        val rig = Rig(this, limit = 1)
        rig.runs.value = listOf(FakeRun("other", TaskState.Running(1, "在做")))
        val outcome = rig.port.dispatch("查天气", "", "p")
        assertEquals(DispatchOutcome.Queued((outcome as DispatchOutcome.Queued).taskId, 1), outcome)
        assertEquals(1, rig.port.queuePosition(outcome.taskId))
    }

    // Tasks just dispatched but not yet registered by the service also take a slot, so two dispatches in a row are not both taken as started.
    // The limit is the total number of tasks (not the number of phone seats): with one already running, the second is still predicted to start.
    @Test fun startedWhileUnderTaskTotal() = runTest {
        val rig = Rig(this, limit = com.wangzan101.mika.task.TaskCapacity.TOTAL)
        rig.runs.value = listOf(FakeRun("other", TaskState.Running(1, "在做")))
        assertTrue(rig.port.dispatch("查天气", "", "p") is DispatchOutcome.Started)
    }

    @Test fun unregisteredDispatchCountsTowardLimit() = runTest {
        val rig = Rig(this, limit = 1)
        assertTrue(rig.port.dispatch("查天气", "", "p") is DispatchOutcome.Started)
        assertEquals(1, (rig.port.dispatch("订票", "", "p") as DispatchOutcome.Queued).position)
    }

    // Right after the process starts, before the task service has registered any task, the prediction uses the registry's total task limit: two dispatches in a row are both predicted to start.
    @Test fun freshStateLimitIsTheTaskTotal() = runTest {
        val rig = Rig(this, limit = TaskCenterState(lowRam = false).parallelLimit.value.max)
        val first = rig.port.dispatch("查天气", "", "p")
        val second = rig.port.dispatch("订票", "", "p")
        assertTrue("第一件:$first", first is DispatchOutcome.Started)
        assertTrue("第二件:$second", second is DispatchOutcome.Started)
    }

    // The limit is the very number the registry uses (tighter on low-memory devices): until it is full, every dispatch is predicted to start; one more after that is queued first in line.
    @Test fun freshStateLimitFollowsDeviceMemory() = runTest {
        for (lowRam in listOf(false, true)) {
            val rig = Rig(this, limit = TaskCenterState(lowRam).parallelLimit.value.max)
            repeat(TaskCapacity.max(lowRam)) {
                val outcome = rig.port.dispatch("查天气", "", "p")
                assertTrue("lowRam=$lowRam 第 ${it + 1} 件:$outcome", outcome is DispatchOutcome.Started)
            }
            val extra = rig.port.dispatch("订票", "", "p")
            assertEquals("lowRam=$lowRam:$extra", 1, (extra as? DispatchOutcome.Queued)?.position)
        }
    }

    @Test fun stateFollowsRegisteredRunUntilTerminal() = runTest {
        val rig = Rig(this)
        val child = (rig.port.dispatch("查天气", "", "p") as DispatchOutcome.Started).taskId
        val state = rig.port.state(child)!!
        assertEquals(TaskState.Idle, state.value)
        val run = FakeRun(child, TaskState.Running(1, "打开天气"))
        rig.runs.value = listOf(run)
        runCurrent()
        assertEquals(TaskState.Running(1, "打开天气"), state.value)

        run.flow.value = TaskState.WaitingInput("哪个城市?")
        assertTrue(rig.port.answer(child, "上海"))
        assertEquals(listOf("上海"), run.answered)
        assertFalse(rig.port.steer(child, "顺便看明天"))

        run.flow.value = TaskState.Running(2, "查上海")
        runCurrent()
        assertTrue(rig.port.steer(child, "顺便看明天"))
        assertTrue(rig.port.cancel(child))
        assertTrue(run.cancelled)

        run.flow.value = TaskState.Succeeded("晴")
        runCurrent()
        assertEquals(TaskState.Succeeded("晴"), state.value)
        rig.runs.value = emptyList()
        assertFalse(rig.port.cancel(child))
    }

    @Test fun queuePositionFollowsServiceQueue() = runTest {
        val rig = Rig(this, limit = 1)
        val child = (rig.port.dispatch("查天气", "", "p") as DispatchOutcome.Started).taskId
        val queued = TaskState.Held(GateReason.queued("排队"))
        rig.runs.value = listOf(FakeRun("a", TaskState.Running(1, "x")), FakeRun("b", queued), FakeRun(child, queued))
        assertEquals(2, rig.port.queuePosition(child))
        assertNull(rig.port.queuePosition("a"))
    }

    @Test fun neverRegisteredBecomesFailed() = runTest {
        val rig = Rig(this, timeoutMs = 1_000)
        val child = (rig.port.dispatch("查天气", "", "p") as DispatchOutcome.Started).taskId
        val state = rig.port.state(child)!!
        advanceTimeBy(1_001)
        runCurrent()
        assertEquals(TaskState.Failed("没开始", FailKind.Environment), state.value)
    }

    @Test fun startFailureReportsFailedAndLeavesNoChild() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val port = AppDeskTaskPort(store, MutableStateFlow(emptyList()), { emptyList() }, { _, _, _ -> error("blocked") }, { 2 },
            backgroundScope, { "没开始" }, { "中断了" })
        assertEquals(DispatchOutcome.Failed("blocked"), port.dispatch("查天气", "", "p"))
    }

    // Picked up again when reopening a conversation: an unknown ID gives null; one under a front desk conversation whose task is gone gets a final state from the outcome recorded in the child conversation.
    @Test fun restoredChildUsesRecordedOutcome() = runTest {
        val rig = Rig(this)
        assertNull(rig.port.state("stranger"))
        rig.store.append("c1", Turn("查天气", "晴", "succeeded"))
        rig.store.setDeskParent("c1", "p")
        assertEquals(TaskState.Succeeded("晴"), rig.port.state("c1")!!.value)
        rig.store.append("c2", Turn("订票", "", "cancelled"))
        rig.store.setDeskParent("c2", "p")
        assertEquals(TaskState.Cancelled, rig.port.state("c2")!!.value)
    }

    // A child conversation whose process died midway: the task is gone and no outcome was recorded, so it gets the interrupted final state directly, without waiting for registration and without reporting "not started" a minute later.
    @Test fun adoptedChildWithoutRunOrRecordIsInterruptedAtOnce() = runTest {
        val rig = Rig(this, timeoutMs = 1_000)
        rig.store.setDeskParent("c3", "p")
        val state = rig.port.state("c3")!!
        assertEquals(TaskState.Failed("中断了", FailKind.Interrupted), state.value)
        advanceTimeBy(1_001)
        runCurrent()
        assertEquals(TaskState.Failed("中断了", FailKind.Interrupted), state.value)
    }

    // A picked-up child conversation does not count as a "just dispatched, not yet registered" placeholder: even with a limit of 1, a new one can still start.
    @Test fun adoptedChildDoesNotHoldASlot() = runTest {
        val rig = Rig(this, limit = 1)
        rig.store.setDeskParent("c3", "p")
        rig.port.state("c3")
        assertTrue(rig.port.dispatch("查天气", "", "p") is DispatchOutcome.Started)
    }

    // The task is still in the service when picked up: count only the service's copy, not once more as unregistered.
    // The port only recognizes the run it follows: another task started in the child conversation after the wrap-up (another run) does not count as followed.
    @Test fun followedTaskOfIsBoundToTheRunItMirrors() = runTest {
        val rig = Rig(this)
        val child = (rig.port.dispatch("查天气", "", "p") as DispatchOutcome.Started).taskId
        assertNull(rig.port.followedTaskOf("k1"))
        val first = FakeRun(child, TaskState.Running(1, "打开天气"), key = "k1")
        rig.runs.value = listOf(first)
        runCurrent()
        assertEquals(child, rig.port.followedTaskOf("k1"))

        first.flow.value = TaskState.Succeeded("晴")
        runCurrent()
        rig.runs.value = listOf(FakeRun(child, TaskState.Running(1, "再查一次"), key = "k2"))
        runCurrent()
        assertNull(rig.port.followedTaskOf("k2"))
        assertNull(rig.port.followedTaskOf("nope"))
    }

    // Picked up: if the task is still running, follow that run; if it has already wrapped up, follow no run.
    @Test fun adoptedChildIsBoundOnlyWhileItsRunIsLive() = runTest {
        val rig = Rig(this)
        rig.runs.value = listOf(FakeRun("c5", TaskState.Running(1, "在做"), key = "k5"))
        rig.store.setDeskParent("c5", "p")
        rig.store.setDeskParent("c6", "p")
        rig.store.append("c6", Turn("查天气", "晴", "succeeded"))
        rig.port.state("c5")
        rig.port.state("c6")
        runCurrent()
        assertEquals("c5", rig.port.followedTaskOf("k5"))
        assertNull(rig.port.followedTaskOf("run-c6"))
    }

    @Test fun adoptedLiveChildIsCountedOnce() = runTest {
        val rig = Rig(this, limit = 2)
        rig.runs.value = listOf(FakeRun("c4", TaskState.Running(1, "在做")))
        rig.store.setDeskParent("c4", "p")
        assertEquals(TaskState.Running(1, "在做"), rig.port.state("c4")!!.value)
        assertTrue(rig.port.dispatch("查天气", "", "p") is DispatchOutcome.Started)
    }
    // Dispatch with files: first open the child conversation under the front desk conversation, start only after the files are in place; the service gets the user's words given after placing them, with no description
    @Test fun dispatchWithFilesOpensTheChildFirstAndStartsAfterPrepare() = runTest {
        val rig = Rig(this)
        var prepared: String? = null
        val outcome = rig.port.dispatchWithFiles("p") { child ->
            prepared = child
            assertEquals("p", rig.store.deskParent(child))
            assertTrue(rig.starts.isEmpty())
            "看合同\n附件:/workspace/inbox/a.pdf(1 B)"
        }
        val child = (outcome as DispatchOutcome.Started).taskId
        assertEquals(prepared, child)
        assertEquals(listOf(Start("看合同\n附件:/workspace/inbox/a.pdf(1 B)", child, null)), rig.starts)
        // It takes a parallel slot like any other dispatch
        assertTrue(rig.port.dispatch("查天气", "", "p") is DispatchOutcome.Started)
        assertTrue(rig.port.dispatch("订票", "", "p") is DispatchOutcome.Queued)
    }

    // Files were not placed (or there was an error): not handed to the service, and the child conversation is deleted
    @Test fun dispatchWithFilesThatFailToPrepareLeaveNoChild() = runTest {
        val rig = Rig(this)
        var child: String? = null
        val outcome = rig.port.dispatchWithFiles("p") { child = it; null }
        assertTrue(outcome is DispatchOutcome.Failed)
        assertTrue(rig.starts.isEmpty())
        assertNull(rig.store.deskParent(child!!))
        val thrown = rig.port.dispatchWithFiles("p") { error("disk full") }
        assertEquals(DispatchOutcome.Failed("disk full"), thrown)
        assertTrue(rig.starts.isEmpty())
    }
}
