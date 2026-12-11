// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import com.wangzan101.mika.chat.ConversationStore
import com.wangzan101.mika.core.agent.Turn
import com.wangzan101.mika.core.run.RunId
import com.wangzan101.mika.core.run.RunPhase
import com.wangzan101.mika.core.run.StoredRun
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The conversation is deleted while a scheduled task runs, then interruption recovery writes an "uncertain result" turn afterwards: the write carries the conversation epoch from when the run was created,
 * so the deleted conversation doesn't come back to life; a conversation of the same epoch (never deleted) is written as usual.
 */
class TriggerRuntimeTest {
    @get:Rule val tmp = TemporaryFolder()

    private val key = "plan:2026-12-05T08:00"
    private val thread = "thread-plan"
    private val message = "这次运行中断了，结果不明。"
    private val runId = "schedule-uncertain:$key"

    private fun storedRun(threadId: String, epoch: Long) = StoredRun(
        RunId("run-$threadId"), threadId, "看天气", RunPhase.Interrupted, triggerWindowKey = key, epoch = epoch,
    )

    @Test fun uncertainTurnCarriesTheRunEpochSoADeletedConversationStaysDeleted() {
        val dir = tmp.newFolder()
        val beforeRestart = ConversationStore(dir)
        beforeRestart.append(thread, Turn("看天气", "晴", "succeeded"))
        val epoch = beforeRestart.epoch(thread)
        beforeRestart.delete(thread)

        // Recovery after a process restart: a freshly opened ConversationStore with no in-process deleted tombstone, only the epoch on disk;
        // the run was created before the deletion, so the ledger holds the pre-deletion epoch, and this late write is discarded
        val restarted = ConversationStore(dir)
        writeUncertainTurn(listOf(storedRun(thread, epoch)), restarted, thread, "看天气", message, key)

        assertFalse(restarted.exists(thread))
        assertTrue(restarted.turns(thread).isEmpty())
        assertTrue(restarted.list().isEmpty())
        assertEquals(epoch + 1, restarted.epoch(thread))

        // Control case: never deleted, same epoch, written as usual
        val liveThread = "thread-live"
        beforeRestart.append(liveThread, Turn("看天气", "晴", "succeeded"))
        val liveEpoch = beforeRestart.epoch(liveThread)
        writeUncertainTurn(listOf(storedRun(liveThread, liveEpoch)), restarted, liveThread, "看天气", message, key)

        val written = restarted.turns(liveThread).single { it.runId == runId }
        assertEquals("unverified", written.status)
        assertEquals(message, written.outcome)
        assertEquals("看天气", written.userText)
    }

    // On restart recovery: the task dispatched for this time slot is still queued and never started -> dispatch it again, not treated as result unknown
    @Test fun onlyARunStillQueuedBeforeItStartedIsRestarted() {
        val queued = StoredRun(RunId("run-queued"), thread, "看天气", RunPhase.Queued, triggerWindowKey = key)
        assertEquals(queued.id, neverStartedScheduledRun(listOf(queued), key)?.id)

        // One that already started, or that aftercare marked interrupted, is still reported as result unknown; the same for another plan or no record in the ledger
        assertNull(neverStartedScheduledRun(listOf(queued.copy(phase = RunPhase.Running)), key))
        assertNull(neverStartedScheduledRun(listOf(queued.copy(phase = RunPhase.Interrupted)), key))
        assertNull(neverStartedScheduledRun(listOf(queued.copy(triggerWindowKey = "plan:other")), key))
        assertNull(neverStartedScheduledRun(emptyList(), key))
    }
}
