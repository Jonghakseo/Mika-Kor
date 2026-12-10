// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voicecall

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.wangzan101.mika.R
import com.wangzan101.mika.enterForeground
import com.wangzan101.mika.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select

/**
 * Microphone-type foreground service for voice calls: keeps the process alive during the call so the microphone is not cut off in the background; the ongoing notification (CATEGORY_CALL)
 * has a hang-up action. On the lock screen the call page is not opened: tapping the notification only brings the app to the foreground.
 *
 * Single-session mutual exclusion: only one [VoiceCallSession] is hosted at a time. [attach] **rejects** a second call while there is an active session (not Ended)
 * (returns false, and the caller must destroy the new session itself); the "reject" semantics guarantee that only one session holds call audio at any moment
 * (mutual exclusion of multiple sessions for VoiceCallAudio.requestCallAudio/abandonCallAudio relies on this layer as the safeguard).
 *
 * Setup (call page, Task 7): build the session -> `attach(context, session)` counts as taken only when it returns true; on false destroy the new session at once.
 * On Android 14+ a microphone-type foreground service can only start while the app is in the foreground, and RECORD_AUDIO must be granted at startForeground;
 * the call page builds the session only after the permission request succeeds, so the order is naturally satisfied.
 */
class VoiceCallService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val hangupRequests = Channel<Unit>(Channel.CONFLATED)
    private var raceJob: Job? = null
    private var session: VoiceCallSession? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_HANGUP) {
            hangupRequests.trySend(Unit)
            if (session == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        val call = synchronized(companionLock) {
            val pending = pendingSession
            pendingSession = null
            pending
        }
        if (call == null || session != null) {
            // Repeated start / no session waiting to be hosted: nothing to do; if a session is already running, keep things as they are
            if (session == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        val promoted = enterForeground(
            NOTIFICATION_ID,
            type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            typeSince = Build.VERSION_CODES.R,
        ) { notification() }
        if (!promoted) {
            // Cannot go to the foreground, so it has no right to keep alive: give the session back to the caller's lifecycle (in the foreground the call works as usual; in the background the system mute path ends it with MicSilent)
            synchronized(companionLock) { if (activeSession === call) activeSession = null }
            stopSelf(startId)
            return START_NOT_STICKY
        }
        session = call
        // Clear hang-up taps left over from the previous call, so an old signal does not hang up the new session
        while (hangupRequests.tryReceive().isSuccess) Unit
        raceSessionEnd(call)
        return START_NOT_STICKY
    }

    /** select race: the call coroutine reaching a final state on its own, versus hang-up from the notification; whichever comes first wins. */
    private fun raceSessionEnd(call: VoiceCallSession) {
        raceJob = scope.launch {
            val endedNaturally = async { call.state.first { it is VoiceCallState.Ended } }
            val notified = async { hangupRequests.receive() }
            val fromNotification = select {
                endedNaturally.onAwait { false }
                notified.onAwait { true }
            }
            endedNaturally.cancel()
            notified.cancel()
            if (fromNotification) call.end(EndReason.Notification)
            detach(call)
        }
    }

    private fun detach(call: VoiceCallSession) {
        synchronized(companionLock) { if (activeSession === call) activeSession = null }
        // The old session's cleanup comes after the new session took over: the foreground state and notification already belong to the new session, so the old session only gives back its slot and does not touch the service
        if (session !== call) return
        session = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        raceJob?.cancel()
        val call = session
        session = null
        synchronized(companionLock) { if (activeSession === call) activeSession = null }
        // The service is killed by the system while the call is still alive: set a final state and release audio, leaving no orphaned call that nobody manages
        if (call != null && call.state.value !is VoiceCallState.Ended) call.end(EndReason.Hangup)
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(): Notification {
        val manager = checkNotNull(getSystemService(NotificationManager::class.java))
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.voicecall_notification_channel), NotificationManager.IMPORTANCE_LOW).apply {
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        })
        // Do not open the call page on the lock screen: the tap only brings the app to the foreground, and the app's own state decides whether the call page shows
        val open = PendingIntent.getActivity(
            this, NOTIFICATION_ID, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val hangup = PendingIntent.getService(
            this, NOTIFICATION_ID, Intent(this, VoiceCallService::class.java).setAction(ACTION_HANGUP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.sym_action_call)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.voicecall_notification_ongoing))
            .setContentIntent(open)
            .setCategory(Notification.CATEGORY_CALL)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .apply {
                if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                addAction(Notification.Action.Builder(null, getString(R.string.voicecall_hangup), hangup).build())
            }
            .build()
    }

    companion object {
        const val CHANNEL = "mika_voice_call"
        private const val ACTION_START = "com.wangzan101.mika.voicecall.START"
        private const val ACTION_HANGUP = "com.wangzan101.mika.voicecall.HANGUP"
        private const val NOTIFICATION_ID = 90_119

        private val companionLock = Any()

        /** The active session holding the slot (possibly not picked up by the service yet). */
        @Volatile private var activeSession: VoiceCallSession? = null

        /** The session waiting to be picked up by the service's onStartCommand; the handover box between attach and the service starting. */
        @Volatile private var pendingSession: VoiceCallSession? = null

        /**
         * Take the session slot and start the foreground service. When there is already an active session (not Ended), the second call is rejected and false is returned,
         * and the caller must destroy the session it just built at once (end(EndReason.Hangup) or let it finish).
         * When startForegroundService throws (for example a background start is refused), the slot is rolled back and the exception is rethrown as is.
         */
        fun attach(context: Context, session: VoiceCallSession): Boolean {
            synchronized(companionLock) {
                val current = activeSession
                if (current != null && current.state.value !is VoiceCallState.Ended) return false
                activeSession = session
                pendingSession = session
            }
            try {
                context.startForegroundService(Intent(context, VoiceCallService::class.java).setAction(ACTION_START))
            } catch (error: RuntimeException) {
                synchronized(companionLock) {
                    if (activeSession === session) activeSession = null
                    if (pendingSession === session) pendingSession = null
                }
                throw error
            }
            return true
        }
    }
}
