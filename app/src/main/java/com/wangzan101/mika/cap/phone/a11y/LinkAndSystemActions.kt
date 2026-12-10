// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.a11y

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.SystemClock
import com.wangzan101.mika.cap.phone.a11y.AndroidScreen.Companion.ALARM_POLL_MS
import com.wangzan101.mika.cap.phone.a11y.AndroidScreen.Companion.ALARM_WAIT_MS
import com.wangzan101.mika.cap.phone.a11y.AndroidScreen.Companion.IN_USE_BY_OTHER
import com.wangzan101.mika.cap.phone.a11y.AndroidScreen.Companion.LAUNCH_WAIT_MS
import com.wangzan101.mika.cap.phone.a11y.AndroidScreen.Companion.POLL_MS
import com.wangzan101.mika.cap.phone.a11y.AndroidScreen.Companion.SETTLE_CAP_MS
import com.wangzan101.mika.cap.phone.a11y.AndroidScreen.Companion.SYSTEM_ACTION_REQUEST
import com.wangzan101.mika.cap.phone.a11y.AndroidScreen.TargetApp
import com.wangzan101.mika.cap.phone.shell.ShellService
import com.wangzan101.mika.cap.phone.shell.SystemIntents
import com.wangzan101.mika.core.device.access.AppAccessState
import com.wangzan101.mika.core.screen.uistate.ActionResult
import com.wangzan101.mika.core.screen.uistate.SystemAction
import com.wangzan101.mika.core.screen.uistate.SystemActionResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Open links / settings pages, and do system actions through standard Android intents: launch onto the virtual display, wait for it to reach the foreground, verify where it landed.
 * Shared fields and methods of [AndroidScreen] are accessed through [screen] (method bodies are inside `with(screen)`).
 */
internal class LinkAndSystemActions(private val screen: AndroidScreen) {

    /**
     * Open a link or a settings page. Like [openApp], the display is created on first use; it does not open while the user is using that app on the main screen.
     * A settings page is expected to land in the system Settings package, and one that names an app in that app; landing elsewhere (system chooser, redirect page) still succeeds, with a hint.
     */
    suspend fun openLink(action: String?, uri: String?, packageName: String?): ActionResult = withContext(Dispatchers.IO) {
        with(screen) {
            // One that names an app has been checked by the app access boundary; for one that does not, when the list is non-empty, pick a handler that is not blocked here
            val pinned = packageName ?: allowedLinkHandler(action, uri)
            val id = display.get().displayId
            val expected = pinned ?: settingsPackage.takeIf { action != null }
            if (checkOtherTasks && expected != null && !reserve(expected)) return@withContext IN_USE_BY_OTHER
            val before = ScreenReader.topPackage(windows())
            val beforeTree = treeHash()
            val startedAt = System.nanoTime()
            // When it is known in advance who opens it (an app was named, a settings page, a link only one app handles): mute it before launching
            val early = expected ?: linkHandler(action, uri)
            early?.let { beforeOpen(it, null) }
            val code = shell.startView(id, action, uri, pinned)
            if (code != ShellService.START_OK) early?.let { notOpened(it, null) }
            when (code) {
                ShellService.START_OK -> Unit
                ShellService.START_IN_USE_ON_MAIN -> return@withContext ActionResult.Failed("app_in_use_by_user")
                ShellService.START_IN_USE_BY_OTHER -> return@withContext IN_USE_BY_OTHER
                ShellService.START_UNRESOLVED -> return@withContext ActionResult.Failed("link_unresolved")
                ShellService.START_INVALID_LINK -> return@withContext ActionResult.Failed("invalid_link")
                else -> return@withContext ActionResult.Failed("launch_failed")
            }
            // A link may land in another app, a system chooser or a new page of the same app; the frame from before the launch must not be handed out in those cases either.
            frameGuardSince = startedAt
            fun landed(): Boolean {
                val top = ScreenReader.topPackage(windows())
                return if (expected != null) top == expected else top != null && (top != before || treeHash() != beforeTree)
            }
            val deadline = SystemClock.uptimeMillis() + LAUNCH_WAIT_MS
            while (!landed() && SystemClock.uptimeMillis() < deadline) delay(POLL_MS)
            waitStable(SETTLE_CAP_MS)
            val top = ScreenReader.topPackage(windows())
            val changed = top != before || treeHash() != beforeTree
            if (changed) awaitFrameAfter(startedAt) else frameGuardSince = null
            // Only accept the app that really opened the link: when it lands in a system chooser or elsewhere, do not treat that as the target
            val opened = top?.takeIf { if (expected != null) it == expected else it !in systemPickers }
            if (opened != null) {
                // For a link whose opener was not known in advance, reserve after it lands; if the reservation fails, do not undo (the shell has already checked the other displays)
                if (checkOtherTasks) reserve(opened)
                targetPackage = opened
                requestedUser = null
                val task = shell.topTaskId(displayId)
                _target.value = TargetApp(opened, task, userOf(task))
            }
            ok(hint = if (expected != null && top != expected) hintLinkElsewhere(top, expected) else null)
        }
    }

    /**
     * Do system actions through standard Android intents (see [SystemIntents]). First check on Mika's side who handles it (capability detection, no display needed): not_supported if nobody;
     * when there are several, pick one directly by [SystemIntents.choose]. Then hand it to the built-in helper to launch onto Mika's display (created on first use), watching the main screen before and after the action as usual.
     * Alarms and timers should be set silently: afterwards read the system's next alarm to check; if the app opened a UI anyway, report it truthfully. The alarm list and a new event wait for that app to reach the top.
     */
    suspend fun systemAction(action: SystemAction): SystemActionResult = withContext(Dispatchers.IO) {
        with(screen) {
            val intent = SystemIntents.toIntent(SystemIntents.spec(action))
            val pm = a11y.packageManager
            val handlers = runCatching {
                pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY).map {
                    SystemIntents.Handler(it.activityInfo.packageName, it.activityInfo.name, (it.activityInfo.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0)
                }
            }.getOrDefault(emptyList())
            val default = defaultOf(pm, intent)
            // Only this place knows who handles it: skip blocked ones; refuse if all handlers are blocked
            val allowedHandlers = permitted(appAccess.current(), handlers) { it.packageName }
            val handler = SystemIntents.choose(allowedHandlers, default)
                ?: return@withContext SystemActionResult(ActionResult.Failed(SystemActionResult.NOT_SUPPORTED))
            val pkg = handler.packageName
            intent.component = android.content.ComponentName(pkg, handler.className)
            if (checkOtherTasks && !action.silent && !reserve(pkg)) return@withContext SystemActionResult(IN_USE_BY_OTHER, pkg)
            val alarms = a11y.getSystemService(AlarmManager::class.java)
            val alarmBefore = runCatching { alarms?.nextAlarmClock?.triggerTime }
            val id = display.get().displayId
            val topBefore = ScreenReader.topPackage(windows())
            val beforeTree = treeHash()
            val startedAt = System.nanoTime()
            val w = spill.armSpillWatch()
            // The handling page may require a permission (setting alarms) that shell lacks: prepare one that launches as Mika
            val asMika = PendingIntent.getActivity(a11y, SYSTEM_ACTION_REQUEST, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            // Ones set silently (alarms, timers) open no UI and are not muted: the clock has to ring on time
            if (!action.silent) beforeOpen(pkg, null)
            val code = runCatching { shell.startSystemAction(id, intent, asMika) }.getOrDefault(ShellService.START_ERROR)
            if (code != ShellService.START_OK && !action.silent) notOpened(pkg, null)
            when (code) {
                ShellService.START_OK -> Unit
                ShellService.START_IN_USE_ON_MAIN -> return@withContext SystemActionResult(ActionResult.Failed("app_in_use_by_user"), pkg)
                ShellService.START_IN_USE_BY_OTHER -> return@withContext SystemActionResult(IN_USE_BY_OTHER, pkg)
                ShellService.START_UNRESOLVED -> return@withContext SystemActionResult(ActionResult.Failed(SystemActionResult.NOT_SUPPORTED))
                else -> return@withContext SystemActionResult(ActionResult.Failed("launch_failed"), pkg)
            }
            if (!action.silent) frameGuardSince = startedAt
            fun top() = ScreenReader.topPackage(windows())
            var alarmAfter = alarmBefore.getOrNull()
            if (action is SystemAction.SetAlarm && alarmBefore.isSuccess) {
                // The clock app mostly writes in the background and then registers: wait for the system's next alarm to change, but only for a short while
                val deadline = SystemClock.uptimeMillis() + ALARM_WAIT_MS
                while (SystemClock.uptimeMillis() < deadline) {
                    alarmAfter = runCatching { alarms?.nextAlarmClock?.triggerTime }.getOrNull()
                    if (alarmAfter != alarmBefore.getOrNull()) break
                    delay(ALARM_POLL_MS)
                }
            } else if (!action.silent) {
                val deadline = SystemClock.uptimeMillis() + LAUNCH_WAIT_MS
                while (top() != pkg && SystemClock.uptimeMillis() < deadline) delay(POLL_MS)
            }
            waitStable(SETTLE_CAP_MS)
            val landed = top() == pkg
            // Should have been set silently, but that app's UI appeared on the screen
            val showing = action.silent && landed && topBefore != pkg
            if (!action.silent || showing) {
                val changed = top() != topBefore || treeHash() != beforeTree
                if (changed) awaitFrameAfter(startedAt) else frameGuardSince = null
            }
            if (landed && (!action.silent || showing)) {
                targetPackage = pkg
                requestedUser = null
                val task = runCatching { shell.topTaskId(displayId) }.getOrDefault(-1)
                _target.value = TargetApp(pkg, task, userOf(task))
            }
            val hint = if (!action.silent && !landed) hintNotInFront(top(), pkg) else null
            SystemActionResult(
                ok(hint = hint, spill = spill.takeSpill(w)), handledBy = pkg,
                nextAlarmBefore = alarmBefore.getOrNull(), nextAlarmAfter = alarmAfter, alarmReadable = alarmBefore.isSuccess, showing = showing,
            )
        }
    }

    /**
     * Who opens a link that names no app when the block list is non-empty: the system default if it is not blocked, otherwise the first one that is not blocked; refuse if all handlers are blocked.
     * null when the list is empty or no app can handle it (handed to the system as usual, without an extra lookup).
     */
    private fun allowedLinkHandler(action: String?, uri: String?): String? {
        val access = screen.appAccess.current()
        if (access.blocked.isEmpty()) return null
        val intent = Intent(action ?: Intent.ACTION_VIEW).apply {
            uri?.let { data = android.net.Uri.parse(it) }
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        val pm = screen.a11y.packageManager
        val candidates = runCatching { pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY).map { it.activityInfo.packageName }.distinct() }
            .getOrDefault(emptyList())
        if (candidates.isEmpty()) return null
        val allowed = permitted(access, candidates) { it }
        return defaultOf(pm, intent)?.takeIf { it in allowed } ?: allowed.first()
    }

    /** The handlers that are not blocked; returned unchanged when the list is empty; if all handlers are blocked, throws the refusal for the first one. */
    private fun <T> permitted(access: AppAccessState, handlers: List<T>, pkg: (T) -> String): List<T> {
        if (access.blocked.isEmpty()) return handlers
        val allowed = handlers.filter { access.denial(pkg(it)) == null }
        if (handlers.isNotEmpty() && allowed.isEmpty()) access.denial(pkg(handlers.first()))?.let { throw it }
        return allowed
    }

    /** The default handler package the system sets for this intent; null when it can't be read. */
    private fun defaultOf(pm: PackageManager, intent: Intent): String? =
        runCatching { pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName }.getOrNull()

    /** Who opens a link that names no app: the one the system settles on directly; null when the user would be asked to choose (landing in the system chooser) or it can't be read. */
    private fun linkHandler(action: String?, uri: String?): String? = runCatching {
        if (action != null || uri == null) return null
        val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(uri)).addCategory(Intent.CATEGORY_BROWSABLE)
        screen.a11y.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
    }.getOrNull()?.takeIf { it !in screen.systemPickers }

    private fun hintLinkElsewhere(top: String?, expected: String) =
        "The link opened, but the screen shows ${top ?: "no app yet"} instead of $expected: a system chooser or a redirect page may have taken it. Observe before acting."

    private fun hintNotInFront(top: String?, expected: String) =
        "$expected took the action, but the screen shows ${top ?: "no app yet"}. Observe before acting."
}
