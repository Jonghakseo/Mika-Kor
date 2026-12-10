// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.core.run.Delivery
import com.wangzan101.mika.core.run.RunDeliveryIds

/**
 * The "Stopped" message that a channel task cancelled while queued owes the channel: when a channel task is registered it sends a "Thinking" placeholder; placeholders are tracked per task and
 * deleted only when the result or a question is delivered; a task cancelled while queued never started and skips the finishing part, so without this message the placeholder stays forever.
 * The ID carries the task key ([RunDeliveryIds.result]), so the channel finds and deletes it by the same rules as registration acknowledgements; the wording is the same as for a task stopped after it started.
 */
internal fun queuedCancelDelivery(peer: ChannelPeer, runKey: String, threadId: String): Delivery.Result =
    TaskService.resultDelivery(RunDeliveryIds.result(runKey), threadId, TaskState.Cancelled, null)
