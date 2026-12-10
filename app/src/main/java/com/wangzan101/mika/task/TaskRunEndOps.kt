// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import com.wangzan101.mika.diag.MikaLog
import com.wangzan101.mika.core.run.RunOrigin
import com.wangzan101.mika.core.trigger.TriggerWindowState
import android.app.Service.STOP_FOREGROUND_REMOVE

import com.wangzan101.mika.i18n.tr
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.util.Log
import com.wangzan101.mika.R
import com.wangzan101.mika.chat.ConversationStore
import com.wangzan101.mika.memory.MemoryRuntime
import com.wangzan101.mika.chat.SharedFile
import com.wangzan101.mika.core.agent.Conversation
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.agent.Turn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.update
import com.wangzan101.mika.core.cap.web.KeptPageClose
import com.wangzan101.mika.task.TaskService.Companion.openApp
import com.wangzan101.mika.task.TaskService.Companion.ACTION_CLOSE_KEPT_PAGE
import com.wangzan101.mika.task.TaskService.Companion.CHANNEL_PROGRESS
import com.wangzan101.mika.task.TaskService.Companion.ID_PROGRESS
import com.wangzan101.mika.task.TaskService.Companion.ID_KEPT
import com.wangzan101.mika.task.TaskService.Companion.REQUEST_CLOSE_KEPT
import com.wangzan101.mika.task.TaskService.Companion.TAG
import com.wangzan101.mika.task.TaskService.Companion.cancel
import com.wangzan101.mika.task.TaskService.Companion.answer

// Task service: end-of-run finish, kept pages and conversation records
/**
 * After stopping, write the wrap-up note and record it as this turn's answer (the outcome is still cancelled). Written in the background with the process-wide scope: it doesn't block the finish, the next thing, or tapping stop again, and finishes even if the service exits.
 * Whether it gets written or not, remove it from "Wrapping up".
 */
internal fun TaskService.summarizeStop(run: TaskRun, runId: String, draft: String?, store: ConversationStore) {
    MemoryRuntime.of(this).scope.launch(store.meter(run.conversationId)) {
        try {
            val text = runCatching { run.stopSummary(draft) }.onFailure { MikaLog.w(TAG, "stop summary failed", it) }.getOrNull()
            if (text != null) withContext(Dispatchers.IO) {
                runCatching { store.updateTurn(run.conversationId, runId) { it.copy(outcome = text, outcomeSystemType = null) } }
                    .onFailure { MikaLog.w(TAG, "could not save stop summary", it) }
            }
        } finally {
            taskState._summarizing.update { it - runId }
        }
    }
}

/** The failure notification still gives only the short reason; the conversation gets the confirmed progress, so the next "Continue" doesn't treat it as not done. */
internal fun TaskService.summarizeFailure(run: TaskRun, runId: String, reason: String, store: ConversationStore) {
    MemoryRuntime.of(this).scope.launch {
        val text = runCatching { run.checkpointSummary() }
            .onFailure { if (it is CancellationException) throw it; MikaLog.w(TAG, "failure summary failed", it) }.getOrNull()
        if (text != null) withContext(Dispatchers.IO) {
            runCatching { store.updateTurn(run.conversationId, runId) { it.copy(outcome = reason + "\n" + text) } }
                .onFailure { MikaLog.w(TAG, "could not save failure summary", it) }
        }
    }
}

/** After a task's finish: if all have ended, leave the foreground; if other tasks remain, hand the foreground to them and release queued tasks. */
internal fun TaskService.onRunEnded(run: TaskRun, store: ConversationStore) {
    val wasShown = taskState.shownRun === run
    val started = center.onEnded(run)
    // The screen wake lock held for the successor at the finish is handed to the first released task; if none was released (queued ones cancelled, the same conversation still has a running task), release it
    run.wakeHandoff?.let { lease ->
        run.wakeHandoff = null
        started.firstOrNull()?.let { it.wakeHandoff = lease } ?: lease.release()
    }
    publishRuns()
    if (wasShown) started.firstOrNull { it.conversationId == run.conversationId }?.show()
    // When the conversation becomes idle, start the next one kept for it, without waiting for other conversations' tasks
    val ready = center.takeReady(run.conversationId)
    if (center.runs().isEmpty()) {
        if (ready.isNotEmpty()) {
            ready.forEach(::startFollowUp)
            return
        }
        // A page is still kept running in the background: switch the foreground notification to its own, and the service doesn't exit (the process relies on it); when it is closed, [onKeptPage] exits
        val kept = keeper.page.value
        if (kept != null) {
            synchronized(notifyLock) {
                startForeground(ID_KEPT, keptNotification(kept))
                getSystemService(NotificationManager::class.java).cancel(id(ID_PROGRESS, run))
            }
            foreground = null
            taskState._busy.value = false
            return
        }
        if (workflowStarts.get() > 0) {
            foreground = null
            taskState._busy.value = false
            keepForeground()
            return
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        // Take the ID first, then release: a new task that arrives after the release brings a newer ID, so the stopSelf here won't stop it
        val id = lastStartId
        taskState._busy.value = false
        stopSelf(id)
        // A scheduled task finished, there are no other tasks, and the Mika UI isn't in the foreground either: if the user turned on "Quit Mika after scheduled tasks finish", quit (alarms stay scheduled, #962); when a condition check dispatched an action, wait for the action to finish
        val app = application as com.wangzan101.mika.MikaApp
        val flags = com.wangzan101.mika.settings.FeatureFlags.get(app)
        if (exitsAfterScheduledRun(run.provenance.origin, run.conditionCheck, flags.exitAfterScheduled(), flags.quitRequested(),
                app.foreground.visible.value) { windowState(app, run.triggerWindowKey) }) com.wangzan101.mika.MikaQuit.exitAfterSchedule(app)
        return
    }
    // Switch to "Preparing" first: a released task may take over the foreground, and the notification must not still say queued
    started.forEach { it.dequeue() }
    if (foreground === run) center.running().firstOrNull()?.let { next ->
        foreground = next
        startInForeground(next, progressNotification(next, next.state.value))
    }
    synchronized(notifyLock) { getSystemService(NotificationManager::class.java).cancel(id(ID_PROGRESS, run)) }
    started.forEach {
        launch(it, store)
        refreshNotifications(it)
    }
    center.queued().forEachIndexed { i, q -> q.queue(i + 1) }
    center.running().forEach(::refreshNotifications)
    ready.forEach(::startFollowUp)
}

/**
 * Whether to quit automatically after a scheduled task finishes (#962). Not when a condition check just finished and dispatched an action (that occurrence is recorded as [TriggerWindowState.ActionDispatched]):
 * the action's start request may not have reached the service yet, and quitting now would block the action; once the action's turn finishes, judge again here. Unmet conditions and check errors quit as usual.
 * [windowState] is only read for condition checks, and only when the preceding items all allow quitting (it has to read the schedule ledger).
 */
internal fun exitsAfterScheduledRun(origin: RunOrigin, conditionCheck: Boolean, exitAfterScheduled: Boolean, quitRequested: Boolean,
    visible: Boolean, windowState: () -> TriggerWindowState?): Boolean =
    origin == RunOrigin.Trigger && exitAfterScheduled && !quitRequested && !visible &&
        !(conditionCheck && windowState() == TriggerWindowState.ActionDispatched)

private fun windowState(app: com.wangzan101.mika.MikaApp, key: String?): TriggerWindowState? =
    key?.let { k -> TriggerRuntime.snapshot(app).windows.firstOrNull { it.key == k }?.state }

/**
 * The kept page changed: if it is still kept, post (or replace) its persistent notification (when no task is running, it is the foreground notification); if it was closed, remove the notification,
 * and if there is no task then, leave the foreground and stop the service.
 */
internal fun TaskService.onKeptPage(page: com.wangzan101.mika.cap.web.KeptPage?) {
    val nm = getSystemService(NotificationManager::class.java)
    synchronized(notifyLock) {
        val idle = center.runs().isEmpty()
        if (page != null) {
            if (idle && foreground == null) startForeground(ID_KEPT, keptNotification(page)) else nm.notify(ID_KEPT, keptNotification(page))
            return
        }
        nm.cancel(ID_KEPT)
        if (!idle || taskState._busy.value || workflowStarts.get() > 0) return
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(lastStartId)
    }
}

/** The persistent notification of the page kept in the background: the site, the time left before it closes automatically (countdown), and the buttons "Close page" and "Open chat". */
internal fun TaskService.keptNotification(page: com.wangzan101.mika.cap.web.KeptPage): Notification {
    val close = PendingIntent.getService(
        this, REQUEST_CLOSE_KEPT, Intent(this, TaskService::class.java).setAction(ACTION_CLOSE_KEPT_PAGE),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    return Notification.Builder(this, CHANNEL_PROGRESS)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(tr(R.string.kept_notif_title))
        .setContentText(page.host)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        // The time field counts down to the moment it closes automatically (so the notification text never goes stale)
        .setWhen(page.closesAt).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true)
        .setContentIntent(openApp(page.conversationId))
        .addAction(Notification.Action.Builder(null, tr(R.string.kept_close), close).build())
        .addAction(Notification.Action.Builder(null, tr(R.string.kept_open_chat), openApp(page.conversationId)).build())
        .build()
}

/**
 * In the context given to the model, whether the page of a turn that kept a page is still open right now: one recorded as "kept" but no longer there (Mika exited in between) counts as closed.
 */
internal fun TaskService.withKeptState(t: Turn): Turn =
    if (t.keptPage != null && t.keptPageClosed == null && keeper.page.value?.runId != t.runId) t.copy(keptPageClosed = KeptPageClose.AppExit.wire) else t

/** Record a turn when the task ends, so later messages can bring it along as reference. A disk write failure doesn't affect the task result. */
internal fun TaskService.recordTurn(store: ConversationStore, run: TaskRun, end: TaskState, runId: String?, files: List<SharedFile> = emptyList(),
    audios: List<com.wangzan101.mika.core.agent.GeneratedAudio> = emptyList(),
    photos: List<com.wangzan101.mika.core.agent.GeneratedPhoto> = emptyList(),
    videos: List<com.wangzan101.mika.core.agent.GeneratedVideo> = emptyList(),
    steers: List<String> = emptyList(), groups: List<String> = emptyList(), interrupted: List<String> = emptyList(),
    finished: List<String> = emptyList()) {
    val goal = run.shownGoal
    val turn = when (end) {
        // Unchecked ones (chat, or no checkable value in the answer) are recorded as succeeded, the same as verified ones; only those checked but not verifiable are recorded as unverified
        is TaskState.Succeeded -> if (end.doubtful) Turn(goal, end.answer, "unverified", end.note, unconfirmed = end.unconfirmed, verified = false)
            else Turn(goal, end.answer, "succeeded", verified = end.verified.takeIf { end.reviewed })
        is TaskState.Failed -> Turn(goal, end.reason, "failed")
        TaskState.Cancelled -> Turn(goal, Conversation.CANCELLED_OUTCOME, "cancelled", outcomeSystemType = "task_cancelled")
        else -> return
    }.copy(runId = runId, remoteTaskId = run.mcpExternalId, steers = steers, groups = groups, interruptedReplies = interrupted, finishedReplies = finished,
        audios = audios, photos = photos, videos = videos, miniapps = run.miniapps.value)
        // This turn kept a page: record the site (with the reason if it is already closed), which the chat screen shows under that turn
        .let { t -> keeper.recordFor(runId)?.let { (host, closed) -> t.copy(keptPage = host, keptPageClosed = closed) } ?: t }
    // Carry the conversation generation from creation: if the conversation was deleted before the finish, this turn can't be written back (a deleted conversation won't be written back)
    runCatching { store.append(run.conversationId, turn, files, runEpoch = run.conversationEpoch) }
        .onFailure { MikaLog.w(TAG, "could not save conversation turn", it) }
}
