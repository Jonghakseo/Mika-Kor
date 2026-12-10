// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.frontdesk

import com.wangzan101.mika.task.SteerNote
import com.wangzan101.mika.task.SteerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The front desk adds to a subtask through a local steer ([com.wangzan101.mika.task.TaskRun.steer]), not through remote append:
 * remote append requires the task to carry an MCP external ID, which subtasks dispatched by the front desk lack, so that path could never add anything.
 * A real TaskRun can only be built with a running task service, which JVM tests cannot build, so here acceptance is judged from the fate TaskRun.steer records.
 */
class DeskSteerTest {
    private class Steers(private val outcome: SteerState) {
        val notes = mutableListOf<SteerNote>()
        fun steer(text: String, id: String) { notes += SteerNote(id, text, outcome) }
    }

    @Test fun receivedByInboxIsAccepted() {
        val run = Steers(SteerState.Received)
        assertTrue(steerLocally("顺便看明天", run::steer) { run.notes })
        assertEquals("顺便看明天", run.notes.single().text)
    }

    @Test fun deferredToNextIsAccepted() {
        val run = Steers(SteerState.Next)
        assertTrue(steerLocally("顺便看明天", run::steer) { run.notes })
    }

    @Test fun cancelledBecauseStoppedIsRefused() {
        val run = Steers(SteerState.Cancelled)
        assertFalse(steerLocally("顺便看明天", run::steer) { run.notes })
    }

    @Test fun missingNoteIsRefused() {
        assertFalse(steerLocally("顺便看明天", { _, _ -> }) { emptyList() })
    }
}
