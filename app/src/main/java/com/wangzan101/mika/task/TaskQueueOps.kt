// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import android.util.Log
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.i18n.tr
import android.os.Build
import com.wangzan101.mika.R
import com.wangzan101.mika.chat.ConversationStore
import com.wangzan101.mika.core.agent.Conversation
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.core.run.Channel
import com.wangzan101.mika.core.run.Delivery
import com.wangzan101.mika.core.run.RunDeliveryIds
import com.wangzan101.mika.core.run.SendOutcome
import com.wangzan101.mika.settings.FeatureFlags
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import com.wangzan101.mika.task.TaskService.Companion.TAG
import com.wangzan101.mika.task.TaskService.Companion.nextResultId
import com.wangzan101.mika.task.TaskService.Companion.notifyDelivery
import com.wangzan101.mika.task.TaskService.Companion.start

// Task service: concurrency slots, follow-up queueing and channel receipts
internal fun TaskService.localDeliveryChannel(scheduled: Boolean) = LocalChannel { _, delivery ->
    if (delivery is Delivery.Ask) {
        center.byConversation(delivery.threadId)?.let(::refreshNotifications)
        SendOutcome.Delivered
    } else {
        val run = center.byConversation(delivery.threadId)
        val resultId = nextResultId()
        val own = delivery !is Delivery.Result ||
            ownResultNotice(delivery, run?.key, run?.state?.value ?: TaskState.Idle, (application as MikaApp).deskReportsEnding)
        notifyDelivery(this, delivery, resultId, scheduled, ownResult = own)
    }
}

/**
 * Whether to post the "Task done" notification itself when a task finishes: not when run [runKey] finishes with [end] and a front desk is following it at this moment and will tell this outcome
 * ([deskReportsEnding]); then the front desk's message is the only voice. Results redelivered after the process died ([Delivery.Result.restored]),
 * and runs that can't be identified, post it themselves as before, like every other case.
 */
internal fun ownResultNotice(
    delivery: Delivery.Result,
    runKey: String?,
    end: TaskState,
    deskReportsEnding: (runKey: String, end: TaskState) -> Boolean,
): Boolean = delivery.restored || runKey == null || !deskReportsEnding(runKey, end)

/**
 * Cap on the total number of tasks: a generous constant (see [TaskCapacity]); the number of tasks operating the phone at once is governed by [seatLimit].
 * Published to [TaskCenterState.parallelLimit] every time it decides between starting and queueing (it holds the same number from creation), so the front desk predicts with the same number.
 */
internal fun TaskService.limit(): ParallelLimit =
    ParallelLimit(TaskCapacity.max(lowRam), null).also { taskState._parallelLimit.value = it }

/**
 * Number of phone seats. Called under the seat and registry locks: it only reads in-memory settings and the [TaskService.lowRam] recorded when the service started,
 * does no blocking reads or writes, and takes no other locks.
 */
internal fun TaskService.seatLimit(): ParallelLimit =
    ParallelCapability.detect(Build.VERSION.SDK_INT, lowRam, FeatureFlags.get(this).parallelMax())

/** The smallest unused slot in the registry; only called under the registry lock. */
internal fun TaskService.freeSlot(): Int {
    val used = center.runs().map { it.slot }.toSet()
    return generateSequence(0) { it + 1 }.first { it !in used }
}

/** If this conversation is idle, start right away; if it still has a task, keep it in the persistent queue and hand it out when that task finishes ([onRunEnded]). Check and keep happen under the same lock. */
internal fun TaskService.deferMessage(threadId: String, text: String, messageId: String) {
    // While paused, don't keep it for the next one: it must not start by itself after resume
    if (pausedBlocks()) return
    val item = QueuedFollowUp(messageId, threadId, text, System.currentTimeMillis(), QueuedSource.Fallback)
    if (center.deferOrStart(threadId, text, messageId, QueuedSource.Fallback)) startFollowUp(item)
    else keepForeground()
}

/** The user explicitly chose "Queue": if this conversation still has a task, write it to the persistent queue; if it just became idle, start right away. */
internal fun TaskService.queueFollowUp(threadId: String, text: String, messageId: String, source: QueuedSource) {
    // Don't queue while paused: once queued, it would start by itself after resume. Also remove the item the caller wrote
    if (pausedBlocks()) {
        center.followUps.remove(messageId)
        finishPausedStart(com.wangzan101.mika.core.run.RunProvenance(), null, null, null, null, null, followUp = null)
        return
    }
    val item = QueuedFollowUp(messageId, threadId, text, System.currentTimeMillis(), source)
    if (center.deferOrStart(threadId, text, messageId, source)) {
        // This conversation just became idle: don't queue first, go straight to startNew; if a task arrives in between, tryStart atomically puts it back in the queue
        startFollowUp(item)
    } else {
        keepForeground()
    }
}

/** Take the next one for this conversation; only one, which startNew registers or puts back. */
internal fun TaskService.drainReady(conversationId: String?) {
    if (pausedBlocks() || teachingBlocks()) return
    center.takeReady(conversationId).forEach(::startFollowUp)
}

/** Start a queued item; first make sure it has been written to disk, and if it can't start, put it back in the queue rather than leaving it in the claim state. */
internal fun TaskService.startFollowUp(item: QueuedFollowUp) {
    if (!center.persistFollowUp(item)) return
    runCatching {
        startNew(item.text, item.conversationId, provenance = item.provenance, followUp = item,
            channelPeer = item.channelPeer, channelMessageId = item.channelMessageId)
    }.onFailure { center.followUps.add(item) }
}

internal fun TaskService.channelFor(peer: ChannelPeer, scheduled: Boolean = false): Channel = when (peer.channelId) {
    LocalChannel.ID -> if (scheduled) scheduledLocalChannel else localChannel
    else -> checkNotNull((application as com.wangzan101.mika.MikaApp).channels.channelFor(peer.channelId)) {
        "unknown channel ${peer.channelId}"
    }
}

/**
 * A plan created in a channel carries the channel that created it when it comes due; the result goes back only if that channel still recognizes this owner and conversation,
 * otherwise (unbound, owner changed) fall back to today's behaviour: the result stays on this phone.
 */
internal fun TaskService.triggerChannelPeer(intent: android.content.Intent): ChannelPeer? {
    val id = intent.getStringExtra(TaskService.EXTRA_CHANNEL_ID) ?: return null
    val peer = ChannelPeer(id, intent.getStringExtra(TaskService.EXTRA_PEER_ID).orEmpty(),
        intent.getStringExtra(TaskService.EXTRA_TRIGGER_CHANNEL_THREAD).orEmpty(), intent.getStringExtra(TaskService.EXTRA_PEER_GROUP))
    val channel = (application as com.wangzan101.mika.MikaApp).channels.channelFor(id) ?: return null
    return peer.takeIf { runCatching { channel.isAlive(it) }.getOrDefault(false) }
}

internal fun TaskService.acknowledgeChannel(peer: ChannelPeer?, messageId: String?) {
    if (peer != null && messageId != null) channelFor(peer).acknowledge(messageId)
}

/**
 * Each newly registered task is acknowledged only once, and run phases are not forwarded. It enters the reliable delivery ledger immediately and takes its place in the send order;
 * the network send happens in the background; a duplicate message creates no task, so it is not acknowledged again.
 */
internal fun TaskService.acceptChannel(run: TaskRun) {
    val peer = run.channelPeer ?: return
    // A task that a scheduled plan sends back to the channel when due is not a message the owner just sent, so don't reply "Received"
    if (run.provenance.origin == com.wangzan101.mika.core.run.RunOrigin.Trigger) return
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
        outbox.deliver(channelFor(peer), peer,
            Delivery.Notice(RunDeliveryIds.accepted(run.key), peer.threadId, tr(R.string.channel_task_accepted)))
    }
}

/** A queued task was cancelled (already removed from the queue): it never started, so record it as cancelled directly; the next one behind it is taken next. */
internal fun TaskService.cancelQueued(run: TaskRun) {
    run.handoffUnconsumed(cancelled = true)
    run.mcpExternalId?.let { (application as com.wangzan101.mika.MikaApp).remoteTasks.ended(it, TaskState.Cancelled, run.steers.value, run.runId.value, run.sharedFiles.value) }
    run.workflowAttemptId?.let { attempt ->
        (application as com.wangzan101.mika.MikaApp).workflowInterrupted(attempt)
    }
    run.triggerWindowKey?.let { key ->
        TriggerRuntime.actionFailed(this, key, Conversation.CANCELLED_OUTCOME)
    }
    run.end(TaskState.Cancelled)
    recordTurn(ConversationStore.shared(this), run, TaskState.Cancelled, null, audios = run.audios.value, videos = run.videos.value)
    run.mcpExternalId = null
    publishRuns()
    tellChannelCancelledWhileQueued(run)
    center.queued().forEachIndexed { i, q -> q.queue(i + 1) }
    drainReady(run.conversationId)
}

/**
 * Send a "Stopped" for a channel task cancelled while queued: a "Thinking" placeholder was sent at registration, placeholders are tracked per task and only deleted when a result or a question is delivered,
 * and a task cancelled while queued skips the finish, so without this the placeholder would stay forever. Best effort, like the registration acknowledgement; if it can't be sent, let it go; a deleted channel doesn't block the cancel either.
 */
internal fun TaskService.tellChannelCancelledWhileQueued(run: TaskRun) {
    val peer = run.channelPeer ?: return
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
        runCatching { outbox.deliver(channelFor(peer), peer, queuedCancelDelivery(peer, run.key, run.conversationId)) }
            .onFailure { Log.w(TAG, "queued cancel notice failed", it) }
    }
}
