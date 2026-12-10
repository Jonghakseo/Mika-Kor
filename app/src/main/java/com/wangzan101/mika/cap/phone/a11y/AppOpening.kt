// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.a11y

import android.content.Intent
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import com.wangzan101.mika.core.screen.uistate.ActionResult
import com.wangzan101.mika.core.screen.uistate.AppWait
import com.wangzan101.mika.core.screen.uistate.LaunchChooser
import com.wangzan101.mika.cap.phone.shell.ShellService
import com.wangzan101.mika.media.ShareableFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Open app / share / links: launch onto the virtual display, wait for it to reach the foreground, recognize the chooser where the system asks which app to open with.
 * Shared fields and methods of [AndroidScreen] are accessed through the back reference [screen].
 */
internal class AppOpening(private val screen: AndroidScreen) {

    suspend fun openApp(packageName: String, cold: Boolean): ActionResult = open(packageName, null, cold)

    /**
     * Open the copy installed in another user [userId] (the caller has checked it against [appCopies] first): before launching, the built-in helper checks again by the same rule whether that user is usable,
     * and if not, copy_not_found; reservation and cold start only look at this copy. When [userId] is Mika's own user, this equals [openApp].
     */
    suspend fun openAppCopy(packageName: String, userId: Int, cold: Boolean): ActionResult =
        open(packageName, userId.takeIf { it != AndroidScreen.myUser }, cold)

    /**
     * Wait for other tasks to release [packageName] (requested when the model opened it): released means it is no longer on another display and no other task holds it in the reservation registry.
     * Only meaningful for parallel tasks; otherwise no other task competes for it.
     */
    suspend fun awaitAppFree(packageName: String, userId: Int?, timeoutMs: Long): AppWait {
        if (!screen.checkOtherTasks) return AppWait.Unsupported
        val user = userId?.takeIf { it != AndroidScreen.myUser }
        return screen.awaitApp(packageName, user, timeoutMs) {
            withContext(Dispatchers.IO) { !onOtherDisplay(packageName, user) && screen.appFree(packageName, user) }
        }
    }

    /** This package (the copy in [user]) is open right now on another of Mika's displays (in another task's hands). */
    internal fun onOtherDisplay(packageName: String, user: Int?): Boolean {
        val other = runCatching { if (user == null) screen.shell.displayOfPackage(packageName) else screen.shell.displayOfPackageInUser(packageName, user) }.getOrDefault(-1)
        return other >= 0 && other != screen.display.current?.displayId
    }

    /** Shared part of [openApp] / [openAppCopy]; null [user] means the original copy. */
    internal suspend fun open(packageName: String, user: Int?, cold: Boolean): ActionResult = withContext(Dispatchers.IO) {
        // The same app cannot be on two displays at once: the system would move the whole task over, which amounts to taking it from another task. When installed twice, each copy counts separately
        if (screen.checkOtherTasks) {
            if (onOtherDisplay(packageName, user)) return@withContext AndroidScreen.IN_USE_BY_OTHER
            if (!(if (user == null) screen.reserve(packageName) else screen.reserveCopy(packageName, user))) return@withContext AndroidScreen.IN_USE_BY_OTHER
        }
        // Top window before opening: only something appearing after it can be a chooser caused by this launch (if nothing was picked last time and it is opened again, it is still the same chooser)
        val before = if (screen.hasDisplay) screen.topWindowPackage().takeIf { it != screen.chooserPackage } else null
        val id = screen.display.get().displayId
        // Frame freshness counts from this launch: later screenshots and text recognition only accept frames that arrive after it (see FrameFreshness)
        val startedAt = System.nanoTime()
        screen.beforeOpen(packageName, user)
        fun launch() = when {
            user != null -> screen.shell.startAppInUser(id, packageName, user, cold)
            cold -> screen.shell.restartApp(id, packageName)
            else -> screen.shell.startApp(id, packageName)
        }
        var code = launch()
        val retryUntil = SystemClock.uptimeMillis() + AndroidScreen.IN_USE_RETRY_MS
        while (code == ShellService.START_IN_USE_ON_MAIN && SystemClock.uptimeMillis() < retryUntil) {
            delay(AndroidScreen.IN_USE_POLL_MS)
            code = launch()
        }
        if (code != ShellService.START_OK && code != ShellService.START_OK_COLD_IGNORED) screen.notOpened(packageName, user)
        when (code) {
            ShellService.START_OK, ShellService.START_OK_COLD_IGNORED -> Unit
            ShellService.START_IN_USE_ON_MAIN -> return@withContext ActionResult.Failed("app_in_use_by_user")
            ShellService.START_IN_USE_BY_OTHER -> return@withContext AndroidScreen.IN_USE_BY_OTHER
            ShellService.START_NOT_FOUND -> return@withContext ActionResult.Failed("app_not_found")
            ShellService.START_USER_NOT_ALLOWED -> return@withContext ActionResult.Failed(AndroidScreen.COPY_NOT_FOUND)
            else -> return@withContext ActionResult.Failed("launch_failed")
        }
        // When the same app just returns to an existing static page, a new frame may never come, and the old frame is still the current screen; a cold start, the other user copy or a different app must wait for a new frame.
        val needsNewFrame = cold || user != null || before != packageName
        awaitOpened(packageName, before, hint = if (code == ShellService.START_OK_COLD_IGNORED) AndroidScreen.HINT_COLD_IGNORED else null, user = user,
            launchedAt = if (needsNewFrame) startedAt else 0L)
    }

    /**
     * Share text to [packageName]: like [openApp], the display is created on first use, it is not opened while the user is using it on the main screen, and after opening it likewise waits for it to reach the foreground
     * and recognizes the system asking which app to open with. cannot_share when this app does not accept text shares. Only opens the share page; whether to send is up to the model tapping on that page.
     */
    suspend fun shareText(packageName: String, text: String): ActionResult = withContext(Dispatchers.IO) {
        if (screen.checkOtherTasks) {
            val other = runCatching { screen.shell.displayOfPackage(packageName) }.getOrDefault(-1)
            if (other >= 0 && other != screen.display.current?.displayId) return@withContext AndroidScreen.IN_USE_BY_OTHER
            if (!screen.reserve(packageName)) return@withContext AndroidScreen.IN_USE_BY_OTHER
        }
        val before = if (screen.hasDisplay) screen.topWindowPackage().takeIf { it != screen.chooserPackage } else null
        val id = screen.display.get().displayId
        val startedAt = System.nanoTime()
        screen.beforeOpen(packageName, null)
        val code = runCatching { screen.shell.startShare(id, packageName, text) }.getOrDefault(ShellService.START_ERROR)
        if (code != ShellService.START_OK) screen.notOpened(packageName, null)
        when (code) {
            ShellService.START_OK -> Unit
            ShellService.START_IN_USE_ON_MAIN -> return@withContext ActionResult.Failed("app_in_use_by_user")
            ShellService.START_IN_USE_BY_OTHER -> return@withContext AndroidScreen.IN_USE_BY_OTHER
            ShellService.START_UNRESOLVED -> return@withContext ActionResult.Failed("cannot_share")
            else -> return@withContext ActionResult.Failed("launch_failed")
        }
        awaitOpened(packageName, before, hint = null, sharing = true, launchedAt = startedAt)
    }

    val canShareAudio: Boolean get() = screen.shareAudioFile != null
    val canShareImage: Boolean get() = screen.shareImageFile != null
    val canShareVideo: Boolean get() = screen.shareVideoFile != null

    /** Hand audio to the target app, flow in [shareFile]; the audio is first turned into a content URI by [AndroidScreen.shareAudioFile]. */
    suspend fun shareAudio(packageName: String, path: String, text: String?): ActionResult =
        shareFile(screen.shareAudioFile, packageName, path, text)

    /** Same as [shareAudio], only hands an image to the target app. */
    suspend fun shareImage(packageName: String, path: String, text: String?): ActionResult =
        shareFile(screen.shareImageFile, packageName, path, text)

    /** Same as [shareAudio], only hands a video to the target app. */
    suspend fun shareVideo(packageName: String, path: String, text: String?): ActionResult =
        shareFile(screen.shareVideoFile, packageName, path, text)

    /** The same open/reserve/wait flow as [shareText]; the file is first turned into a content URI by [resolve] (null when this capability is missing). Only opens the share page, does not send. */
    private suspend fun shareFile(
        resolve: (suspend (path: String) -> ShareableFile?)?,
        packageName: String,
        path: String,
        text: String?,
    ): ActionResult = withContext(Dispatchers.IO) {
        val share = resolve?.invoke(path) ?: return@withContext ActionResult.Failed("unsupported")
        if (screen.checkOtherTasks) {
            val other = runCatching { screen.shell.displayOfPackage(packageName) }.getOrDefault(-1)
            if (other >= 0 && other != screen.display.current?.displayId) return@withContext AndroidScreen.IN_USE_BY_OTHER
            if (!screen.reserve(packageName)) return@withContext AndroidScreen.IN_USE_BY_OTHER
        }
        val before = if (screen.hasDisplay) screen.topWindowPackage().takeIf { it != screen.chooserPackage } else null
        val id = screen.display.get().displayId
        val startedAt = System.nanoTime()
        screen.beforeOpen(packageName, null)
        val code = runCatching { screen.shell.startShareFile(id, packageName, share.uri.toString(), share.mime, text.orEmpty()) }
            .getOrDefault(ShellService.START_ERROR)
        if (code != ShellService.START_OK) screen.notOpened(packageName, null)
        when (code) {
            ShellService.START_OK -> Unit
            ShellService.START_IN_USE_ON_MAIN -> return@withContext ActionResult.Failed("app_in_use_by_user")
            ShellService.START_IN_USE_BY_OTHER -> return@withContext AndroidScreen.IN_USE_BY_OTHER
            ShellService.START_UNRESOLVED -> return@withContext ActionResult.Failed("cannot_share")
            else -> return@withContext ActionResult.Failed("launch_failed")
        }
        awaitOpened(packageName, before, hint = null, sharing = true, launchedAt = startedAt)
    }

    /**
     * Open Mika's compatibility self-check page on Mika's display ([intent] names the component; only for the compatibility self-check). That page is only open to callers at the shell level,
     * so it is handed to the built-in helper to launch directly onto this display as shell (the helper only accepts this one component); shell launches are not subject to background activity start limits, so it works whether or not Mika is in the foreground.
     * After that, like [openApp], wait for it to reach the top of Mika's display; the display is created on first use.
     */
    suspend fun openOwnPage(intent: Intent): ActionResult = withContext(Dispatchers.IO) {
        val before = if (screen.hasDisplay) screen.topWindowPackage().takeIf { it != screen.chooserPackage } else null
        val id = screen.display.get().displayId
        val startedAt = System.nanoTime()
        when (runCatching { screen.shell.startSystemAction(id, intent, null) }.getOrDefault(ShellService.START_ERROR)) {
            ShellService.START_OK -> Unit
            ShellService.START_INVALID_LINK -> return@withContext ActionResult.Failed("own_page_not_allowed")
            else -> return@withContext ActionResult.Failed("launch_failed")
        }
        awaitOpened(screen.a11y.packageName, before, hint = null, launchedAt = if (before != screen.a11y.packageName) startedAt else 0L)
    }

    /**
     * After the launch is issued: wait for [packageName] to reach the top of Mika's display, or for the system to first ask which app to open with ([before] is the package of the top window before the launch).
     * [sharing]: this is a share (when the app has several share targets, the system asks which to use, and the options may not include the app name): the top changing to a system package's window also counts as asking.
     */
    internal suspend fun awaitOpened(
        packageName: String, before: String?, hint: String?, sharing: Boolean = false, user: Int? = null, launchedAt: Long = 0L,
    ): ActionResult {
        val beforeTree = screen.treeHash()
        screen.targetPackage = packageName
        screen.chooserPackage = null
        screen.requestedUser = user
        // From the start of waiting for the window to reach the top, every return path is guarded (including system choosers), not just the final success path blocking old frames.
        // A static page of the same app need not wait for a new frame separately, but that cannot be used to clear a guard from the previous launch that a new frame has not yet lifted.
        if (launchedAt > 0) screen.frameGuardSince = launchedAt
        // Only when it really is still on the original page can the original static frame keep being used after a failure; if it has switched away or changed page, a new frame must still be waited for.
        fun clearGuardIfUnchanged() {
            val now = screen.foregroundTaskPackage() ?: ScreenReader.topPackage(screen.windows())
            if (now == before && screen.treeHash() == beforeTree) screen.frameGuardSince = null
        }
        // Opened: the top task on Mika's display is it (when the task can't be queried, fall back to the top window read through accessibility); when a specific copy was requested, it must also be a task of that user
        fun launched(): Boolean = (screen.foregroundTaskPackage()?.let { it == packageName } ?: (ScreenReader.topPackage(screen.windows()) == packageName)) &&
            (user == null || screen.userOf(runCatching { screen.shell.topTaskId(screen.displayId) }.getOrDefault(-1)).let { it < 0 || it == user })
        fun picker(): String? = if (sharing) screen.systemPickerOf(packageName, before) else null
        val deadline = SystemClock.uptimeMillis() + AndroidScreen.LAUNCH_WAIT_MS
        // When the system first asks which app to open with, the app will not reach the foreground by itself: stop waiting idly once the chooser is seen
        while (!launched() && screen.chooserOf(packageName, before) == null && picker() == null && SystemClock.uptimeMillis() < deadline) delay(AndroidScreen.POLL_MS)
        screen.waitStable(AndroidScreen.SETTLE_CAP_MS)
        val onTop = launched()
        val task = if (onTop) screen.shell.topTaskId(screen.displayId) else -1
        screen._target.value = AndroidScreen.TargetApp(packageName, task, if (task >= 0) screen.userOf(task) else user ?: -1)
        if (!onTop && user != null) {
            // The other copy was requested, but the system first asks which app to open with: tap the options one by one ourselves and recognize which copy opens, instead of leaving the model to guess
            if (chooserTargets(packageName, before) != null) return resolveCopyChooser(packageName, user, before, hint)
                .also { if (it is ActionResult.Failed) clearGuardIfUnchanged() }
            // What opened directly is the other copy of this app: fail truthfully, do not treat it as the requested copy
            if (screen.foregroundTaskPackage() == packageName) return copyNotOpened(user, screen.userOf(runCatching { screen.shell.topTaskId(screen.displayId) }.getOrDefault(-1)))
                .also { clearGuardIfUnchanged() }
        }
        // The system is asking which app to open with (the app is installed twice etc.): counts as opened, wait for the model to choose; once chosen, the app reaches the foreground and later actions recognize it as the target as usual.
        // A system window (permission dialog) covering the app when it is already on top does not count
        if (!onTop) screen.chooserOf(packageName, before)?.let { first ->
            // Only ask how many copies are installed the first time this comes up, so the other copy can be marked
            if (screen.profiles == null) screen.otherProfiles()
            val choice = screen.chooserOf(packageName, before) ?: first
            screen.chooserPackage = choice.packageName
            return screen.ok().copy(chooser = choice, appSwitched = null, switchedByTarget = false)
        }
        // When sharing, the system asks which of this app's share pages to use: this also counts as opened, wait for the model to choose
        if (!onTop) picker()?.let { pkg ->
            screen.chooserPackage = pkg
            return screen.ok(hint = AndroidScreen.HINT_SHARE_PICKER).copy(appSwitched = null, switchedByTarget = false)
        }
        // If it did not open, say so truthfully, and state what is on top right now; do not report success
        if (!onTop) {
            clearGuardIfUnchanged()
            val now = screen.foregroundTaskPackage() ?: ScreenReader.topPackage(screen.windows())
            // The other copy was requested, but the top is the other copy of this app
            val copy = if (user != null && now == packageName) " (a different copy of the app)" else ""
            return ActionResult.Failed("app_not_in_front", hint = now?.let { "In the foreground now: $it$copy." } ?: "Nothing came to the foreground.")
        }
        // A stable tree only means the window reached the top; the frame may not be composed yet: wait for the first frame after this launch; if none comes, keep blocking old frames,
        // and do not hand the model the afterimage of the previous screen left in the buffer as the frame of this launch (issue #253)
        if (launchedAt > 0) screen.awaitFrameAfter(launchedAt)
        // Opened, but a window from another package covers it (permission popup, account picker): say truthfully whose it is; it still counts as opened
        val cover = ScreenReader.topPackage(screen.windows())?.takeIf { it != packageName }
        return screen.ok(hint = hint).let { if (cover != null) it.copy(coveredBy = cover, appSwitched = null, switchedByTarget = false) else it }
    }

    /**
     * The copy in another user [user] was requested, but the system asks on Mika's display which app to open with (the options may have identical names, so it is impossible to tell which is which):
     * tap the options one by one, wait for it to open, and read the user of the top task; if it is the requested copy, it counts as opened. If not, press back once to send it to the background (it may be a task of the copy in the user's hands,
     * so do not end it), then open again and tap the next one. If none of them is it after trying all, fail truthfully with copy_not_opened, saying which copy opened; never treat the wrong copy as success.
     */
    internal suspend fun resolveCopyChooser(packageName: String, user: Int, before: String?, hint: String?): ActionResult {
        fun topTask() = runCatching { screen.shell.topTaskId(screen.displayId) }.getOrDefault(-1)
        suspend fun opened(): ActionResult? {
            if (screen.foregroundTaskPackage() != packageName) return null
            val task = topTask()
            if (screen.userOf(task) != user) return null
            screen._target.value = AndroidScreen.TargetApp(packageName, task, user)
            return screen.ok(hint = hint)
        }
        var tried = 0
        var shown: Int? = null
        while (true) {
            val targets = chooserTargets(packageName, before) ?: break
            if (tried >= targets.size) break
            val (x, y) = targets[tried++]
            if (!runCatching { screen.shell.injectTap(screen.displayId, x, y) }.getOrDefault(false)) break
            val deadline = SystemClock.uptimeMillis() + AndroidScreen.LAUNCH_WAIT_MS
            while (screen.foregroundTaskPackage() != packageName && SystemClock.uptimeMillis() < deadline) delay(AndroidScreen.POLL_MS)
            screen.waitStable(AndroidScreen.SETTLE_CAP_MS)
            if (screen.foregroundTaskPackage() != packageName) break
            opened()?.let { return it }
            shown = screen.userOf(topTask())
            Log.i(AndroidScreen.TAG, "chooser option $tried opened user $shown, not the requested $user")
            screen.injectKey(KeyEvent.KEYCODE_BACK)
            screen.waitStable(AndroidScreen.SETTLE_CAP_MS)
            if (tried >= targets.size) break
            if (runCatching { screen.shell.startAppInUser(screen.displayId, packageName, user, false) }.getOrDefault(ShellService.START_ERROR) != ShellService.START_OK) break
            val until = SystemClock.uptimeMillis() + AndroidScreen.LAUNCH_WAIT_MS
            while (chooserTargets(packageName, before) == null && SystemClock.uptimeMillis() < until) {
                // This time the requested copy opened directly
                opened()?.let { return it }
                delay(AndroidScreen.POLL_MS)
            }
        }
        return copyNotOpened(user, shown)
    }

    /** The requested copy [user] did not open; [shown] is the user of the copy that did open (null / negative when nothing opened or it can't be read). */
    internal fun copyNotOpened(user: Int, shown: Int?): ActionResult.Failed {
        val what = when {
            shown == null || shown < 0 -> "Nothing from the app came to the front."
            shown == AndroidScreen.myUser -> "The main app opened instead (user $shown)."
            else -> "The copy in user $shown opened instead."
        }
        return ActionResult.Failed(AndroidScreen.COPY_NOT_OPENED, "$what Requested: the copy in user $user.")
    }

    /** When the system asks on Mika's display which app to open with, the center points of the options (screen pixels, in option order); null when it is not asking. Recognized the same way as [chooserOf]. */
    internal fun chooserTargets(packageName: String, before: String?): List<Pair<Int, Int>>? {
        val w = ScreenReader.contentWindows(screen.windows()).firstOrNull { it.root != null } ?: return null
        val pkg = w.root?.packageName?.toString() ?: return null
        if (pkg == packageName || pkg == before || !screen.isSystemPackage(pkg)) return null
        val label = screen.appLabel(packageName) ?: return null
        val entries = ScreenReader.read(listOf(w), screen.screenWidth, screen.screenHeight).entries
        val picked = LaunchChooser.optionIndices(label, entries.map { it.element }) ?: return null
        return picked.map { i -> android.graphics.Rect().also(entries[i].node::getBoundsInScreen).let { it.centerX() to it.centerY() } }
    }
}
