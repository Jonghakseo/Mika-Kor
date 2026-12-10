// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.frontdesk

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.util.Log
import com.wangzan101.mika.R
import com.wangzan101.mika.chat.ConversationStore
import com.wangzan101.mika.chat.SharedFile
import com.wangzan101.mika.core.agent.DeskTurn
import com.wangzan101.mika.core.agent.GeneratedPhoto
import com.wangzan101.mika.core.agent.GeneratedVideo
import com.wangzan101.mika.core.agent.Turn
import com.wangzan101.mika.core.frontdesk.ActionKind
import com.wangzan101.mika.core.frontdesk.DeskEvent
import com.wangzan101.mika.core.frontdesk.DeskReport
import com.wangzan101.mika.core.frontdesk.DeskSink
import com.wangzan101.mika.core.frontdesk.ReportPolicy
import com.wangzan101.mika.core.miniapp.MiniAppMark
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.i18n.trPlural
import com.wangzan101.mika.task.TaskService
import com.wangzan101.mika.ui.MarkdownModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

/** What a background task's latest turn leaves for the report row; see [DeskNotifier.taskOutput]. */
data class TaskOutput(
    val files: List<SharedFile> = emptyList(),
    val miniapps: List<MiniAppMark> = emptyList(),
    val photos: List<GeneratedPhoto> = emptyList(),
    val videos: List<GeneratedVideo> = emptyList(),
)

/** One front desk notification to post: tapping it opens [conversationId]; when [needsYou] is true it goes to the "Needs you" channel. */
data class DeskNotice(val conversationId: String, val title: String, val text: String, val needsYou: Boolean)

/**
 * The front desk's catch-all when no entry point is online: a finished report is written back into the conversation as a front desk reply row (`status = desk_report`); which ones also get a notification is
 * decided by [ReportPolicy.notifies] (finished ones and unmet prerequisites are notified; start, queued and progress are not; those needing an answer, a confirmation or a takeover are reminded by the task's own
 * notification with buttons, so none is posted here).
 * Which rows are written: only finished ones. Done writes the full result text from the background task verbatim; didn't get done writes one sentence, "<task>: Didn't work out...". Start, queued, progress and needs-you are not written
 * (the progress bar and question cards on the chat screen read the task's realtime state, not rows in the conversation). The row written carries the files exported in that task's latest turn, the mini apps saved and written to, and the images and videos generated ([taskOutput]),
 * so when the conversation is opened, file cards, mini app cards, photos and videos show below it, the same as for rows written while the page is open. When the run the front desk is following finishes, the task no longer posts its own "Task done"
 * ([DeskRegistry.reportsEnding]), so a finished task produces only this one.
 * This is reached only when no entry point is attached to this conversation (the user is not looking at it), so it is posted whether or not Mika is in the foreground.
 */
class DeskNotifier(
    private val conversations: ConversationStore,
    private val notify: (DeskNotice) -> Unit,
) : DeskSink {
    override suspend fun record(conversationId: String, report: DeskReport) {
        val event = report.event
        if (event is DeskEvent.Queued) return
        val line = line(event)
        val outcome = rowText(report)
        if (outcome != null) withContext(Dispatchers.IO) {
            val output = taskOutput(conversations, event.taskId)
            conversations.append(conversationId, Turn(userText = "", outcome = outcome, status = STATUS,
                runId = DeskTurn.RUN_PREFIX + UUID.randomUUID(), deskTasks = listOf(event.taskId), miniapps = output.miniapps,
                photos = output.photos, videos = output.videos), output.files)
        }
        // ReportPolicy decides which ones get a notification
        if (!ReportPolicy.notifies(event)) return
        val needsYou = event is DeskEvent.NeedsAnswer || event is DeskEvent.NeedsAction
        // Notifications do not render Markdown: the body has the markup stripped; the row written back to the conversation keeps the original text, and the chat screen renders it as usual
        val text = MarkdownModel.toPlainText(line).ifBlank { line }
        notify(DeskNotice(conversationId, report.title, text, needsYou))
    }

    companion object {
        /** Status of the row the front desk's catch-all writes back to the conversation. */
        const val STATUS = DeskTurn.REPORT_STATUS
        private const val TAG = "MikaDesk"

        /**
         * The row a finished report writes back to the conversation: done is the full result text verbatim (falling back to "<task>: Done" when the result is empty); didn't get done and cancelled are one sentence, "<task>: ...";
         * start, queued, progress and needs-you write no row and give null.
         */
        fun rowText(report: DeskReport): String? = when (val event = report.event) {
            is DeskEvent.Succeeded -> event.answer.trim().ifBlank { tr(R.string.desk_report_line, report.title, line(event)) }
            is DeskEvent.Failed, is DeskEvent.Cancelled -> tr(R.string.desk_report_line, report.title, line(event))
            else -> null
        }

        /**
         * What background task [taskId] (its child conversation) left in its latest turn, drawn along with the report row: exported files (file cards),
         * mini apps saved and batches written into mini apps (mini app cards, the "Recorded in..." row), generated images and videos (photo grid, video cards).
         * It is recorded into the report turn at report time, so it does not become part of a new turn when the task is continued later. Empty when there is none or it can't be read. Reads from disk; do not call on the main thread.
         */
        fun taskOutput(conversations: ConversationStore, taskId: String): TaskOutput =
            runCatching { conversations.records(taskId).lastOrNull() }.getOrNull()
                ?.let { (turn, files) -> TaskOutput(files, turn.miniapps, turn.photos, turn.videos) } ?: TaskOutput()

        /** One sentence for this change of a task (without the task name), in the UI language. */
        fun line(event: DeskEvent): String = when (event) {
            is DeskEvent.Started -> tr(R.string.desk_report_started)
            is DeskEvent.Queued -> trPlural(R.plurals.queue_ahead, event.position)
            is DeskEvent.Progress -> event.line
            is DeskEvent.NeedsAnswer -> tr(R.string.desk_report_needs_answer, event.prompt)
            is DeskEvent.NeedsAction -> tr(when (event.kind) {
                ActionKind.Confirm -> R.string.desk_report_needs_confirm
                ActionKind.Takeover -> R.string.desk_report_needs_takeover
                ActionKind.Prerequisite -> R.string.desk_report_needs_prerequisite
            })
            is DeskEvent.Succeeded -> tr(R.string.desk_report_succeeded, event.answer)
            is DeskEvent.Failed -> tr(R.string.desk_report_failed, event.reason)
            is DeskEvent.Cancelled -> tr(R.string.desk_report_cancelled)
        }

        /** Posts it on the task notification channels: needs-you goes to "Needs you", the rest to the result channel; tapping it opens that conversation. */
        fun post(context: Context, notice: DeskNotice) {
            try {
                TaskService.ensureChannels(context)
                val channel = if (notice.needsYou) TaskService.CHANNEL_ATTENTION else TaskService.CHANNEL_RESULT
                context.getSystemService(NotificationManager::class.java).notify(TaskService.nextResultId(),
                    Notification.Builder(context, channel)
                        .setSmallIcon(R.drawable.ic_notification)
                        .setContentTitle(notice.title)
                        .setContentText(notice.text)
                        .setStyle(Notification.BigTextStyle().bigText(notice.text))
                        .setContentIntent(TaskService.openApp(context, notice.conversationId))
                        .setAutoCancel(true)
                        .build())
            } catch (e: Exception) {
                // When the notification can't be posted (no notification permission, etc.), the report has already been written back to the conversation and is still visible when it is opened.
                Log.w(TAG, "could not post desk notice", e)
            }
        }
    }
}
