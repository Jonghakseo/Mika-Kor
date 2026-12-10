// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings

import android.app.NotificationManager
import com.wangzan101.mika.task.TaskService

/** How a notification channel currently looks (only its importance in the system is considered). */
enum class ChannelLevel {
    /** The channel is turned off (or the master switch is off). */
    Off,
    /** Pops up on the screen. */
    HeadsUp,
    /** Only goes quietly into the notification shade. */
    Quiet,
}

/** One row for a channel on the notifications page: [warn] true means it doesn't match what's expected (should pop up but doesn't) and should be flagged. */
data class ChannelRow(val channelId: String, val level: ChannelLevel, val warn: Boolean)

/** Overall state of notifications, shown on the right of the "Notifications" row in settings. */
sealed interface NotificationSummary {
    data object Normal : NotificationSummary
    /** [count] channels should pop up but don't. */
    data class Lowered(val count: Int) : NotificationSummary
    /** The App's notification master switch is off. */
    data object AllOff : NotificationSummary
}

data class NotificationOverview(
    val appAllowed: Boolean,
    val attention: ChannelRow,
    val result: ChannelRow,
    val progress: ChannelRow,
    val summary: NotificationSummary,
) {
    companion object {
        /**
         * Derives each row's state and the overall state from the master switch and the importance of the three channels. A null importance means the channel is not created yet and counts at the level it will be created with.
         * "Needs you" and "Task results" should pop up; anything other than "Pops up" gets a warning ("Off" included). "Task progress" being quiet or off does not affect tasks, so it gets none.
         * With the master switch off, all three rows are "Off" and get no warning (the problem is the master switch).
         */
        fun of(appAllowed: Boolean, attention: Int?, result: Int?, progress: Int?): NotificationOverview {
            fun row(id: String, importance: Int?, shouldPopUp: Boolean): ChannelRow {
                val level = if (!appAllowed) ChannelLevel.Off else levelOf(importance ?: initialImportance(id))
                return ChannelRow(id, level, warn = appAllowed && shouldPopUp && level != ChannelLevel.HeadsUp)
            }
            val a = row(TaskService.CHANNEL_ATTENTION, attention, shouldPopUp = true)
            val r = row(TaskService.CHANNEL_RESULT, result, shouldPopUp = true)
            val p = row(TaskService.CHANNEL_PROGRESS, progress, shouldPopUp = false)
            val lowered = listOf(a, r, p).count { it.warn }
            val summary = when {
                !appAllowed -> NotificationSummary.AllOff
                lowered > 0 -> NotificationSummary.Lowered(lowered)
                else -> NotificationSummary.Normal
            }
            return NotificationOverview(appAllowed, a, r, p, summary)
        }

        fun levelOf(importance: Int): ChannelLevel = when {
            importance == NotificationManager.IMPORTANCE_NONE -> ChannelLevel.Off
            importance >= NotificationManager.IMPORTANCE_HIGH -> ChannelLevel.HeadsUp
            else -> ChannelLevel.Quiet
        }

        private fun initialImportance(id: String): Int =
            TaskService.CHANNEL_IMPORTANCE[id] ?: NotificationManager.IMPORTANCE_DEFAULT
    }
}
