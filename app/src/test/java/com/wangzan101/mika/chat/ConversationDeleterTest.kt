// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat

import com.wangzan101.mika.core.agent.Turn
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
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
import java.io.File
import java.io.IOException
import kotlin.coroutines.EmptyCoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class ConversationDeleterTest {
    @get:Rule val tmp = TemporaryFolder()

    private val active = MutableStateFlow<List<String>>(emptyList())
    private val calls = mutableListOf<String>()
    /** Scheduled task ID → the conversation it is bound to. */
    private val schedules = mutableMapOf("t1" to "a", "t2" to "a", "t3" to "b")
    private val workspaces = mutableSetOf("a", "b")

    private fun deleter(store: ConversationStore) = ConversationDeleter(
        store, active,
        cancelTasks = { calls += "cancel:$it" },
        schedulesOf = { id -> schedules.filterValues { it == id }.keys.sorted() },
        deleteWorkspace = { calls += "workspace:$it"; workspaces.remove(it) },
        stopWaitMs = 5_000,
        io = EmptyCoroutineContext,
    )

    private fun store(): ConversationStore = ConversationStore(tmp.newFolder()).also {
        it.append("a", Turn("查天气", "晴", "succeeded"))
        it.setTitle("a", "天气")
        it.append("b", Turn("订票", "好了", "succeeded"))
    }

    @Test fun impactCountsRunningTaskAndSchedules() {
        val d = deleter(store())
        assertEquals(DeleteImpact(runningTask = false, schedules = 2), d.impact("a"))
        active.value = listOf("b")
        assertEquals(DeleteImpact(runningTask = true, schedules = 1), d.impact("b"))
        assertEquals(DeleteImpact(runningTask = false, schedules = 0), d.impact("c"))
    }

    /** Child conversations opened by a front desk conversation's dispatches are kept when it is deleted (they return to the list): the impact counts them truthfully, so the confirm dialog does not say "everything will be deleted". */
    @Test fun impactCountsDeskChildrenThatAreKept() = runTest {
        val store = store()
        store.append("c1", Turn("订明早的票", "订好了", "succeeded"))
        store.append("c2", Turn("查车次", "查到了", "succeeded"))
        store.setDeskParent("c1", "a")
        store.setDeskParent("c2", "a")
        val d = deleter(store)
        assertEquals(DeleteImpact(runningTask = false, schedules = 2, keptChildren = 2), d.impact("a"))
        assertEquals(0, d.impact("b").keptChildren)
        d.delete("a")
        assertEquals(setOf("b", "c1", "c2"), store.list().map { it.id }.toSet())
    }

    /** No task running: delete its workspace and records, keep scheduled tasks; other conversations untouched; no task is stopped. */
    @Test fun deletesRecordsAndWorkspaceButKeepsSchedules() = runTest {
        val store = store()
        store.setPinned("a", true, at = 1L)
        deleter(store).delete("a")
        assertEquals(listOf("workspace:a"), calls)
        assertEquals(mapOf("t1" to "a", "t2" to "a", "t3" to "b"), schedules)
        assertEquals(setOf("b"), workspaces)
        assertEquals(listOf("b"), store.list().map { it.id })
        assertEquals(null, store.title("a"))
        assertEquals(null, store.pinnedAt("a"))
    }

    /** A task is running: stop it first and wait for it to wrap up (the turn it saves while wrapping up is deleted too), and only then delete files. */
    @Test fun stopsTheRunningTaskAndWaitsForItToEnd() = runTest {
        val store = store()
        active.value = listOf("a", "b")
        val job = launch { deleter(store).delete("a") }
        runCurrent()
        assertEquals(listOf("cancel:a"), calls)
        assertTrue("a" in workspaces)
        // Task wraps up: saves the stopped turn, then is removed from the running list
        store.append("a", Turn("查天气", "已停止", "cancelled"))
        active.value = listOf("b")
        job.join()
        assertEquals("workspace:a", calls.last())
        assertEquals(listOf("b"), store.list().map { it.id })
        assertFalse("a" in workspaces)
    }

    /** Task takes too long to wrap up: delete anyway once the limit is reached. */
    @Test fun givesUpWaitingAfterTheLimit() = runTest {
        val store = store()
        active.value = listOf("a")
        val job = launch { deleter(store).delete("a") }
        advanceTimeBy(4_000)
        assertTrue("a" in workspaces)
        advanceTimeBy(2_000)
        job.join()
        assertEquals(emptyList<Turn>(), store.turns("a"))
        assertFalse("a" in workspaces)
    }

    /**
     * Task still not wrapped up after 15 seconds: delete anyway. Only afterwards does the old task write its cancel/wrap-up turn (with the epoch recorded when the run was created);
     * the deleted conversation stays gone and is not revived.
     */
    @Test fun taskThatOutlivesTheWaitCannotWriteItsEndingBack() = runTest {
        val dir = tmp.newFolder()
        val store = ConversationStore(dir).also {
            it.append("a", Turn("查天气", "晴", "succeeded"))
            it.setProject("a", "proj-shared")
            it.append("b", Turn("订票", "好了", "succeeded"))
        }
        val staleEpoch = store.epoch("a")
        active.value = listOf("a")
        // Uses the production default wait (15 seconds); virtual time advances, no real waiting
        val job = launch {
            ConversationDeleter(store, active,
                cancelTasks = { calls += "cancel:$it" },
                schedulesOf = { id -> schedules.filterValues { it == id }.keys.sorted() },
                deleteWorkspace = { calls += "workspace:$it"; workspaces.remove(it) },
                io = EmptyCoroutineContext,
            ).delete("a")
        }
        runCurrent()
        advanceTimeBy(15_001)
        job.join()
        assertEquals(emptyList<Turn>(), store.turns("a"))

        // The old task wraps up only after the timeout, writing the cancelled turn
        store.append("a", Turn("查天气", "已停止", "cancelled", runId = "r-old"), runEpoch = staleEpoch)

        assertEquals(emptyList<Turn>(), store.turns("a"))
        assertEquals(listOf("b"), store.list().map { it.id })
        assertFalse(File(dir, "a.json").exists())
        assertFalse(File(dir, "a.project").exists())
    }

    /** When a kept plan fires later, only the new result is left under the original ID; the deleted history is not revived. */
    @Test fun futureScheduledResultStartsAFreshConversation() = runTest {
        val store = store()
        val staleEpoch = store.epoch("a")
        deleter(store).delete("a")
        // A run newly fired after deletion gets the incremented new epoch and writes as usual
        val freshEpoch = store.epoch("a")
        store.append("a", Turn("每天查天气", "昨天的", "succeeded"), runEpoch = staleEpoch)
        assertTrue(store.turns("a").isEmpty())
        store.append("a", Turn("每天查天气", "今天晴", "succeeded"), runEpoch = freshEpoch)
        assertEquals(listOf("每天查天气"), store.turns("a").map { it.userText })
        assertEquals(mapOf("t1" to "a", "t2" to "a", "t3" to "b"), schedules)
    }

    /** Records are deleted even if the workspace cannot be (device does not support the runtime environment, etc.). */
    @Test fun recordsAreDeletedEvenIfTheWorkspaceFails() = runTest {
        val store = store()
        ConversationDeleter(store, active, {}, { emptyList() }, { error("no sandbox") }, io = EmptyCoroutineContext).delete("a")
        assertEquals(listOf("b"), store.list().map { it.id })
    }

    @Test fun failedHistoryDeletionLeavesTheWorkspaceForRetry() = runTest {
        val dir = tmp.newFolder()
        val store = ConversationStore(dir)
        store.append("a", Turn("查天气", "晴", "succeeded"))
        assertTrue(File(dir, "a.json.tmp").mkdir())

        assertTrue(runCatching { deleter(store).delete("a") }.exceptionOrNull() is IOException)
        assertTrue("a" in workspaces)
        assertTrue(calls.isEmpty())
    }

    @Test fun deletingProjectConversationDeletesHistoryButKeepsSharedWorkspace() = runTest {
        val store = store()
        store.setProject("a", "proj-shared")
        var removedImportFor: String? = null
        ConversationDeleter(
            store, active,
            cancelTasks = { calls += "cancel:$it" },
            schedulesOf = { emptyList() },
            deleteWorkspace = { calls += "workspace:$it"; workspaces.remove(it) },
            stopWaitMs = 5_000,
            io = EmptyCoroutineContext,
            onDeleted = { removedImportFor = it },
        ).delete("a")

        assertEquals(listOf("b"), store.list().map { it.id })
        assertNull(store.projectId("a"))
        assertTrue("项目成员删对话时不能删共享工作区", "a" in workspaces)
        assertFalse(calls.any { it.startsWith("workspace:") })
        assertEquals("a", removedImportFor)
    }
}
