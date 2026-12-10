// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika

import android.app.Activity
import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.Process
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.calls.CallStandbyRecoveryJob
import com.wangzan101.mika.cap.sandbox.RuntimePreparer
import com.wangzan101.mika.mcp.McpService
import com.wangzan101.mika.miniapp.NoticeFeedListener
import com.wangzan101.mika.sandbox.SandboxService
import com.wangzan101.mika.settings.ChatGptSignInService
import com.wangzan101.mika.settings.FeatureFlags
import com.wangzan101.mika.task.TaskService
import com.wangzan101.mika.task.TriggerRuntime

/**
 * Quit Mika completely: when the user swipes away the UI or the system reclaims the process, the accessibility service is still on, and the floating capsule and background tasks stay around.
 * Here the user explicitly taps "Quit" to really quit:
 * record the quit flag ([FeatureFlags.quitRequested]), hide the overlays, stop tasks, the computer connection and several foreground services, clear notifications, and finally end the process.
 * The accessibility service itself is not turned off (that is the user's own system setting, and it is needed the next time Mika is opened); when the system binds it again, the process stays quiet per the quit flag,
 * draws no capsule, does not restart the computer connection and does not recover anything for the user, until the user opens Mika themselves ([resume]).
 */
object MikaQuit {
    private val handler = Handler(Looper.getMainLooper())
    private var exit: Runnable? = null

    /**
     * Quit from here. When the UI is in the foreground, pass the Activity (which closes this screen too); from places without a UI, such as the floating capsule, pass the application context.
     * First hide the capsule and stop services right away, then after [EXIT_DELAY_MS] clear the notifications once more and end the process, leaving a little time for the aftercare of stopping services to finish
     * (when the task service is destroyed it marks interruptions and closes the page left in the background).
     */
    fun quit(context: Context) {
        val app = context.applicationContext as MikaApp
        FeatureFlags.get(app).setQuitRequested(true)
        // First remove the system alarms and the in-process long tasks, then stop the foreground services; when the system redelivers a start request to a service, it also refuses to work per the quit flag
        runCatching { TriggerRuntime.suspendAlarms(app) }
        stopAll(app)
        (context as? Activity)?.finishAndRemoveTask()
        // Each mini app takes a task slot of its own: if left in recents, it comes to the front after the process ends and the system brings Mika up again for it
        runCatching { closeAllTasks(app.getSystemService(ActivityManager::class.java).appTasks) { it.finishAndRemoveTask() } }
        runCatching { app.getSystemService(NotificationManager::class.java)?.cancelAll() }
        scheduleExit(app, EXIT_DELAY_MS, clearNotifications = true)
    }

    /**
     * Quit automatically when a scheduled task finishes and nothing else is on hand (set on the Scheduled tasks page, off by default, #962). Like [quit], it stops services and ends the process,
     * but the scheduled task alarms stay scheduled, and when the next one is due [resumeForSchedule] resumes by itself; the notifications of task results are kept too.
     */
    fun exitAfterSchedule(app: MikaApp) {
        // Task wrap-up is on a background thread; the phone call work and the lock-screen dialing state are managed by the main thread.
        handler.post {
            val flags = FeatureFlags.get(app)
            if (!flags.exitAfterScheduled() || flags.quitRequested() || hasWorkAfterSchedule(app)) return@post
            flags.setQuitRequested(true, keepSchedules = true)
            stopAll(app)
            scheduleExit(app, SCHEDULE_EXIT_DELAY_MS, clearNotifications = false) {
                if (!flags.quitRequested() || !flags.quitKeepsSchedules()) return@scheduleExit false
                if (!hasWorkAfterSchedule(app)) return@scheduleExit true
                resume(app)
                false
            }
        }
    }

    private fun hasWorkAfterSchedule(app: MikaApp): Boolean =
        app.foreground.visible.value || app.taskState.busy.value || app.taskState.runs.value.isNotEmpty() ||
            app.runningCalls?.let { it.work != null || it.lockedDial != null } == true

    /** A scheduled task is due after an automatic quit: clear the quit flag, do what was skipped at quit, then start running. */
    fun resumeForSchedule(context: Context) {
        val app = context.applicationContext as MikaApp
        val flags = FeatureFlags.get(app)
        if (!flags.quitRequested() || !flags.quitKeepsSchedules()) return
        handler.post {
            exit?.let(handler::removeCallbacks)
            exit = null
            app.capsule.resume()
        }
        flags.setQuitRequested(false)
        app.resumeAfterQuit()
    }

    private fun stopAll(app: MikaApp) {
        // The overlay hangs off the accessibility service and may still be alive until the process ends: tear it down right away rather than waiting for the process
        runCatching { app.capsule.stopNow() }
        // Remove the periodic check of incoming-call standby as well; it is scheduled again per the original authorization when Mika is reopened
        CallStandbyRecoveryJob.reconcile(app, authorized = false)
        runCatching { RuntimePreparer.stop(app) }
        // Each remote channel stops listening and stops its keep-alive service
        runCatching { app.channels.stopAll { app.stopService(Intent(app, it)) } }
        // With Proactive on, stop reading notifications: ask the system to unbind the listener, so that the system doesn't bring the process back up for it
        runCatching { if (FeatureFlags.get(app).proactive()) app.proactive.pause() }
        // With Proactive off and the listener connected only for a mini app's notification data source, ask the system to unbind it just the same
        runCatching { NoticeFeedListener.release(app) }
        runCatching { app.mcp.stopServer() }
        runCatching { app.chatGptSignIn.cancel() }
        runCatching { app.stopService(Intent(app, TaskService::class.java)) }
        runCatching { app.stopService(Intent(app, McpService::class.java)) }
        runCatching { app.stopService(Intent(app, SandboxService::class.java)) }
        runCatching { app.stopService(Intent(app, ChatGptSignInService::class.java)) }
    }

    /**
     * The user opened Mika again: cancel the quit not yet executed, clear the quit flag, and let the capsule and what was skipped at startup (aftercare of unfinished runs,
     * runtime environment preparation) go on as usual. This is also the path when the process was already ended and the system brings it up again.
     */
    fun resume(context: Context) {
        exit?.let(handler::removeCallbacks)
        exit = null
        val app = context.applicationContext as MikaApp
        val flags = FeatureFlags.get(app)
        if (!flags.quitRequested()) return
        flags.setQuitRequested(false)
        app.capsule.resume()
        app.resumeAfterQuit()
    }

    private fun scheduleExit(app: MikaApp, delayMs: Long, clearNotifications: Boolean, shouldExit: () -> Boolean = { true }) {
        exit?.let(handler::removeCallbacks)
        val r = Runnable {
            exit = null
            if (!shouldExit()) return@Runnable
            // Stopping services may have posted another "Task interrupted"; clear everything before leaving
            if (clearNotifications) app.getSystemService(NotificationManager::class.java)?.cancelAll()
            Process.killProcess(Process.myPid())
        }
        exit = r
        handler.postDelayed(r, delayMs)
    }

    /** Leaves a little time to stop services and write conversations; to the user it looks like quitting on tap, with no noticeable pause. */
    private const val EXIT_DELAY_MS = 800L

    /** Nobody is waiting on an automatic quit: leave a few more seconds for the tasks' aftercare (conversation, results, scheduled ledger) to finish writing. */
    private const val SCHEDULE_EXIT_DELAY_MS = 5_000L
}

/** On quit, close each of Mika's task slots ([tasks]) with [close]; if one can't be closed (already gone), keep closing the rest. */
internal fun <T> closeAllTasks(tasks: List<T>, close: (T) -> Unit) {
    tasks.forEach { runCatching { close(it) } }
}
