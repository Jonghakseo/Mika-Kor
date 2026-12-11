// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.run

import org.junit.Assert.assertEquals
import org.junit.Test

class RunStoreTest {
    @Test fun recoveryMarksOnlyUnfinishedRunsAndNeverRestartsThem() {
        val store = MemoryRunStore()
        val running = StoredRun(RunId("a"), "thread", "send a note", RunPhase.Running, roundInProgress = true)
        val completed = StoredRun(RunId("b"), "thread", "read a file", RunPhase.Ended, reply = "done")
        store.save(running)
        store.save(completed)

        assertEquals(listOf(running), store.interruptUnfinished())
        assertEquals(RunPhase.Interrupted, store.get(running.id)?.phase)
        assertEquals(completed, store.get(completed.id))
        assertEquals(emptyList<StoredRun>(), store.interruptUnfinished())
    }

    // Restart aftercare and task service destruction both go through this one call: queued scheduled runs that never started are left to the scheduler side; other unfinished ones (including queued ordinary tasks) are marked interrupted as before
    @Test fun queuedScheduledRunsAreLeftForTheSchedulerOnEveryInterruptPath() {
        val store = MemoryRunStore()
        val queuedPlan = StoredRun(RunId("q"), "thread", "check weather", RunPhase.Queued, triggerWindowKey = "plan:1")
        val startedPlan = StoredRun(RunId("s"), "thread", "check weather", RunPhase.Running, triggerWindowKey = "plan:2")
        val queuedChat = StoredRun(RunId("c"), "thread", "send a note", RunPhase.Queued)
        listOf(queuedPlan, startedPlan, queuedChat).forEach(store::save)

        assertEquals(setOf(startedPlan.id, queuedChat.id), store.interruptUnfinished().map { it.id }.toSet())
        assertEquals(RunPhase.Queued, store.get(queuedPlan.id)?.phase)
    }
}
