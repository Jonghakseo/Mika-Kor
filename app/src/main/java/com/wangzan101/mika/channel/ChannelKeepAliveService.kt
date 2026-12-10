// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.channel

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.util.Log
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.enterForeground
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.settings.FeatureFlags
import com.wangzan101.mika.task.TaskService

/**
 * Keep-alive foreground service for a remote channel: it only keeps the channel's long-lived connection in the foreground; tasks still run in [TaskService] as before.
 * Each channel only provides its registry id, notification ID, turn-off action and three lines of notification text; all start/stop rules are here:
 * - during a full quit (quitRequested) it neither responds to "Turn off" on the notification nor stays in the foreground, and returns START_NOT_STICKY,
 *   so the system does not start it again and the notification does not linger;
 * - it also stops when it can't enter the foreground, or when the channel is not bound or not turned on ([ChannelRuntime.sync] is false);
 * - the notification uses the app's common small icon and the task progress notification channel; tapping it returns to the app.
 */
abstract class ChannelKeepAliveService : Service() {
    /** The channel id in [RemoteChannels]. */
    protected abstract val channelId: String
    /** Notification ID chosen not to clash with other foreground services that may be running at the same time. */
    protected abstract val notificationId: Int
    protected abstract val turnOffAction: String
    protected abstract val titleRes: Int
    protected abstract val bodyRes: Int
    protected abstract val turnOffRes: Int

    private val runtime: ChannelRuntime
        get() = checkNotNull((application as MikaApp).channels.runtimeFor(channelId)) { "Unregistered channel $channelId" }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        TaskService.ensureChannels(this)
        val quitting = FeatureFlags.get(this).quitRequested()
        if (intent?.action == turnOffAction && !quitting) runtime.setEnabled(false)
        val foreground = enterForeground(
            notificationId,
            onFailure = { Log.w(TAG, "$channelId service could not enter the foreground", it) },
        ) { notification() }
        if (!foreground || FeatureFlags.get(this).quitRequested() || !runtime.sync()) {
            runtime.stop()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        runtime.stop()
        super.onDestroy()
    }

    private fun notification(): Notification {
        val off = PendingIntent.getService(
            this,
            1,
            Intent(this, javaClass).setAction(turnOffAction),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, TaskService.CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(tr(titleRes))
            .setContentText(tr(bodyRes))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(TaskService.openApp(this))
            .addAction(Notification.Action.Builder(null, tr(turnOffRes), off).build())
            .build()
    }

    private companion object {
        const val TAG = "MikaChannelService"
    }
}
