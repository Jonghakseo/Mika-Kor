// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat

import com.wangzan101.mika.core.agent.Turn
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.async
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
import kotlin.coroutines.EmptyCoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class ProjectDeleterTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Deleting a project does not delete the child conversations opened by dispatches from front desk conversations in it (they stay and return to the list): the impact counts them truthfully, and the same child is not counted twice. */
    @Test fun impactCountsDeskChildrenThatAreKept() = runTest {
        val projects = ProjectStore(tmp.newFolder("projects"))
        val conversations = ConversationStore(tmp.newFolder("chats"))
        val p1 = projects.create("科研").getOrThrow()
        conversations.append("d1", Turn("q1", "a1", "desk"))
        conversations.setProject("d1", p1.id)
        conversations.append("d2", Turn("q2", "a2", "desk"))
        conversations.setProject("d2", p1.id)
        conversations.append("k1", Turn("q3", "a3", "succeeded"))
        conversations.append("k2", Turn("q4", "a4", "succeeded"))
        conversations.setProject("k2", p1.id)
        conversations.setDeskParent("k1", "d1")
        conversations.setDeskParent("k2", "d2")
        val active = MutableStateFlow<List<String>>(emptyList())
        val deleter = ProjectDeleter(
            projects, conversations, active,
            cancelTasks = {}, schedulesOf = { emptyList() }, deleteProjectWorkspace = {},
            stopWaitMs = 5_000, io = EmptyCoroutineContext, onDeleted = { _, _ -> },
        )
        assertEquals(ProjectDeleteImpact(conversations = 2, runningTasks = 0, schedules = 0, keptChildren = 2), deleter.impact(p1.id))
        deleter.delete(p1.id)
        assertEquals(setOf("k1", "k2"), conversations.list(includeArchived = true).map { it.id }.toSet())
    }

    @Test fun impactAndDeleteStopActiveMembersDeleteHistoryAndRemoveProjectWorkspace() = runTest {
        val projects = ProjectStore(tmp.newFolder("projects"))
        val conversations = ConversationStore(tmp.newFolder("chats"))
        val p1 = projects.create("科研").getOrThrow()
        val p2 = projects.create("日常").getOrThrow()

        conversations.append("c1", Turn("q1", "a1", "succeeded"))
        conversations.setProject("c1", p1.id)
        conversations.append("c2", Turn("q2", "a2", "succeeded"))
        conversations.setProject("c2", p1.id)
        conversations.append("other", Turn("q3", "a3", "succeeded"))
        conversations.setProject("other", p2.id)

        val active = MutableStateFlow(listOf("c1", "other"))
        val cancelled = mutableListOf<String>()
        val deletedWorkspaces = mutableListOf<String>()
        var onDeletedArgs: Pair<String, List<String>>? = null
        val deleter = ProjectDeleter(
            projects, conversations, active,
            cancelTasks = { cancelled += it },
            schedulesOf = { id -> if (id == "c2") listOf("sched-1", "sched-2") else emptyList() },
            deleteProjectWorkspace = { deletedWorkspaces += it },
            stopWaitMs = 5_000,
            io = EmptyCoroutineContext,
            onDeleted = { pid, ids -> onDeletedArgs = pid to ids },
        )

        assertEquals(ProjectDeleteImpact(conversations = 2, runningTasks = 1, schedules = 2), deleter.impact(p1.id))

        val emittedDeletion = async { projects.deletions.take(1).let { flow ->
            var got: String? = null
            flow.collect { got = it }
            got
        } }
        runCurrent()

        val job = launch { deleter.delete(p1.id) }
        runCurrent()
        assertEquals(listOf("c1"), cancelled)
        assertTrue(deletedWorkspaces.isEmpty())

        active.value = listOf("other")
        job.join()

        assertEquals(p1.id, emittedDeletion.await())
        assertNull(projects.get(p1.id))
        assertEquals(listOf("other"), conversations.list().map { it.id })
        assertNull(conversations.projectId("c1"))
        assertNull(conversations.projectId("c2"))
        assertEquals(listOf(p1.id), deletedWorkspaces)
        assertEquals(p1.id, onDeletedArgs?.first)
        assertEquals(setOf("c1", "c2"), onDeletedArgs?.second?.toSet())
        assertFalse(projects.get(p2.id) == null)
    }

    /**
     * A task in the project has not wrapped up after the wait limit (15 seconds): the member conversation is deleted anyway. Only afterwards does the old task write back its cancel turn
     * (the run recorded the pre-deletion epoch when created), and it is not revived as an orphan conversation with no project; conversations outside the project are unaffected.
     */
    @Test fun memberTaskThatOutlivesTheWaitCannotWriteBackAnOrphanConversation() = runTest {
        val projects = ProjectStore(tmp.newFolder("projects"))
        val conversations = ConversationStore(tmp.newFolder("chats"))
        val p = projects.create("科研").getOrThrow()
        conversations.append("m1", Turn("q1", "a1", "succeeded"))
        conversations.setProject("m1", p.id)
        conversations.append("m2", Turn("q2", "a2", "succeeded"))
        conversations.setProject("m2", p.id)
        conversations.append("other", Turn("q3", "a3", "succeeded"))
        val staleEpoch = conversations.epoch("m1")
        val otherEpoch = conversations.epoch("other")

        val active = MutableStateFlow(listOf("m1"))
        val job = launch {
            ProjectDeleter(
                projects, conversations, active,
                cancelTasks = {}, schedulesOf = { emptyList() }, deleteProjectWorkspace = {},
                io = EmptyCoroutineContext,
            ).delete(p.id)
        }
        runCurrent()
        // Wait limit reached (production default 15 seconds, virtual time here) and the task has not wrapped up: delete anyway
        advanceTimeBy(15_001)
        job.join()
        assertNull(projects.get(p.id))
        assertEquals(listOf("other"), conversations.list(includeArchived = true).map { it.id })

        // Only now does the old member task wrap up: this turn is rejected by the epoch and does not become an orphan conversation without a project
        conversations.append("m1", Turn("q1", "", "cancelled", runId = "r-old"), runEpoch = staleEpoch)
        conversations.append("m2", Turn("q2", "", "cancelled", runId = "r-old-2"), runEpoch = staleEpoch)
        assertEquals(listOf("other"), conversations.list(includeArchived = true).map { it.id })
        assertNull(conversations.projectId("m1"))

        // Conversations outside the project that were never deleted write as usual
        conversations.append("other", Turn("q4", "a4", "succeeded"), runEpoch = otherEpoch)
        assertEquals(listOf("q3", "q4"), conversations.turns("other").map { it.userText })
    }

    /** A new conversation sent its first message and the task is still running: it has a `.project` sidecar, its first turn is written to the conversation file only when the task wraps up, and it is a conversation in the project too. */
    @Test fun deleteAlsoStopsAndRemovesAMemberWhoseFirstTurnIsNotSavedYet() = runTest {
        val projects = ProjectStore(tmp.newFolder("projects"))
        val conversations = ConversationStore(tmp.newFolder("chats"))
        val p = projects.create("科研").getOrThrow()
        val p2 = projects.create("日常").getOrThrow()
        // Same as ChatViewModel.begin: the sidecar is written before handing over to the service
        conversations.setProject("fresh", p.id)
        // Ones in other projects that likewise have not saved their first turn do not count
        conversations.setProject("elsewhere", p2.id)
        conversations.append("other", Turn("q", "a", "succeeded"))

        val active = MutableStateFlow(listOf("fresh", "elsewhere", "other"))
        val cancelled = mutableListOf<String>()
        var onDeletedArgs: Pair<String, List<String>>? = null
        val deleter = ProjectDeleter(
            projects, conversations, active,
            cancelTasks = { cancelled += it },
            schedulesOf = { emptyList() },
            deleteProjectWorkspace = {},
            stopWaitMs = 5_000,
            io = EmptyCoroutineContext,
            onDeleted = { pid, ids -> onDeletedArgs = pid to ids },
        )

        assertEquals(listOf("fresh"), deleter.memberConversationIds(p.id))
        assertEquals(ProjectDeleteImpact(conversations = 1, runningTasks = 1, schedules = 0), deleter.impact(p.id))

        val job = launch { deleter.delete(p.id) }
        runCurrent()
        assertEquals(listOf("fresh"), cancelled)
        // When the task stops it writes this turn as usual, and only then exits
        conversations.append("fresh", Turn("q", "", "cancelled"))
        active.value = listOf("elsewhere", "other")
        job.join()

        assertNull(projects.get(p.id))
        assertNull(conversations.projectId("fresh"))
        assertEquals(listOf("other"), conversations.list(includeArchived = true).map { it.id })
        assertEquals(listOf("fresh"), onDeletedArgs?.second)
        assertEquals(p2.id, conversations.projectId("elsewhere"))
    }
}
