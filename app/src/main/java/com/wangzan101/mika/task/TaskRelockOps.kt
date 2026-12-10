// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.core.device.DeviceAccess
import android.app.Notification
import android.app.NotificationManager
import com.wangzan101.mika.R
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.withLock
import com.wangzan101.mika.task.TaskService.Companion.ensureChannels
import com.wangzan101.mika.task.TaskService.Companion.openApp
import com.wangzan101.mika.task.TaskService.Companion.nextResultId
import com.wangzan101.mika.task.TaskService.Companion.CHANNEL_ATTENTION
import com.wangzan101.mika.task.TaskService.Companion.ID_RELOCK
import com.wangzan101.mika.task.TaskService.Companion.RELOCK_IDLE_GRACE_MS
import com.wangzan101.mika.task.TaskService.Companion.RELOCK_POLL_TRIES
import com.wangzan101.mika.task.TaskService.Companion.RELOCK_POLL_MS
import com.wangzan101.mika.task.TaskService.Companion.cancel

// Task service: unlocking during a task and locking again after it ends
/** A task-driven unlock finished: take the current main-screen interaction count as the baseline and put up the persistent reminder (see [startUnlockGuard]). */
internal fun TaskService.noteTaskUnlock() = taskRelock.unlocked(
    com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility.mainInteractionCount())

/**
 * Called at a task's finish ([ignore] is the one finishing). If other tasks still hold or wait for phone seats, wait (chat-only ones need no waiting); decide only after all have released them:
 * locked -> settled; can't lock (accessibility service missing, or a page still kept) -> warn; the user touched the main screen during the wait -> wait for some idleness and decide again;
 * otherwise relock through a global action and poll until the system confirms; after two non-confirmations, switch to a persistent warning.
 */
internal suspend fun TaskService.finishTaskRelock(ignore: TaskRun? = null) = relockMutex.withLock {
    val keyguard = getSystemService(android.app.KeyguardManager::class.java)
    fun count() = com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility.mainInteractionCount()
    fun runsRemain() = center.phoneUsers(ignore).isNotEmpty()
    fun accessibility() = com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility.instance.value
    fun decision() = taskRelock.decide(
        runsRemain = runsRemain(), locked = systemLockConfirmed(keyguard), interactions = count(),
        canLock = accessibility() != null && keeper.page.value == null,
    )
    var result = decision()
    if (result == TaskRelock.Decision.WAIT_IDLE) {
        val before = count()
        delay(RELOCK_IDLE_GRACE_MS)
        if (!taskRelock.acceptIdle(before, count())) { notifyRelockFailed(); return@withLock }
        result = decision()
    }
    when (result) {
        TaskRelock.Decision.NONE -> { clearUnlockGuardIfSafe(); return@withLock }
        TaskRelock.Decision.WAIT -> return@withLock
        TaskRelock.Decision.WARN, TaskRelock.Decision.WAIT_IDLE -> { notifyRelockFailed(); return@withLock }
        TaskRelock.Decision.LOCK -> Unit
    }
    repeat(2) {
        // A new task arrived during the retry gap, or the user touched the phone: this relock always yields; decide again
        when (decision()) {
            TaskRelock.Decision.NONE -> { clearUnlockGuardIfSafe(); return@withLock }
            TaskRelock.Decision.WAIT -> return@withLock
            TaskRelock.Decision.WARN, TaskRelock.Decision.WAIT_IDLE -> { notifyRelockFailed(); return@withLock }
            TaskRelock.Decision.LOCK -> Unit
        }
        val accepted = accessibility()?.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN) == true
        if (accepted) repeat(RELOCK_POLL_TRIES) {
            if (systemLockConfirmed(keyguard)) {
                taskRelock.confirmed()
                clearUnlockGuardIfSafe()
                return@withLock
            }
            delay(RELOCK_POLL_MS)
        }
    }
    notifyRelockFailed()
}

/** Locked in the system's sense: the lock screen is showing; with a secure lock, the device level must also be locked. */
internal fun TaskService.systemLockConfirmed(keyguard: android.app.KeyguardManager): Boolean =
    keyguard.isKeyguardLocked && (!keyguard.isKeyguardSecure || keyguard.isDeviceLocked)

/**
 * The persistent reminder posted while unlocked: it stays in the notification shade even if the task is interrupted or the process dies, reminding the user to check the lock screen.
 * If the notification can't be posted (permission, channel turned off), the relock obligation can't be upheld, and the caller then doesn't unlock.
 */
internal fun TaskService.startUnlockGuard(): Boolean {
    ensureChannels(this)
    val manager = getSystemService(NotificationManager::class.java)
    val channel = manager.getNotificationChannel(CHANNEL_ATTENTION) ?: return false
    if (!manager.areNotificationsEnabled() || channel.importance == NotificationManager.IMPORTANCE_NONE) return false
    return runCatching {
        manager.notify(ID_RELOCK, Notification.Builder(this, CHANNEL_ATTENTION).setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(tr(R.string.relock_guard_title))
            .setContentText(tr(R.string.relock_guard_body))
            .setStyle(Notification.BigTextStyle().bigText(tr(R.string.relock_guard_body)))
            .setContentIntent(openApp()).setOngoing(true).build())
        true
    }.getOrDefault(false)
}

/** Remove the persistent reminder when no relock obligation is pending; while an obligation is still pending (from another task's unlock) it must not be removed. */
internal fun TaskService.clearUnlockGuardIfSafe() {
    if (!taskRelock.hasPending()) runCatching { getSystemService(NotificationManager::class.java).cancel(ID_RELOCK) }
}

/** The relock couldn't be confirmed: a persistent warning takes over under the same ID and stays until the user sees it. */
internal fun TaskService.notifyRelockFailed() {
    ensureChannels(this)
    runCatching {
        getSystemService(NotificationManager::class.java).notify(ID_RELOCK,
            Notification.Builder(this, CHANNEL_ATTENTION).setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(tr(R.string.relock_failed_title))
                .setContentText(tr(R.string.relock_failed_body))
                .setStyle(Notification.BigTextStyle().bigText(tr(R.string.relock_failed_body)))
                .setContentIntent(openApp()).setOngoing(true).build())
    }
}

/** After an unlock failure, switch to waiting for the user to unlock manually: post a reminder that taps back to the conversation ([status] is a status code without credentials). */
internal fun TaskService.notifyUnlockRecoveryNeeded(conversationId: String, status: String) {
    ensureChannels(this)
    val safeStatus = status.takeIf { it.matches(Regex("[a-z_]{1,50}")) }.orEmpty()
    val message = if (safeStatus == DeviceAccess.KEYS_REFUSED) unlockKeysRefusedMessage()
        else tr(R.string.unlock_recovery_body) + if (safeStatus.isBlank()) "" else " ($safeStatus)"
    runCatching {
        getSystemService(NotificationManager::class.java).notify(nextResultId(),
            Notification.Builder(this, CHANNEL_ATTENTION).setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(tr(R.string.unlock_recovery_title)).setContentText(message)
                .setStyle(Notification.BigTextStyle().bigText(message))
                .setContentIntent(openApp(conversationId)).setAutoCancel(true).build())
    }
}

/** Keys were refused by the system during unlock (the helper lacks inject permission): say clearly that nothing was entered and it doesn't count as a wrong entry, and name the developer-options switch to turn on for the vendor. */
internal fun unlockKeysRefusedMessage(): String =
    tr(R.string.device_unlock_keys_refused, tr(com.wangzan101.mika.cap.phone.setup.ShellGrantHints.hintFor()))
