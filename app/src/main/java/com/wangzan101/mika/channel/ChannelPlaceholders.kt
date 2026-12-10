// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.channel

import com.wangzan101.mika.core.run.Delivery
import com.wangzan101.mika.core.run.RunDeliveryIds
import kotlinx.coroutines.CancellationException
import java.util.concurrent.ConcurrentHashMap

/**
 * The "Thinking" placeholder sent in a remote channel when a task is registered. Results and questions are sent as a new message (editing an old message does not push a notification,
 * and it would also sit above the progress updates and images sent in between), after which this task's placeholder is deleted. Tracked per task ([RunDeliveryIds]) rather than per conversation,
 * so several tasks queued in the same conversation each delete their own; the task's record is cleared as soon as its result is sent. [T] is the channel's own message ID.
 */
class ChannelPlaceholders<T : Any> {
    private val byRun = ConcurrentHashMap<String, T>()

    /** [delivery] was just sent as [messageId]; record it if it is the registration acknowledgement. */
    fun sent(delivery: Delivery, messageId: T?) {
        if (messageId == null || !RunDeliveryIds.isAccepted(delivery)) return
        RunDeliveryIds.runKey(delivery)?.let { byRun[it] = messageId }
    }

    /** The result or question has been sent as a new message: delete this task's placeholder; if it can't be deleted, leave it. */
    suspend fun retire(delivery: Delivery, delete: suspend (T) -> Unit) {
        if (delivery !is Delivery.Result && delivery !is Delivery.Ask) return
        val id = RunDeliveryIds.runKey(delivery)?.let(byRun::remove) ?: return
        try {
            delete(id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }
}
