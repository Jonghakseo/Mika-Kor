// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import com.wangzan101.mika.core.run.RunId
import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.core.run.RunPhase
import com.wangzan101.mika.core.run.StoredRun
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class FileRunStateStoreTest {
    @Test fun failedWriteLeavesMemoryAsOnDisk() {
        val dir = Files.createTempDirectory("mika-run-store").toFile()
        try {
            // The ledger path is taken by a non-empty directory: the rename to disk is bound to fail
            val file = dir.resolve("runs.json").apply { mkdirs(); resolve("x").writeText("x") }
            val store = FileRunStateStore(file)
            val failed = runCatching { store.save(StoredRun(RunId("run-1"), "thread-1", "任务原话", RunPhase.Running)) }
            assertTrue(failed.isFailure)
            assertEquals(null, store.get(RunId("run-1")))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun savedReplyAndUnfinishedMarkerSurviveReopen() {
        val dir = Files.createTempDirectory("mika-run-store").toFile()
        try {
            val file = dir.resolve("runs.json")
            val first = FileRunStateStore(file)
            val peer = ChannelPeer("discord", "owner", "thread-1", group = "group", replyReference = "message-1")
            first.save(StoredRun(RunId("run-1"), "thread-1", "任务原话", RunPhase.Aftercare,
                reply = "回答原文", deliveryId = "delivery-1", roundInProgress = true,
                triggerWindowKey = "plan:1000", runSucceeded = false,
                channelPeer = peer, channelMessageId = "message-1",
                userText = "明天会下雨吗", followUpId = "followup-1", recordId = "20261107-010203-abc123"))
            val reopened = FileRunStateStore(file)
            assertEquals("回答原文", reopened.get(RunId("run-1"))?.reply)
            assertEquals("delivery-1", reopened.get(RunId("run-1"))?.deliveryId)
            assertEquals("plan:1000", reopened.get(RunId("run-1"))?.triggerWindowKey)
            assertEquals(false, reopened.get(RunId("run-1"))?.runSucceeded)
            assertEquals(peer, reopened.get(RunId("run-1"))?.channelPeer)
            assertEquals("message-1", reopened.get(RunId("run-1"))?.channelMessageId)
            assertEquals("明天会下雨吗", reopened.get(RunId("run-1"))?.userText)
            assertEquals("followup-1", reopened.get(RunId("run-1"))?.followUpId)
            assertEquals("20261107-010203-abc123", reopened.get(RunId("run-1"))?.recordId)
            assertEquals(1, reopened.interruptUnfinished().size)
            assertEquals(RunPhase.Interrupted, FileRunStateStore(file).get(RunId("run-1"))?.phase)
            // The ledger only records phase and delivery: it does not store the context sent to the model (images, raw arguments and keys are never persisted)
            assertFalse(file.readText().contains("\"context\""))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun oldFileWithContextSnapshotStillLoadsAndDropsIt() {
        val dir = Files.createTempDirectory("mika-run-store").toFile()
        try {
            val file = dir.resolve("runs.json")
            file.writeText("""[{"id":"run-1","threadId":"t","goal":"g","phase":"running","roundInProgress":true,""" +
                """"context":{"messages":[],"summary":null,"userOriginals":[],"atMs":1}}]""")
            val store = FileRunStateStore(file)
            assertEquals(true, store.get(RunId("run-1"))?.roundInProgress)
            assertEquals(null, store.get(RunId("run-1"))?.userText)
            store.save(store.get(RunId("run-1"))!!.copy(phase = RunPhase.Ended))
            assertFalse(file.readText().contains("\"context\""))
        } finally {
            dir.deleteRecursively()
        }
    }

    /** The conversation epoch recorded when the run was created is persisted with the ledger and survives a restart; old records written before this field existed read as 0. */
    @Test fun conversationEpochSurvivesReopenAndOldRecordsReadAsZero() {
        val dir = Files.createTempDirectory("mika-run-store").toFile()
        try {
            val file = dir.resolve("runs.json")
            FileRunStateStore(file).save(StoredRun(RunId("run-new"), "thread-1", "任务原话", RunPhase.Running, epoch = 2))
            assertEquals(2L, FileRunStateStore(file).get(RunId("run-new"))?.epoch)
            assertTrue(file.readText().contains("\"epoch\":2"))

            file.writeText("""[{"id":"run-old","threadId":"t","goal":"g","phase":"running"}]""")
            assertEquals(0L, FileRunStateStore(file).get(RunId("run-old"))?.epoch)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun saveKeepsLiveRunsAndOnlyMostRecentEnded() {
        val dir = Files.createTempDirectory("mika-run-store").toFile()
        try {
            val file = dir.resolve("runs.json")
            val store = FileRunStateStore(file, maxEnded = 2)
            listOf("run-ended-1", "run-ended-2", "run-ended-3").forEach {
                store.save(StoredRun(RunId(it), "thread-1", "任务原话", RunPhase.Ended))
            }
            store.save(StoredRun(RunId("run-running"), "thread-1", "任务原话", RunPhase.Running))
            store.save(StoredRun(RunId("run-interrupted"), "thread-1", "任务原话", RunPhase.Interrupted))

            // The oldest Ended is pruned; unfinished runs and the latest 2 terminal states are still there
            assertEquals(
                listOf("run-ended-3", "run-running", "run-interrupted"),
                store.all().map { it.id.value },
            )
            assertEquals(null, store.get(RunId("run-ended-1")))
            assertEquals(null, store.get(RunId("run-ended-2")))
            assertEquals(RunPhase.Running, store.get(RunId("run-running"))?.phase)

            // The reopened file matches memory, and the kept records can still be fetched with get
            val reopened = FileRunStateStore(file, maxEnded = 2)
            assertEquals(store.all(), reopened.all())
            assertEquals(RunPhase.Ended, reopened.get(RunId("run-ended-3"))?.phase)
            assertEquals(RunPhase.Running, reopened.get(RunId("run-running"))?.phase)
            assertEquals(RunPhase.Interrupted, reopened.get(RunId("run-interrupted"))?.phase)
        } finally {
            dir.deleteRecursively()
        }
    }
}
