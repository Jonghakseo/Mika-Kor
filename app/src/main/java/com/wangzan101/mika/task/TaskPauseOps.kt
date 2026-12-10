// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import android.widget.Toast
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.core.agent.FailKind
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.run.Channel
import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.core.run.Delivery
import com.wangzan101.mika.core.run.Outbox
import com.wangzan101.mika.core.run.RunOrigin
import com.wangzan101.mika.core.run.RunProvenance
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.settings.MikaPause
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

// Task service: block new tasks and stop current ones when the user pauses Mika

/**
 * The user paused Mika ([MikaPause]): start no new task and take nothing from the queue.
 * Each entry point already checked once before sending the request; this is the second check at the service's door, catching the cases where the user paused after that check but before the request reached the service.
 */
internal fun TaskService.pausedBlocks(): Boolean = MikaPause.get(this).paused()

/**
 * A start request blocked at the door while paused: settle each of its sources one by one, leaving nothing to run automatically after resume.
 * A scheduled occurrence is recorded as "skipped because paused"; one from a computer is reported as failed; a workflow step is recorded as failed (it stops at pending, and the user decides after resume);
 * a queued item is removed from the persistent queue; a channel message is acknowledged first, then gets a best-effort "Paused" reply; one started from the UI shows a notice.
 */
internal fun TaskService.finishPausedStart(
    provenance: RunProvenance,
    triggerKey: String?,
    mcpExternalId: String?,
    workflowAttemptId: String?,
    channelPeer: ChannelPeer?,
    channelMessageId: String?,
    followUp: QueuedFollowUp?,
) {
    val app = application as MikaApp
    triggerKey?.let { TriggerRuntime.skippedPaused(this, it) }
    mcpExternalId?.let {
        app.remoteTasks.ended(it, TaskState.Failed(com.wangzan101.mika.core.run.PauseFlag.REMOTE_MESSAGE, FailKind.Environment), emptyList())
    }
    workflowAttemptId?.let(app::workflowPaused)
    followUp?.let { center.followUps.remove(it.id) }
    val peer = channelPeer ?: followUp?.channelPeer
    val messageId = channelMessageId ?: followUp?.channelMessageId
    if (peer != null && messageId != null) {
        val channel = runCatching { channelFor(peer) }.getOrNull()
        if (channel != null) scope.launch(start = CoroutineStart.UNDISPATCHED) {
            channel.acknowledge(messageId)
            replyPaused(outbox, channel, peer, messageId)
        }
    }
    if (provenance.origin == RunOrigin.Ui && followUp == null) {
        Toast.makeText(this, tr(R.string.pause_blocked_task), Toast.LENGTH_LONG).show()
    }
    // The promise of a foreground start must be kept; when no task is in the foreground, take it down right away, so the "Preparing" notification doesn't flash and vanish
    if (foreground != null || taskState._busy.value) keepForeground()
    else {
        startInForeground(null, preparingNotification())
        stopForeground(android.app.Service.STOP_FOREGROUND_REMOVE)
    }
}

/**
 * The user just paused: stop all running and queued tasks, and also remove the next one in the persistent queue (no hidden queue; nothing starts by itself after resume).
 * Queued ones are recorded as cancelled directly; running ones go through normal cancellation, and each settles its schedule, computer, workflow and channel at its finish.
 */
internal fun TaskService.stopForPause() {
    center.followUps.clear()
    for (run in center.runs()) {
        if (center.cancelIfQueued(run)) cancelQueued(run) else run.cancel()
    }
}

/**
 * The channel owner sent a stop command (#861): stop the running and queued tasks in this channel conversation. Only tasks of the same channel and the same conversation are considered;
 * tasks on the phone, from a computer, or in other conversations are left alone; tasks waiting for someone to handle them on the phone also go through the normal cancel finish.
 */
internal fun TaskService.stopChannelThread(channelId: String, threadId: String) {
    for (run in center.runs()) {
        val peer = run.channelPeer ?: continue
        if (peer.channelId != channelId || peer.threadId != threadId) continue
        if (center.cancelIfQueued(run)) cancelQueued(run) else run.cancel()
    }
    // Also withdraw the messages of the same conversation queued behind the stuck task, or they would start running after the stop
    for (item in center.followUps.pendingFor(threadId)) {
        if (item.channelPeer?.channelId == channelId) center.followUps.cancel(item.id)
    }
}

internal fun ChannelPeer?.sameThread(peer: ChannelPeer) =
    this != null && channelId == peer.channelId && threadId == peer.threadId

/** Reply to a stop command: say how many were stopped, and if none were, say so plainly. Sent through the reliable delivery ledger, only one reply per command; if it can't be sent, let it go. */
internal suspend fun replyStopped(outbox: Outbox, channel: Channel, peer: ChannelPeer, messageId: String, stopped: Int) {
    val text = if (stopped > 0) tr(R.string.channel_stop_reply, stopped) else tr(R.string.channel_stop_none)
    try {
        outbox.deliver(channel, peer, Delivery.Notice("stopped:${peer.channelId}:$messageId", peer.threadId, text))
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
    }
}

/**
 * A new channel message during a pause (the caller has already acknowledged it): reply on a best-effort basis "Mika is paused, this one was not started". Sent through the reliable delivery ledger,
 * only one reply per message; if it can't be sent, let it go, so it neither blocks the acknowledgement nor makes the channel redeliver.
 */
internal suspend fun replyPaused(outbox: Outbox, channel: Channel, peer: ChannelPeer, messageId: String) {
    try {
        outbox.deliver(channel, peer, Delivery.Notice("paused:${peer.channelId}:$messageId", peer.threadId, tr(R.string.pause_channel_reply)))
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
    }
}
