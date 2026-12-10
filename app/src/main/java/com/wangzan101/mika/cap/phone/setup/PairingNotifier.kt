// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.setup

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.wangzan101.mika.R
import com.wangzan101.mika.core.device.shell.BuiltinShellFix
import com.wangzan101.mika.core.device.shell.BuiltinShellStatus
import com.wangzan101.mika.core.device.shell.PairingChannelHealth
import com.wangzan101.mika.core.device.shell.PairingDiscovery
import com.wangzan101.mika.core.device.shell.PhoneSetupFlow
import com.wangzan101.mika.ui.MainActivity
import com.wangzan101.mika.settings.ui.PhoneSetupCopy
import com.wangzan101.mika.setup.PairingCodeReceiver

/** What the pairing notification should show right now. */
sealed interface PairingNotice {
    /**
     * "Enter pairing code" with an input field; [error] is why the last attempt failed and what to do, and the input field stays as well.
     * When [quiet] is true it only goes into the notification shade without sound or pop-up: prepared ahead while the pairing window hasn't been found yet (see [of]).
     */
    data class EnterCode(val port: Int?, val error: String? = null, val quiet: Boolean = false) : PairingNotice
    data object Working : PairingNotice
    data object Done : PairingNotice
    /** Couldn't connect after pairing: go back to Mika to see how to handle it. */
    data class Problem(val title: String) : PairingNotice

    companion object {
        /**
         * Used only while the user is pairing (while [PairingCoordinator] is open). The input field pops up only once the pairing window is found;
         * while still searching, quietly place one in the notification shade (without a port, which is looked up at pairing time): the system may freeze Mika in the background after switching to system Settings,
         * and by the time the window is found it could no longer be posted; the user must be able to find it by pulling down the shade;
         * failures in the pairing stage (wrong code, expired, window closed) stay in the notification for re-entry; failures that need re-pairing (pairing invalid) also get the input field once the pairing window is found,
         * consistent with what accessibility code reading accepts (PairingScreen.attempt), and likewise prepared quietly while still searching; other failures ask the user to go back to Mika.
         */
        fun of(status: BuiltinShellStatus, discovery: PairingDiscovery): PairingNotice? {
            val port = (discovery as? PairingDiscovery.Found)?.port
            return when (status) {
                BuiltinShellStatus.Running -> Done
                BuiltinShellStatus.Connecting -> Working
                // The user paused Mika: no pairing code notification.
                BuiltinShellStatus.Paused -> null
                is BuiltinShellStatus.Failed -> when {
                    status.reason.duringPairing -> EnterCode(port, PhoneSetupCopy.notifyRetry(status.reason))
                    status.fix == BuiltinShellFix.RePair && port != null -> EnterCode(port)
                    status.fix == BuiltinShellFix.RePair && discovery == PairingDiscovery.Searching -> EnterCode(null, quiet = true)
                    else -> Problem(PhoneSetupCopy.failure(status.reason).title)
                }
                BuiltinShellStatus.NotPaired, BuiltinShellStatus.WirelessDebuggingOff -> when (discovery) {
                    is PairingDiscovery.Found -> EnterCode(discovery.port)
                    PairingDiscovery.Searching -> EnterCode(null, quiet = true)
                    PairingDiscovery.Idle -> null
                }
            }
        }

        /** While accessibility is reading the pairing code, the code entry notification pops up this much later; most likely pairing is already done by then, so it doesn't disturb. */
        const val AUTO_READ_GRACE_MS = 5_000L
        /** When nobody fills in the code entry notification after it pops up, pop it up again after each of these intervals; at most [MAX_REALERTS] times, so it doesn't flood. */
        val REALERT_MS = listOf(8_000L, 20_000L, 40_000L)
        val MAX_REALERTS = REALERT_MS.size

        /** How long to wait before posting [notice]. When accessibility is off, pop up as soon as the pairing window is found, without waiting; the quietly prepared one doesn't wait either (it must beat the process being frozen). */
        fun delayBefore(notice: PairingNotice, autoRead: Boolean): Long =
            if (notice is EnterCode && autoRead && !notice.quiet) AUTO_READ_GRACE_MS else 0L

        /** Already reminded [sent] times: how long until the next one; null means no more reminders. */
        fun realertAfter(notice: PairingNotice, sent: Int): Long? = if (notice is EnterCode && !notice.quiet) REALERT_MS.getOrNull(sent) else null

        /**
         * One computation when [PairingCoordinator] updates the notification following the status: which one to show now, and whether to stop following after showing it.
         * A code was entered and pairing hasn't started ([submitted]): always "Pairing", and tracking doesn't end then (even if the helper was already running, since the status will change once pairing starts);
         * during "Pair again" the old running state doesn't count as paired ([PhoneSetupFlow.effectiveStatus]); it ends only when the helper is running and not re-pairing.
         */
        fun follow(
            status: BuiltinShellStatus,
            discovery: PairingDiscovery,
            repairing: Boolean,
            submitted: Boolean,
            paused: Boolean = false,
        ): Pair<PairingNotice?, Boolean> =
            if (paused) null to true
            else if (submitted) Working to false
            else of(PhoneSetupFlow.effectiveStatus(status, repairing), discovery) to (status == BuiltinShellStatus.Running && !repairing)
    }
}

/** A pairing channel that already exists in the system; [userSet] means the user changed its importance themselves. */
data class ChannelSnapshot(val id: String, val importance: Int, val userSet: Boolean)

/** How to handle the pairing channel: [Create] creates [id] (high priority); [Use] uses the existing [id], and [health] is its current state. */
sealed interface ChannelPlan {
    val id: String
    val health: PairingChannelHealth

    data class Create(override val id: String) : ChannelPlan {
        override val health: PairingChannelHealth get() = PairingChannelHealth.Ready
    }

    data class Use(override val id: String, override val health: PairingChannelHealth) : ChannelPlan
}

/**
 * Choosing the pairing channel (pure functions, easy to test). Once a channel is created, the app can't change its importance:
 * if an old version created it too low and the user didn't touch it, recreate it under a new id; if the user lowered or turned it off themselves, don't change it back, leave it to the setup guide to point out.
 */
object PairingChannel {
    /** Channel ids used so far, newest last; fresh installs use the last one directly. */
    val IDS = listOf("pairing_code", "pairing_alert")
    /** Channel from an earlier version; delete it when seen, so Settings doesn't show an extra item. */
    const val LEGACY = "pairing"

    fun plan(existing: List<ChannelSnapshot>): ChannelPlan {
        val current = existing.filter { it.id in IDS }.maxByOrNull { IDS.indexOf(it.id) }
            ?: return ChannelPlan.Create(IDS.last())
        val newer = IDS.getOrNull(IDS.indexOf(current.id) + 1)
        return when {
            current.importance == NotificationManager.IMPORTANCE_NONE -> ChannelPlan.Use(current.id, PairingChannelHealth.Off)
            current.importance >= NotificationManager.IMPORTANCE_HIGH -> ChannelPlan.Use(current.id, PairingChannelHealth.Ready)
            current.userSet -> ChannelPlan.Use(current.id, PairingChannelHealth.Lowered)
            newer != null -> ChannelPlan.Create(newer)
            else -> ChannelPlan.Use(current.id, PairingChannelHealth.Lowered)
        }
    }
}

/**
 * Pairing notification: high priority, with sound and vibration (follows the system in Do Not Disturb), popping up above the pairing window in system Settings;
 * the input field uses RemoteInput, so the user doesn't have to leave the pairing window. The entered code is handed to [PairingCodeInput].
 */
object PairingNotifier {
    const val KEY_CODE = "pairing_code"
    const val EXTRA_PORT = "pairing_port"
    private const val ID = 4401
    private const val DONE_TIMEOUT_MS = 8_000L
    /** The code entry notification stays at most this long (the same as the time spent searching for the pairing window), so it doesn't hang around forever if the app is killed. */
    private const val INPUT_TIMEOUT_MS = 10 * 60_000L
    private const val TAG = "MikaPairing"
    /**
     * The quietly prepared code entry notification goes into its own group where only the group summary may alert: the group has no summary, so it makes no sound and doesn't pop up (the way to silence it on minSdk 29,
     * the same as AndroidX setSilent does on old systems). No separate low-priority channel: some systems fold low-priority notifications into "less important notifications", where they are hard to find.
     */
    private const val QUIET_GROUP = "pairing_quiet"

    /** Make sure there is a pairing channel and return the one to use (the setup guide uses it to show hints and open its settings page). */
    fun ensureChannel(context: Context): ChannelPlan {
        val nm = context.getSystemService(NotificationManager::class.java)
        val existing = PairingChannel.IDS.mapNotNull { id ->
            nm.getNotificationChannel(id)?.let { ChannelSnapshot(id, it.importance, it.hasUserSetImportance()) }
        }
        val plan = PairingChannel.plan(existing)
        if (plan is ChannelPlan.Create) {
            nm.createNotificationChannel(
                NotificationChannel(plan.id, PhoneSetupCopy.CHANNEL_NAME, NotificationManager.IMPORTANCE_HIGH).apply {
                    enableVibration(true)
                    setShowBadge(false)
                },
            )
        }
        (PairingChannel.IDS + PairingChannel.LEGACY).filter { it != plan.id }.forEach { id ->
            if (nm.getNotificationChannel(id) != null) nm.deleteNotificationChannel(id)
        }
        return plan
    }

    fun show(context: Context, notice: PairingNotice) {
        val nm = context.getSystemService(NotificationManager::class.java)
        val channel = ensureChannel(context).id
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setCategory(Notification.CATEGORY_STATUS)
            .setContentIntent(open)
        when (notice) {
            is PairingNotice.EnterCode -> {
                val input = RemoteInput.Builder(KEY_CODE).setLabel(PhoneSetupCopy.NOTIFY_INPUT_LABEL).setAllowFreeFormInput(true).build()
                // RemoteInput fills the result into the Intent, so it must be mutable
                val reply = PendingIntent.getBroadcast(
                    context, 1,
                    Intent(context, PairingCodeReceiver::class.java).apply { notice.port?.let { putExtra(EXTRA_PORT, it) } },
                    PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                val action = Notification.Action.Builder(null, PhoneSetupCopy.NOTIFY_ACTION, reply)
                    .addRemoteInput(input)
                    .setAllowGeneratedReplies(false)
                    .setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
                // Can be filled in directly while the screen is locked, without requiring an unlock first
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) action.setAuthenticationRequired(false)
                val text = notice.error ?: PhoneSetupCopy.NOTIFY_ENTER_TEXT
                b.setContentTitle(PhoneSetupCopy.NOTIFY_ENTER_TITLE)
                    .setContentText(text)
                    .setStyle(Notification.BigTextStyle().bigText(text))
                    .setOngoing(true)
                    // Ring and pop up on every post, including reminders when nobody fills it in and hints after a wrong code
                    .setOnlyAlertOnce(false)
                    .setTimeoutAfter(INPUT_TIMEOUT_MS)
                    .addAction(action.build())
                if (notice.port != null) b.setSubText(PhoneSetupCopy.NOTIFY_WINDOW_FOUND)
            }
            PairingNotice.Working -> b.setContentTitle(PhoneSetupCopy.NOTIFY_WORKING).setOngoing(true).setOnlyAlertOnce(true)
                .setProgress(0, 0, true)
            PairingNotice.Done -> b.setContentTitle(PhoneSetupCopy.NOTIFY_DONE_TITLE).setContentText(PhoneSetupCopy.NOTIFY_DONE_TEXT)
                .setAutoCancel(true).setOnlyAlertOnce(true).setTimeoutAfter(DONE_TIMEOUT_MS)
            is PairingNotice.Problem -> b.setContentTitle(notice.title).setContentText(PhoneSetupCopy.NOTIFY_PROBLEM_TEXT).setAutoCancel(true)
        }
        // The quietly prepared one: goes into the notification shade without sound or pop-up (on the high-priority channel as well; minSdk 29 has no setSilent)
        if (notice is PairingNotice.EnterCode && notice.quiet) b.setOnlyAlertOnce(true).setGroup(QUIET_GROUP).setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY)
        // The system drops it when notifications aren't allowed; the setup guide asks the user to allow them first at the pairing step
        runCatching { nm.notify(ID, b.build()) }.onFailure { Log.w(TAG, "pairing notification not posted", it) }
        // Even when posted it may not pop up: log the master switch and the channel importance (the vendor's separate "floating notifications" switch can't be read)
        if (!nm.areNotificationsEnabled()) Log.w(TAG, "notifications are off for Mika; the pairing notice is dropped")
        else nm.getNotificationChannel(channel)?.let { if (it.importance < NotificationManager.IMPORTANCE_HIGH) Log.i(TAG, "pairing channel importance ${it.importance}; it won't pop up") }
    }

    fun cancel(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(ID)
    }
}
