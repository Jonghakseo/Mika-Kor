// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.a11y

import com.wangzan101.mika.core.tool.StepTimer
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.SystemClock
import android.view.Display
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.wangzan101.mika.core.cap.phone.GesturePacing
import com.wangzan101.mika.core.cap.phone.TypingPacing
import com.wangzan101.mika.core.screen.uistate.ActionResult
import com.wangzan101.mika.core.screen.uistate.KeyInjectDenied
import com.wangzan101.mika.core.device.shell.KeyInjection
import com.wangzan101.mika.cap.phone.setup.ShellGrantHints
import com.wangzan101.mika.cap.phone.shell.AsciiTextKeys
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.media.ShareableFile
import com.wangzan101.mika.core.screen.uistate.APP_IN_USE_BY_OTHER_TASK
import com.wangzan101.mika.core.screen.uistate.AppWait
import com.wangzan101.mika.core.screen.uistate.AppCopy
import com.wangzan101.mika.core.screen.uistate.AppProfiles
import com.wangzan101.mika.core.screen.uistate.LaunchChoice
import com.wangzan101.mika.core.screen.uistate.LaunchChooser
import com.wangzan101.mika.core.screen.uistate.OpenedElsewhere
import com.wangzan101.mika.core.screen.uistate.ScreenCheck
import com.wangzan101.mika.core.screen.uistate.ScreenPort
import com.wangzan101.mika.core.screen.uistate.ScreenEvent
import com.wangzan101.mika.core.screen.uistate.ScreenSnapshot
import com.wangzan101.mika.core.screen.uistate.VisibleTextLine
import com.wangzan101.mika.core.screen.uistate.SystemCommandResult
import com.wangzan101.mika.core.screen.uistate.SystemAction
import com.wangzan101.mika.core.screen.uistate.SystemActionResult
import com.wangzan101.mika.core.screen.uistate.WheelOutcome
import com.wangzan101.mika.core.screen.visual.FrameGrid
import com.wangzan101.mika.core.screen.uistate.Verification
import com.wangzan101.mika.cap.phone.display.FrameMath
import com.wangzan101.mika.cap.phone.display.LazyAgentDisplay
import com.wangzan101.mika.shell.IMikaShell
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.Lock
import java.util.concurrent.locks.ReentrantLock
import kotlin.math.min

/**
 * Android implementation of [ScreenPort]: reads the accessibility windows of the Agent's virtual display and operates on that display.
 * After each action, waits for the UI to settle, verifies by the UI tree fingerprint (helped by the frame) whether it took effect, and checks whether another app has switched away the foreground.
 * The virtual display is created only when needed (first launch_app, or system commands and event tools): before that, reading the screen gives a blank screen and other actions fail with [NO_APP_OPEN]; these actions do not create the display themselves.
 * A created display does not mean an app was opened: for a task that only runs system commands, the display is empty.
 */
class AndroidScreen(
    internal val a11y: ScreenAccessibility,
    internal val shell: IMikaShell,
    internal val display: LazyAgentDisplay,
    /** true while the clipboard is temporarily replaced with Mika's text, false after it is restored; the task service records this so that after an unexpected process exit it is restored at the next startup. */
    internal val clipHeld: (Boolean) -> Unit = {},
    /** The clipboard is global: when several tasks run at once, the last-resort paste shares one lock. */
    internal val clipLock: Lock = ReentrantLock(),
    /** true for parallel tasks: before opening an app, check whether it is in use by another task on another of Mika's displays. */
    internal val checkOtherTasks: Boolean = false,
    /** For parallel tasks, reserve this package for this task; returns false when another task holds it (and is still using it). */
    internal val reserve: (String) -> Boolean = { true },
    /** Like [reserve], but reserves the copy installed in another user (user ID): reserved separately from the original, so two tasks can each use one copy. */
    internal val reserveCopy: (String, Int) -> Boolean = { _, _ -> true },
    /** After the clipboard is replaced, hands over the user's original text and the text Mika put in, to keep an encrypted backup (used to restore after the process is killed). */
    internal val clipSaved: (original: String, ours: String) -> Unit = { _, _ -> },
    /** The app is in the user's hands right now (takeover): whatever opens on the main screen then is the user's business, do not move it. */
    internal val handedOver: () -> Boolean = { false },
    /** Gesture pacing: pause before touch-down, press duration, touch point offset, swipe arc and speed (see [GesturePacing]). */
    internal val pacing: GesturePacing = GesturePacing.human(),
    /** Typing pacing in the app with this package name (see [TypingPacing]); by default the whole text is written at once. */
    internal val typing: (String?) -> TypingPacing = { TypingPacing.Instant },
    /** Before the launch is issued: the app to open is [packageName] (the copy in user [user]; null for the original). The task service mutes it in advance so it is silent from the start. */
    internal val onBeforeOpen: (packageName: String, user: Int?) -> Unit = { _, _ -> },
    /** Launch refused, nothing opened: undo what [beforeOpen] did in advance. */
    internal val notOpened: (packageName: String, user: Int?) -> Unit = { _, _ -> },
    override val appAccess: com.wangzan101.mika.core.device.access.AppAccessPolicy = com.wangzan101.mika.core.device.access.AppAccessPolicy.ALLOW,
    /** Turn audio in the workspace into a shareable content URI; when null, this screen does not support audio sharing. */
    internal val shareAudioFile: (suspend (path: String) -> ShareableFile?)? = null,
    /** Turn an image in the workspace into a shareable content URI; when null, this screen does not support image sharing. */
    internal val shareImageFile: (suspend (path: String) -> ShareableFile?)? = null,
    /** Turn a video in the workspace into a shareable content URI; when null, this screen does not support video sharing. */
    internal val shareVideoFile: (suspend (path: String) -> ShareableFile?)? = null,
    /** For parallel tasks: according to the reservation registry, whether this task can take this package right now (the copy in [user]; null for the original). Only checks, does not reserve. */
    internal val appFree: (packageName: String, user: Int?) -> Boolean = { _, _ -> true },
    /**
     * For parallel tasks: wait up to that long for other tasks to release this package; [free] is the full check (not on another display, and not reserved by anyone in the registry).
     * The task service uses it to register "who is waiting for whom" and to detect mutual waits; while waiting, the UI says "waiting for another task to finish with some app".
     */
    internal val awaitApp: suspend (packageName: String, user: Int?, timeoutMs: Long, free: suspend () -> Boolean) -> AppWait =
        { _, _, _, _ -> AppWait.Unsupported },
) : ScreenPort {
    /** -1 before the display is created; only use it after confirming the display exists. */
    internal val displayId get() = display.current?.displayId ?: -1
    /** The display has been created (which does not mean an app was opened). */
    internal val hasDisplay get() = display.current != null
    internal val screenWidth get() = display.current?.width ?: display.width
    internal val screenHeight get() = display.current?.height ?: display.height
    internal val ids = NodeIds()

    /** Package most recently opened successfully by launch_app, used to tell whether it was switched away. */
    @Volatile internal var targetPackage: String? = null

    /** Package the task most recently issued a launch for (registered before the launch, without waiting for it to open): when it shows up, the task opened it, not the user. */
    @Volatile internal var openingPackage: String? = null

    /** Called before issuing a launch: first register the package to open, then hand over to the task service (muting etc.). */
    internal fun beforeOpen(packageName: String, user: Int?) {
        openingPackage = packageName
        onBeforeOpen(packageName, user)
    }

    /** Time (uptime ms) at which the task last started an action that changes the screen; used to tell whether an app newly appearing on the screen was opened by the task or by the user. */
    @Volatile var agentActAt = 0L

    /**
     * Whether the top of Mika's display changing to [t] was the user opening it on the main screen (tapping a notification or a home screen icon): the user's tap came after the task's last action, and just now,
     * and what appeared is not the app the task is using, not something moved back from there, and not Mika itself. Such an app belongs on the user's main screen (see [sendToMain]).
     */
    fun openedByUser(t: TargetApp): Boolean {
        val tap = ScreenAccessibility.lastMainTapAt
        if (tap == 0L || tap < agentActAt || SystemClock.uptimeMillis() - tap > USER_OPEN_WINDOW_MS) return false
        val target = _target.value
        return t.packageName != a11y.packageName && t.packageName != targetPackage && t.packageName != openingPackage &&
            t.packageName != target?.packageName &&
            t.taskId != target?.taskId && t.taskId !in spill.adopted
    }

    /** Move an app the user opened that landed on Mika's display back to the user's main screen; returns true if it was moved. */
    fun sendToMain(t: TargetApp): Boolean = t.taskId >= 0 && runCatching { shell.moveTask(t.taskId, Display.DEFAULT_DISPLAY) }.getOrDefault(false)

    /** Package of the window in which the system asked "open with which app" at the most recent app launch: having it in the foreground does not count as switched away. */
    @Volatile internal var chooserPackage: String? = null

    /**
     * The app the Agent is using and its task ID (-1 if it was not on top when opened); the task service uses it to mute and to watch whether it is moved away.
     * [userId] is the user that task belongs to (tells which copy when two are installed); -1 when it can't be read.
     */
    data class TargetApp(val packageName: String, val taskId: Int, val userId: Int = -1)

    internal val _target = MutableStateFlow<TargetApp?>(null)
    val target: StateFlow<TargetApp?> = _target.asStateFlow()

    internal val systemPickers: Set<String> by lazy { SystemPickers.resolve(a11y.packageManager) }

    /** Package of system Settings (resolved from Settings.ACTION_SETTINGS): a settings page the target app opens in its own task does not count as switched away. */
    internal val settingsPackage: String? by lazy { SystemPickers.settingsPackage(a11y.packageManager) }

    // ---------- Screen reading / screenshots / events ----------

    /** Sub-object for screen reading / screenshots / events, see [ScreenCapture]. */
    internal val capture = ScreenCapture(this)

    internal fun windows() = capture.windows()
    internal fun read() = capture.read()
    internal fun treeHash() = capture.treeHash()

    suspend fun accessPackages(): List<String?> = capture.accessPackages()
    suspend fun ensureDisplay() { capture.ensureDisplay() }

    // Time spent reading the screen, taking screenshots and recognizing text goes into this step's timing (see StepTimer; waiting for the UI inside them is not counted separately)
    override suspend fun snapshot(): ScreenSnapshot = StepTimer.measure(StepTimer.Part.Read) { capture.snapshot() }
    override suspend fun peek(): ScreenSnapshot = StepTimer.measure(StepTimer.Part.Read) { capture.peek() }
    internal suspend fun smsSnapshot(register: Boolean): ScreenSnapshot = capture.smsSnapshot(register)
    internal fun foregroundTaskPackage(): String? = capture.foregroundTaskPackage()
    fun foregroundApps(): Flow<TargetApp> = capture.foregroundApps()
    override suspend fun screenshotPng(): ByteArray? = StepTimer.measure(StepTimer.Part.Shot) { capture.screenshotPng() }
    internal fun frameServable(): Boolean = capture.frameServable()
    internal suspend fun awaitFrameAfter(startedAt: Long) = capture.awaitFrameAfter(startedAt)
    override suspend fun readVisibleText(): List<VisibleTextLine>? = StepTimer.measure(StepTimer.Part.Ocr) { capture.readVisibleText() }
    override suspend fun frameGrid(): FrameGrid? = capture.frameGrid()
    private val splash = SplashScan(this)
    override suspend fun skipScan(thorough: Boolean, ids: List<String>): com.wangzan101.mika.core.screen.uistate.SkipScan? = splash.scan(thorough, ids)
    override val splashMemory: com.wangzan101.mika.core.screen.uistate.SplashMemory get() = SplashButtons.of(a11y)
    override suspend fun clickSkip(key: Int): Boolean = splash.click(key)
    override suspend fun pageContent(cap: Int): Int? = splash.content(cap)
    override suspend fun tapSkip(x: Int, y: Int): Boolean = withContext(Dispatchers.IO) { hasDisplay && tapAt(x, y) }
    override fun uiChanges(): Flow<Unit> = kotlinx.coroutines.flow.flow {
        if (hasDisplay) emitAll(a11y.eventsFor(displayId).filter { it.eventType and IGNORED_EVENTS == 0 }.map { })
    }
    override suspend fun checkScreen(): ScreenCheck = capture.checkScreen()
    override suspend fun waitStable(timeoutMs: Long): Boolean = capture.waitStable(timeoutMs)
    override suspend fun awaitChange(timeoutMs: Long): Boolean = capture.awaitChange(timeoutMs)
    override suspend fun waitFor(condition: String, value: String?, timeoutMs: Long): Boolean = capture.waitFor(condition, value, timeoutMs)
    internal fun containsText(node: com.wangzan101.mika.core.screen.uistate.UiTreeNode, text: String): Boolean = capture.containsText(node, text)
    override suspend fun nextEvent(kind: String, packageName: String?, timeoutMs: Long): ScreenEvent? = capture.nextEvent(kind, packageName, timeoutMs)
    override suspend fun watchEvents(kind: String, packageName: String?, durationMs: Long, maxEvents: Int): List<ScreenEvent> = capture.watchEvents(kind, packageName, durationMs, maxEvents)


    /** Monotonic clock time (nanoseconds) at which the most recent launch started, compared with the frame timestamps of the virtual display producer. */
    @Volatile internal var frameGuardSince: Long? = null


    // ---------- Actions ----------

    /** Tap / swipe / scroll / back and other actions, see [ScreenActions]. */
    internal val actions = ScreenActions(this)

    override suspend fun systemCommand(command: String): SystemCommandResult? = actions.systemCommand(command)
    override suspend fun tapRef(ref: String, snapshotId: String): ActionResult = actions.tapRef(ref, snapshotId)
    override suspend fun tapXY(x: Int, y: Int): ActionResult = actions.tapXY(x, y)
    override suspend fun doubleTapRef(ref: String, snapshotId: String): ActionResult = actions.doubleTapRef(ref, snapshotId)
    override suspend fun doubleTapXY(x: Int, y: Int): ActionResult = actions.doubleTapXY(x, y)
    override suspend fun longPressRef(ref: String, snapshotId: String, holdMs: Long): ActionResult = actions.longPressRef(ref, snapshotId, holdMs)
    override suspend fun longPressXY(x: Int, y: Int, holdMs: Long): ActionResult = actions.longPressXY(x, y, holdMs)
    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult = actions.swipe(x1, y1, x2, y2, durationMs)
    override suspend fun gesture(paths: List<List<Pair<Int, Int>>>, durationMs: Long): ActionResult = actions.gesture(paths, durationMs)
    override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean): ActionResult = actions.scroll(ref, snapshotId, down)
    override suspend fun idleScroll(fraction: Double): Boolean = actions.idleScroll(fraction)
    override suspend fun back(): ActionResult = keyed { actions.back() }
    override suspend fun pressKey(keyCode: Int): ActionResult = keyed { actions.pressKey(keyCode) }


    /** Typing / paste / clear, see [TextInput]. */
    internal val textInput = TextInput(this)

    override suspend fun typeText(ref: String?, snapshotId: String?, text: String): ActionResult = keyed { textInput.typeText(ref, snapshotId, text) }

    override suspend fun clearText(ref: String?, snapshotId: String?): ActionResult = keyed { textInput.clearText(ref, snapshotId) }

    override suspend fun typeAt(x: Int, y: Int, text: String): ActionResult = keyed { textInput.typeAt(x, y, text) }

    override suspend fun clearAt(x: Int, y: Int): ActionResult = keyed { textInput.clearAt(x, y) }

    // ---------- Keys ----------
    // All keys are injected through the built-in helper (back, delete, Ctrl+A/V, keyboard typing). On some systems, when the debugging security switch in developer options is off,
    // the helper has no injection permission and every key is rejected by the system (#1107). The entry points below ask the helper for the reason when a key was not delivered, record it if rejected,
    // and when the action ends, [keyed] rewrites the result into the kind that states the reason and the fix (see [KeyInjectDenied]).

    /** A key in this action was rejected by the system for missing permission. */
    @Volatile internal var keyDenied = false

    internal fun injectKey(keyCode: Int): Boolean =
        runCatching { shell.injectKey(displayId, keyCode) }.getOrDefault(false).also { if (!it) noteKeyFailure() }

    internal fun injectCtrlKey(keyCode: Int): Int =
        runCatching { shell.injectCtrlKey(displayId, keyCode) }.getOrDefault(AsciiTextKeys.UNCONFIRMED)
            .also { if (it != AsciiTextKeys.DISPATCHED) noteKeyFailure() }

    /** Called when a key was not delivered: if the helper says the system rejected it for missing permission, record that. */
    internal fun noteKeyFailure() {
        if (runCatching { shell.keyInjectState() }.getOrNull() == KeyInjection.DENIED) keyDenied = true
    }

    private suspend fun keyed(action: suspend () -> ActionResult): ActionResult {
        keyDenied = false
        val r = action()
        return if (keyDenied) KeyInjectDenied.annotate(r, tr(ShellGrantHints.hintFor())) else r
    }

    fun keyboardUp(): Boolean = textInput.keyboardUp()


    /** SMS login, see [SmsLogin]. */
    internal val smsLogin = SmsLogin(this)

    suspend fun prepareSmsLogin(p: com.wangzan101.mika.core.cap.phone.sms.SmsLoginProfile, authorize: (() -> Boolean) -> Boolean): Boolean = smsLogin.prepareSmsLogin(p, authorize)
    suspend fun submitSmsLogin(p: com.wangzan101.mika.core.cap.phone.sms.SmsLoginProfile, code: CharArray, authorize: (() -> Boolean) -> Boolean): Boolean = smsLogin.submitSmsLogin(p, code, authorize)
    suspend fun smsLoginOutcome(p: com.wangzan101.mika.core.cap.phone.sms.SmsLoginProfile, code: CharArray): com.wangzan101.mika.core.cap.phone.sms.SmsLoginOutcome = smsLogin.smsLoginOutcome(p, code)
    suspend fun fillSmsLoginCode(p: com.wangzan101.mika.core.cap.phone.sms.SmsLoginProfile, code: CharArray, authorize: (() -> Boolean) -> Boolean): Boolean = smsLogin.fillSmsLoginCode(p, code, authorize)
    suspend fun requestSmsLoginCode(p: com.wangzan101.mika.core.cap.phone.sms.SmsLoginProfile, authorize: (() -> Boolean) -> Boolean): Boolean = smsLogin.requestSmsLoginCode(p, authorize)


    /**
     * Launch onto the virtual display; with [cold], kill the process first to return to the app's initial page. When the user is using this app on the main screen, neither launch nor kill it;
     * wait a bit and retry, and if it still fails, leave it to the Agent to pause or ask the user to take over. The virtual display is created here the first time it is needed.
     */
    // ---------- Open / share / links ----------

    /** Open app / share / links, see [AppOpening]. */
    internal val opening = AppOpening(this)

    override suspend fun openApp(packageName: String, cold: Boolean): ActionResult = opening.openApp(packageName, cold)
    private val handoff = UserAppHandoff(this)
    override suspend fun takeUserApp(): ActionResult = handoff.adopt()
    override suspend fun presentToUser(): ActionResult = handoff.present()
    override suspend fun openAppCopy(packageName: String, userId: Int, cold: Boolean): ActionResult = opening.openAppCopy(packageName, userId, cold)
    override suspend fun awaitAppFree(packageName: String, userId: Int?, timeoutMs: Long): AppWait = opening.awaitAppFree(packageName, userId, timeoutMs)
    override suspend fun shareText(packageName: String, text: String): ActionResult = opening.shareText(packageName, text)
    override suspend fun shareAudio(packageName: String, path: String, text: String?): ActionResult = opening.shareAudio(packageName, path, text)
    override val canShareAudio: Boolean get() = opening.canShareAudio
    override suspend fun shareImage(packageName: String, path: String, text: String?): ActionResult = opening.shareImage(packageName, path, text)
    override val canShareImage: Boolean get() = opening.canShareImage
    override suspend fun shareVideo(packageName: String, path: String, text: String?): ActionResult = opening.shareVideo(packageName, path, text)
    override val canShareVideo: Boolean get() = opening.canShareVideo
    suspend fun openOwnPage(intent: Intent): ActionResult = opening.openOwnPage(intent)

    /** Sub-object for opening links / system actions, see [LinkAndSystemActions]. */
    internal val links = LinkAndSystemActions(this)

    override suspend fun openLink(action: String?, uri: String?, packageName: String?): ActionResult = links.openLink(action, uri, packageName)

    /**
     * After a task is moved back to this display, wait until its window appears in the accessibility window list before letting the Agent read the screen;
     * otherwise the observe right after may read a blank screen. Returns even if it never appears; the Agent then reads the screen and judges for itself.
     */
    suspend fun awaitContent(): Boolean = withContext(Dispatchers.IO) {
        if (!hasDisplay) return@withContext false
        val deadline = SystemClock.uptimeMillis() + LAUNCH_WAIT_MS
        while (ScreenReader.topPackage(windows()) == null && SystemClock.uptimeMillis() < deadline) delay(POLL_MS)
        waitStable(SETTLE_CAP_MS)
        ScreenReader.topPackage(windows()) != null
    }

    override suspend fun listApps(): List<Pair<String, String>> = withContext(Dispatchers.IO) { launchableApps(a11y.packageManager, a11y.packageName) }

    override suspend fun systemAction(action: SystemAction): SystemActionResult = links.systemAction(action)

    override suspend fun bulkCalendarInsert(events: List<SystemAction.AddCalendarEvent>): SystemActionResult =
        withContext(Dispatchers.IO) { CalendarBulkWriter.insert(a11y, events) }

    // ---------- Wheel ----------

    override suspend fun setWheel(ref: String, snapshotId: String, value: String): WheelOutcome = withContext(Dispatchers.IO) {
        if (!hasDisplay) return@withContext WheelOutcome(false, null, null, 0, "none", error = "no_app_open")
        val (node, _) = resolve(ref, snapshotId) ?: return@withContext WheelOutcome(false, null, null, 0, "none", error = "ref_expired")
        val driver = WheelDriver(
            screenWidth, screenHeight,
            quiet = { q, cap -> withEventClock { it.awaitQuiet(q, cap) } },
            // Slow drag: when paced, decelerate to a stop at the end and release without flinging, to avoid overshooting; if a slow drag doesn't move it, switch to a quick swipe
            drag = { points, slow -> drag(points, if (slow) WHEEL_DRAG_MS else WHEEL_SWIPE_MS, bow = false) },
            ocr = { readVisibleText() },
            imeShown = { textInput.imeBox() != null },
            back = { injectKey(KeyEvent.KEYCODE_BACK) },
        )
        driver.set(node, value)
    }

    // ---------- Open with which app ----------

    /** Package of the topmost readable window (of any type: some system choosers are app windows, some are system windows). */
    internal fun topWindowPackage(): String? =
        ScreenReader.contentWindows(windows()).firstNotNullOfOrNull { it.root?.packageName?.toString() }

    /**
     * After opening [packageName], the system is asking which app to open with: the top changed to a window of another system package ([before] is the top before opening), and the options in the window mention this app's name.
     * null otherwise. Only system packages count: another app's window mentioning the name does not.
     */
    internal fun chooserOf(packageName: String, before: String?): LaunchChoice? {
        val w = ScreenReader.contentWindows(windows()).firstOrNull { it.root != null } ?: return null
        val pkg = w.root?.packageName?.toString() ?: return null
        if (pkg == packageName || pkg == before || !isSystemPackage(pkg)) return null
        val label = appLabel(packageName) ?: return null
        val elements = ScreenReader.read(listOf(w), screenWidth, screenHeight).entries.map { it.element }
        val options = LaunchChooser.options(label, elements, profiles?.get(packageName).orEmpty()) ?: return null
        return LaunchChoice(pkg, options)
    }

    /** The topmost readable window changed to a system package's (not [packageName], and not [before] from before the launch): that package; null otherwise. */
    internal fun systemPickerOf(packageName: String, before: String?): String? {
        val pkg = topWindowPackage() ?: return null
        return pkg.takeIf { it != packageName && it != before && isSystemPackage(it) }
    }

    internal val systemPackages = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    /** Packages that ship with the system; for packages Mika can't see itself (package visibility since Android 11), ask the built-in helper. */
    internal fun isSystemPackage(pkg: String): Boolean = pkg in systemPickers || systemPackages.getOrPut(pkg) {
        val flags = runCatching { a11y.packageManager.getApplicationInfo(pkg, 0).flags }.getOrNull()
        if (flags != null) flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
        else runCatching { shell.isSystemPackage(pkg) }.getOrDefault(false)
    }

    internal fun appLabel(pkg: String): String? = runCatching {
        val pm = a11y.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrNull()?.takeIf { it.isNotBlank() }

    /** Apps also installed in other users (package name → names of those users); asks the built-in helper the first time, then uses this. Not recorded when the query fails; asks again next time. */
    @Volatile internal var profiles: Map<String, List<String>>? = null

    override suspend fun otherProfiles(): Map<String, List<String>> = withContext(Dispatchers.IO) {
        profiles ?: readProfiles()?.also { profiles = it }.orEmpty()
    }

    internal fun readProfiles(): Map<String, List<String>>? {
        val me = myUser
        val users = AppProfiles.parseUsers(runCatching { shell.listUsers() }.getOrNull() ?: return null).filter { it.id != me && it.running }
        return AppProfiles.alsoIn(users.associateWith { u ->
            AppProfiles.parsePackages(runCatching { shell.listPackages(u.id) }.getOrNull() ?: return null)
        })
    }

    /** Other copies of apps that can be opened (rules in [AppCopies]; the built-in helper decides which users are usable); queried fresh each time, empty when the query fails. */
    override suspend fun appCopies(): List<AppCopy> = withContext(Dispatchers.IO) {
        runCatching { AppCopyReader.read(shell, listApps()) }.getOrNull().orEmpty()
            .also { copies -> copiedPackages = copiedPackages + copies.map { it.packageName } }
    }

    /** Packages for which another copy has been listed: only those are checked for whether it switched to the other copy ([switchedTo]). */
    @Volatile internal var copiedPackages: Set<String> = emptySet()

    /** The user the task belongs to; -1 when the task doesn't exist or the query fails. */
    internal fun userOf(task: Int): Int = if (task < 0) -1 else runCatching { shell.userOfTask(task) }.getOrDefault(-1)

    // ---------- Verification ----------

    /**
     * Run the action, wait for the UI to settle and compare fingerprints before and after; then check whether the foreground was switched away. Watch the main screen before and after: if the action opened an app on the user's main screen, move it back,
     * and report opened in the result (see [takeSpill]). If the previous action opened something on the main screen only after a while, do not perform this action; first report that the screen changed.
     */
    internal suspend fun verified(
        relocatedTo: String? = null,
        fallback: (suspend (EventClock) -> Boolean)? = null,
        retryWhenUnchanged: Boolean = true,
        /** Where this tap lands on the screen (pixels); when given, after the coarse grid judges "unchanged", also compare a small patch of the frame around it (see [spotSettled]). */
        spot: Pair<Int, Int>? = null,
        action: suspend () -> Boolean,
    ): ActionResult {
        spill.lateSpill()?.let { return ActionResult.Failed("opened_elsewhere", spill.hintLateSpill(it.opened)) }
        val beforeTree = treeHash()
        val beforeFrame = frameSignature()
        val beforeSpot = spot?.let { (x, y) -> spotSignature(x, y) }
        // Only actions that may retry the tap need to remember the foreground package and IME bounds before the action; other actions don't read the windows twice for nothing
        val backup = fallback?.takeIf { retryWhenUnchanged }
        val beforePkg = backup?.let { ScreenReader.topPackage(windows()) }
        val beforeIme = if (backup != null) textInput.imeBounds() else null
        val w = spill.armSpillWatch()
        val changed = withEventClock { clock ->
            clock.mark()
            if (StepTimer.measure(StepTimer.Part.Gesture) { action() }) {
                val retry: (suspend () -> Boolean)? = if (backup != null) {
                    {
                        if (!handedOver() && ScreenReader.topPackage(windows()) == beforePkg && textInput.imeBounds() == beforeIme) {
                            backup(clock)
                        } else false
                    }
                } else null
                awaitChange(clock, beforeTree, beforeFrame, retry)
            } else if (fallback != null) {
                if (fallback(clock)) awaitChange(clock, beforeTree, beforeFrame) else null
            } else {
                null
            }
        } ?: return ActionResult.Failed("action_failed")
        // Small changes the coarse grid can't see (checking a checkbox): if the area around the tap changed and stays that way a moment later, it also counts as changed
        val settled = if (!changed && spot != null && beforeSpot != null) spotSettled(beforeSpot, spot) else false
        // If another app was opened from a task that was moved back, count it in too
        val profile = spill.adoptFromAdopted(w)
        val spilled = spill.takeSpill(w)
        return ok(changed = changed || settled || spilled?.opened?.pulledBack == true, relocatedTo = relocatedTo, spill = spilled, inProfile = profile)
    }

    // ---------- Opened on the user's main screen ----------

    /**
     * The one time the system asks on the user's main screen which app to open with and waits for the user to choose: [taskId] the task of the asking window, [packageName] its package, [app] which app it asks about,
     * [topBefore] the top task on the main screen before it appeared, [agentTop] the top task on Mika's display at that time, [since] when it appeared.
     * The chooser is never moved: once moved it has to rebuild for the new display, and some close themselves while rebuilding; Mika also does not reopen it on behalf of another app (the opener has to be the original app).
     */
    class UserPick(val taskId: Int, val packageName: String, val app: String?, val topBefore: Int, val agentTop: Int, val since: Long)

    /** After the user chooses: the chosen app needs the user to handle it in person ([NeedsUser], stays on the main screen); the rest are already handled (results reported at the next screen read or action). */
    sealed interface PickResult {
        data object Settled : PickResult
        class NeedsUser(val taskId: Int, val packageName: String, val app: String?, val userId: Int) : PickResult
    }

    /** Sub-object for "an app opened on the user's main screen": move back / wait for the user to choose, see [ScreenSpill]. */
    internal val spill = ScreenSpill(this)

    /** Waiting for the user to choose on the main screen; the task pauses on it, and the capsule asks the user to make a choice. */
    val userPick: StateFlow<UserPick?> get() = spill.userPick

    /**
     * Called by the task before the next action that changes the screen: wait until the user has chosen on the main screen (watching the main screen until then). After the choice, normal pages opened on the main screen are moved back to Mika's display
     * (only moved; the opener is still the original app); ones that need the user to handle them in person (password entry, unreadable windows, like payment or fingerprint) stay on the main screen and return [PickResult.NeedsUser];
     * ones that opened on Mika's display are counted in; if the user dismissed the question, say so plainly. null when not waiting.
     */
    suspend fun awaitUserPick(): PickResult? = spill.awaitUserPick()

    /** The user finished handling ([PickResult.NeedsUser]) and tapped continue: if it is still on the main screen, move it back to Mika's display and carry on; if it has been closed, say so plainly. */
    suspend fun afterUserStep(r: PickResult.NeedsUser) = spill.afterUserStep(r)

    /** Wait for the UI to settle, then compare fingerprints (rules in [ChangeWait]); return true as soon as a change is confirmed. */
    internal suspend fun awaitChange(
        clock: EventClock,
        beforeTree: Long,
        beforeFrame: IntArray?,
        fallback: (suspend () -> Boolean)? = null,
    ): Boolean = StepTimer.settle {
        ChangeWait.awaitStableChange(
            now = SystemClock::uptimeMillis,
            sleep = { delay(it) },
            frame = ::frameSignature,
            quietForMs = clock::quietForMs,
            treeChanged = { treeHash() != beforeTree },
            beforeFrame = beforeFrame,
            fallback = fallback,
        )
    }

    /** When the foreground is neither the target app nor a system page or system chooser it launched, return the current foreground package name and whether the target app opened it. */
    internal fun switchedTo(): AppSwitch.Switch? {
        val target = _target.value
        return AppSwitch.switchedTo(
            targetPackage,
            ScreenReader.topPackage(windows()),
            // Tasks moved back from the user's main screen (and apps opened from within them) were also opened along the target app's path
            sameTask = {
                val top = runCatching { shell.topTaskId(displayId) }.getOrDefault(-1)
                top >= 0 && (target != null && target.taskId == top || top in spill.adopted)
            },
            partOfTask = chooserPackage?.let { systemPickers + it } ?: systemPickers,
            settingsPage = { it == settingsPackage },
            // The same app installed twice: if the top changed to the copy in the other user (not the target task, and not one moved back), that also counts as switched away
            // Only query the task when the target is the other copy, or this app has had another copy listed (apps installed once are not queried twice more on every action)
            otherCopy = {
                target != null && target.userId >= 0 && (target.userId != myUser || target.packageName in copiedPackages) && run {
                    val top = runCatching { shell.topTaskId(displayId) }.getOrDefault(-1)
                    top >= 0 && top != target.taskId && top !in spill.adopted && userOf(top).let { it >= 0 && it != target.userId }
                }
            },
        )
    }

    /**
     * The target app was not yet in the foreground when opened (the system first asked which app to open with, or the launch was slow), and later it reached the top: record its task ID,
     * so that the task service can mute it and watch whether it gets moved away.
     */
    internal suspend fun adoptTargetTask(): String? {
        val t = _target.value ?: return null
        if (t.taskId >= 0 || foregroundTaskPackage() != t.packageName) return null
        val task = runCatching { shell.topTaskId(displayId) }.getOrDefault(-1)
        if (task < 0) return null
        val user = userOf(task)
        _target.value = TargetApp(t.packageName, task, user)
        // The system asked which app to open with (installed twice): report which copy was opened
        return spill.inProfileOf(t.packageName, user)
    }

    /** Action result carrying "whether it was switched away"; [spill] is the app this action opened on the user's main screen, [inProfile] see [ActionResult.Ok.inProfile]. */
    internal suspend fun ok(
        changed: Boolean? = null, relocatedTo: String? = null, verification: Verification? = null,
        hint: String? = null, secret: Boolean = false, spill: ScreenSpill.Spill? = null, inProfile: String? = null,
    ): ActionResult.Ok {
        val adopted = adoptTargetTask()
        val shown = shownCopy()
        val profile = adopted ?: inProfile ?: shown?.first
        val sw = switchedTo()
        return ActionResult.Ok(
            changed = changed, appSwitched = sw?.packageName, switchedByTarget = sw?.byTarget == true,
            relocated = relocatedTo != null, relocatedTo = relocatedTo, verification = verification, hint = hint, secret = secret,
            chooser = spill?.chooser, opened = spill?.opened, inProfile = profile,
            profileUser = shown?.second, requestedUser = requestedUser.takeIf { shown != null },
        )
    }

    /** The user copy requested when opening an app (the other copy); null when the original copy was requested, or this is not an app launch. */
    @Volatile internal var requestedUser: Int? = null

    /**
     * When the target app is installed twice (another copy was listed, the other copy was requested, or the other copy is what was opened), which copy is on Mika's display right now: (inProfile, owning user).
     * null when installed only once, when it is not on top or cannot be read; apps installed only once are not queried further.
     */
    internal fun shownCopy(): Pair<String, Int>? {
        val t = _target.value ?: return null
        if (requestedUser == null && t.packageName !in copiedPackages && (t.userId < 0 || t.userId == myUser)) return null
        if (foregroundTaskPackage() != t.packageName) return null
        val user = userOf(runCatching { shell.topTaskId(displayId) }.getOrDefault(-1)).takeIf { it >= 0 } ?: return null
        return (if (user == myUser) OpenedElsewhere.MAIN_PROFILE else OpenedElsewhere.OTHER_PROFILE) to user
    }

    // ---------- Input fields ----------
    // Ref resolution and finding input fields are in FieldResolver.kt; writing text into a field in ClipboardInput.kt; taps, gestures and touch injection in TouchInjector.kt

    internal sealed interface Field {
        /** [tapped]: the given element is not itself an input field; the real input field appeared (or got focus) only after tapping it. */
        class Found(val node: AccessibilityNodeInfo, val tapped: Boolean = false, val relocatedTo: String? = null) : Field
        class Missing(val reason: String) : Field
    }

    /** Features used to recognize "the same input field": type, resource ID, position and size. */
    internal data class FieldShape(
        val pkg: String?, val windowId: Int, val cls: String?, val rid: String?, val rect: Rect,
    ) {
        companion object {
            fun of(n: AccessibilityNodeInfo) =
                FieldShape(n.packageName?.toString(), n.windowId, n.className?.toString(), n.viewIdResourceName,
                    Rect().also(n::getBoundsInScreen))
        }
    }

    /** The first of [node] itself or its ancestors up to [MAX_ANCESTORS] levels that satisfies [test]. */
    internal fun ancestorOrSelf(node: AccessibilityNodeInfo, test: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? =
        node.selfAndAncestors(MAX_ANCESTORS).firstOrNull(test)

    /** The first of [node] itself or the nodes below it (breadth-first, at most [MAX_DESCENDANTS]) that satisfies [test]. */
    internal fun descendant(node: AccessibilityNodeInfo, test: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? =
        node.breadthFirst(MAX_DESCENDANTS).firstOrNull(test)

    // ---------- Frame ----------

    /** Coarse brightness grid of the preview frame; null when there is no frame. */
    internal fun frameSignature(): IntArray? {
        val bmp = display.current?.frames?.value ?: return null
        return runCatching { FrameMath.lumaGrid(bmp.width, bmp.height, bmp::getPixel) }.getOrNull()
    }

    /** The small patch of the frame around (x, y) on the screen (the preview frame is smaller than the screen, so the position is scaled); null when there is no frame. */
    private fun spotSignature(x: Int, y: Int): IntArray? {
        val bmp = display.current?.frames?.value ?: return null
        return runCatching { FrameMath.spot(bmp.width, bmp.height, bmp::getPixel, x * bmp.width / screenWidth, y * bmp.height / screenHeight) }.getOrNull()
    }

    /** Two samples [SPOT_SETTLE_MS] apart after the action both differ from before the action and match each other: the change has stuck; on-and-off flicker like a blinking cursor does not count. */
    private suspend fun spotSettled(before: IntArray, at: Pair<Int, Int>): Boolean {
        val first = spotSignature(at.first, at.second) ?: return false
        if (!FrameMath.spotDiffers(before, first)) return false
        delay(SPOT_SETTLE_MS)
        val second = spotSignature(at.first, at.second) ?: return false
        return FrameMath.spotSettled(before, first, second)
    }

    /** Whether the frame is all black; both secure windows and a failed virtual display composition can produce such frames, so the cause cannot be judged from it alone. */
    internal fun frameBlack(): Boolean? {
        val bmp = display.current?.frames?.value ?: return null
        return runCatching { FrameMath.isBlack(bmp.width, bmp.height, bmp::getPixel) }.getOrNull()
    }

    // ---------- Event clock ----------

    /** Records the time of the most recent UI event on this display. */
    internal class EventClock {
        internal val last = AtomicLong(SystemClock.uptimeMillis())
        fun mark() = last.set(SystemClock.uptimeMillis())
        fun quietForMs() = SystemClock.uptimeMillis() - last.get()

        /** Wait until there has been no UI event for [quietMs] in a row; returns true if that happens within [capMs]. */
        suspend fun awaitQuiet(quietMs: Long, capMs: Long): Boolean = StepTimer.settle { quiet(quietMs, capMs) }

        private suspend fun quiet(quietMs: Long, capMs: Long): Boolean {
            val deadline = SystemClock.uptimeMillis() + capMs.coerceAtLeast(0)
            while (true) {
                val now = SystemClock.uptimeMillis()
                val quietFor = now - last.get()
                if (quietFor >= quietMs) return true
                if (now >= deadline) return false
                delay(min(quietMs - quietFor, deadline - now).coerceIn(10, 100))
            }
        }
    }

    /** Run [block] while subscribed to this display's accessibility events; the subscription is set up before block, so the first events caused by the action are not missed. */
    internal suspend fun <T> withEventClock(block: suspend (EventClock) -> T): T = coroutineScope {
        val clock = EventClock()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            a11y.eventsFor(displayId).collect { if (it.eventType and IGNORED_EVENTS == 0) clock.mark() }
        }
        try {
            block(clock)
        } finally {
            job.cancel()
        }
    }

    internal companion object {
        const val TAG = "MikaScreen"
        /** How long after an action starts a task appearing on the main screen counts as opened by that action. */
        const val SPILL_WINDOW_MS = 6_000L
        /** How long after the user taps on the main screen an app appearing on Mika's display counts as opened by the user. */
        const val USER_OPEN_WINDOW_MS = 3_000L
        /**
         * A window counts as a full-screen page only if both its width and height are at least this share of the main screen; smaller ones are dialogs, bottom sheets and the like.
         * Kept generous: the status bar, navigation bar and display cutouts make a full-screen app's window somewhat smaller than the screen too, and in landscape the navigation bar is on the side.
         */
        const val FULL_SCREEN_SHARE = 0.8f
        /** A window that just appeared may still be in its opening animation: wait this long and look again, to confirm it stays not full-screen. */
        const val POPUP_SETTLE_MS = 300L
        const val MAX_USER_TAPS = 32
        /** After the user picks in the chooser on the main screen, the maximum wait for the chosen app to come up; how often to check while waiting for the user to pick. */
        const val PICK_WAIT_MS = 3_000L
        const val PICK_POLL_MS = 300L
        /** How long before the chooser closes something appearing still counts as the chosen app (whether the chooser has closed is checked at intervals). */
        const val PICK_SLACK_MS = 1_000L
        /** After the chosen app comes up, wait at most this long to read its window and see whether the user has to handle it in person. */
        const val PICK_READ_MS = 2_000L
        val NO_APP_OPEN = ActionResult.Failed("no_app_open")
        const val NO_FOCUS = "no_focus"
        const val EDITOR_NOT_VISIBLE = "editor_not_visible"
        const val PER_USER_RANGE = 100_000
        /** The user Mika runs in: the original copy of an app is here. */
        val myUser: Int get() = AppCopyReader.myUser
        const val COPY_NOT_FOUND = "copy_not_found"
        const val COPY_NOT_OPENED = "copy_not_opened"
        const val PASTE_UNAVAILABLE = "paste_unavailable"
        const val INPUT_NOT_SENT = "input_not_sent"
        const val HINT_PASTE_BLOCKED = "The clipboard could not be used safely right now. " +
            "Call hand_to_user so the user can type in this field."
        val IN_USE_BY_OTHER = ActionResult.Failed(APP_IN_USE_BY_OTHER_TASK)

        const val QUIET_MS = 500L

        /** Interval between the two samples when judging a small change at the tap spot: half a cursor blink cycle is about 500 ms, so the two samples mostly fall on opposite phases. */
        const val SPOT_SETTLE_MS = 450L

        /** The scrollable content gently scrolled during dwell takes up at least this much of the screen. */
        const val IDLE_MIN_AREA = 0.5

        /** A gentle scroll during dwell moves at least this many pixels (any less cannot be seen). */
        const val IDLE_MIN_PX = 8

        /** Duration of a gentle scroll during dwell: slow enough to act as a slow drag, settling before lifting the finger. */
        const val IDLE_SCROLL_MS = 900L
        const val CHECK_CAP_MS = 1_500L
        const val SECOND_LOOK_QUIET_MS = 300L
        const val SECOND_LOOK_CAP_MS = 800L
        const val SETTLE_CAP_MS = 2_000L
        const val READBACK_QUIET_MS = 200L
        const val READBACK_CAP_MS = 800L
        const val LAUNCH_WAIT_MS = 5_000L
        const val IN_USE_RETRY_MS = 3_000L
        const val IN_USE_POLL_MS = 500L
        const val POLL_MS = 100L
        /** After setting an alarm, wait for the system's next alarm to change, at most this long, checking this often. */
        const val ALARM_WAIT_MS = 3_000L
        const val ALARM_POLL_MS = 150L
        const val SYSTEM_ACTION_REQUEST = 0x5A
        /** Duration of a wheel drag: no shorter than the slow drag duration in the pacing, so it has stopped by the time of release. */
        const val WHEEL_DRAG_MS = 1_000L
        /** Duration of the quick swipe when a slow drag does not move it (like a human flicking the wheel). */
        const val WHEEL_SWIPE_MS = 400L
        const val TYPE_ATTEMPTS = 2
        const val WEB_VIEW = "android.webkit.WebView"
        const val PASTE_WAIT_MS = 1_500L
        const val PASTE_MENU_MIN_HOLD_MS = 800L
        const val PASTE_MENU_WAIT_MS = 3_000L
        const val HINT_PASTE_UNAVAILABLE = "This field only receives real input (it needs a paste), but the clipboard could not be used safely, " +
            "so the text may only be displayed and the app may not have received it. Check that the app reacted (e.g. its save button became enabled) " +
            "before relying on it; if it did not, call hand_to_user so the user can type it."
        const val HINT_TAPPED_TO_FOCUS = "The element you gave is not a text field itself, so it was tapped first and the text went into the field that got focus after the tap (often a separate search page). Check which field holds your text before submitting."
        const val HINT_FIELD_REPLACED = "Tapping the field opened a new input in its place (often a separate search page), so the text went into the field that holds focus now. Check which field holds your text before submitting."
        const val HINT_FOCUS_UNCONFIRMED = "The field did not confirm input focus after both focus and tap, so the text was written directly. Trust the readback verification, not the focus state."
        const val FOCUS_WAIT_MS = 2_000L
        const val SAME_FIELD_SIZE = 0.03
        val SEARCH_WORDS = listOf("搜索", "搜一搜", "查找", "search", "검색")
        const val HINT_READBACK_FROZEN = "The field keeps reporting the same text, so what was typed could not be read back; " +
            "but new text containing it appeared on the screen after typing (e.g. suggestions), so the app seems to have received it. Observe to check before submitting."
        const val HINT_SHARE_PICKER = "The system is asking which of the app's share screens to use (the screen lists them). " +
            "Tap the one the task needs (for a message, the one that sends to a contact or chat); do not share again."
        const val HINT_COLD_IGNORED = "coldIgnored: app has a task outside Mika's screen, so it was not restarted (that would wipe the user's state there). It was opened as-is; navigate back to its start screen yourself if needed."
        const val MAX_ANCESTORS = 8
        const val MAX_DESCENDANTS = 500

        // Hover, touch exploration, gesture detection and accessibility focus are not changes in UI content
        const val IGNORED_EVENTS = AccessibilityEvent.TYPE_VIEW_HOVER_ENTER or AccessibilityEvent.TYPE_VIEW_HOVER_EXIT or
            AccessibilityEvent.TYPE_TOUCH_EXPLORATION_GESTURE_START or AccessibilityEvent.TYPE_TOUCH_EXPLORATION_GESTURE_END or
            AccessibilityEvent.TYPE_GESTURE_DETECTION_START or AccessibilityEvent.TYPE_GESTURE_DETECTION_END or
            AccessibilityEvent.TYPE_TOUCH_INTERACTION_START or AccessibilityEvent.TYPE_TOUCH_INTERACTION_END or
            AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED or AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED
    }
}

/** Apps that can be opened from the home screen (package name, display name), excluding Mika itself; uses only the package manager, not the built-in helper or accessibility. */
fun launchableApps(pm: android.content.pm.PackageManager, ownPackage: String): List<Pair<String, String>> {
    val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return pm.queryIntentActivities(launcher, 0)
        .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
        .filter { it.first != ownPackage }
        .distinctBy { it.first }
        .sortedBy { it.second }
}
