// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import com.wangzan101.mika.core.agent.FailKind
import com.wangzan101.mika.core.agent.TaskState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Terminal states the loop reports itself are not written out through publish: terminal states are written only by TaskRun.end after this run's ID is recorded,
 * otherwise the UI would receive the end first with an empty run ID, and the card would have no "See how it went".
 */
class TaskPublishTest {
    @Test fun loopTerminalStatesAreNotPublished() {
        assertFalse(TaskService.loopMayPublish(TaskState.Succeeded("ok")))
        assertFalse(TaskService.loopMayPublish(TaskState.Failed("x", FailKind.GaveUp)))
        assertFalse(TaskService.loopMayPublish(TaskState.Cancelled))
        assertFalse(TaskService.loopMayPublish(TaskState.Idle))
        assertTrue(TaskService.loopMayPublish(TaskState.Running(1, "看屏幕", "phone_observe")))
        assertTrue(TaskService.loopMayPublish(TaskState.WaitingInput("哪个?", null)))
    }
}
