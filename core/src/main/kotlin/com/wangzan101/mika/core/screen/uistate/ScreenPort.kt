// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.uistate

import com.wangzan101.mika.core.screen.visual.FrameGrid
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

const val DOUBLE_TAP_UNSUPPORTED = "double_tap_unsupported"

const val LONG_PRESS_UNSUPPORTED = "long_press_unsupported"

/** The gap between the two taps: short enough to be recognized as a double tap (Android's double-tap timeout is 300 milliseconds). */
const val DOUBLE_TAP_GAP_MS = 120L

/** Default duration of a swipe gesture. */
const val DEFAULT_SWIPE_MS = 400L

/** The inverse of the tap conversion: n = round(p*999/(size-1)), clamped to 0–999. */
fun normalize(p: Int, size: Int): Int {
    if (size <= 1) return 0
    return min(999, max(0, (p * 999.0 / (size - 1)).roundToInt()))
}

/**
 * One element on the screen. ref looks like "@e3"; center is in pixels (used inside the port, converted to 0–999 before going to the model); bounds is [l,t,r,b], already normalized to 0–999.
 * [hint]: the input field shows a hint/preset word (name is that text), not content already entered.
 * [focused]: has input focus (Enter and Space act on it).
 * [secret]: a password field.
 * [placeholder]: the input field's own hint text (still there after typing, unrelated to the [name] shown right now); null if none.
 * [searchField]: the control is a search box by its own semantics (on the web type=search, role=searchbox, or an Enter key labeled as search; on Android a search box widget).
 * [states]: states currently true for the control (names from [UiStates]: selected, checked, expanded, pressed, disabled); when judging action effects, flipping a switch is visible from these.
 * [href]: the target of a web link (only the path, starting with /, when it has the same origin as the current page); null on the phone and for non-links.
 */
data class UiElement(
    val ref: String,
    val role: String,
    val name: String,
    val centerX: Int,
    val centerY: Int,
    val bounds: List<Int>,
    val resourceId: String?,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val hint: Boolean = false,
    val focused: Boolean = false,
    /** Shortcut keys the web page declares for this control (aria-keyshortcuts, accesskey turned into Alt+key), written the same way as web_interact's key. */
    val keyShortcuts: List<String> = emptyList(),
    val secret: Boolean = false,
    val placeholder: String? = null,
    val searchField: Boolean = false,
    val states: Set<String> = emptySet(),
    val href: String? = null,
    /** Long-press only (list rows whose menu only appears when held): can be a long-press target, and tapping it often does nothing, so it does not count as [clickable]. */
    val longClickable: Boolean = false,
) {
    /** A node with no name that cannot be interacted with carries no information for the model. */
    val meaningful: Boolean get() = name.isNotBlank() || clickable || editable || scrollable
}

/** Names of control states, shared by phone and web. */
object UiStates {
    const val CHECKED = "checked"
    const val SELECTED = "selected"
    const val EXPANDED = "expanded"
    const val PRESSED = "pressed"
    const val DISABLED = "disabled"
    val ALL = setOf(CHECKED, SELECTED, EXPANDED, PRESSED, DISABLED)
}

/**
 * [changedDuringRead]: the UI differed before and after reading this list (the page is moving by itself), so the list may not match the screen.
 * [protected]: there is clear evidence that the current page is protected by the system's screenshot protection and the frame cannot be seen.
 * [captureError]: the frame cannot be used as the current content, but there is no evidence to assert screenshot protection; the value is a generic error code.
 * The accessibility elements that were read can still be used; black or stale frames must not be given to the vision model.
 * [hasWindow]: there is an app window on the screen (whether or not its root node can be read); only when it is false and there are no elements is the screen truly empty.
 * [web]: page info when reading a web page; empty when reading the phone screen.
 * [unreadableApp]: when the window content cannot be read (secure window, splash screen, shown elsewhere) but the port knows the foreground app from the focused window or the top task,
 * its package name; null when readable or unknown. When it is set, "no elements" does not mean "no app opened".
 */
data class ScreenSnapshot(
    val snapshotId: String,
    val packageName: String?,
    val elements: List<UiElement>,
    val width: Int,
    val height: Int,
    val changedDuringRead: Boolean = false,
    val protected: Boolean = false,
    val hasWindow: Boolean = true,
    val web: WebInfo? = null,
    val unreadableApp: String? = null,
    /** The full visible hierarchy of the phone's accessibility windows; web and test ports may leave it out. */
    val windows: List<UiWindowTree> = emptyList(),
    /** The app that opened on the user's main screen only after the previous action and was just moved back before this screen was read (see [OpenedElsewhere]); null if none. */
    val opened: OpenedElsewhere? = null,
    /** The frame is unusable but this is not confirmed screenshot protection; see the [captureError] description above. */
    val captureError: String? = null,
)

/**
 * An action made an app open outside Mika's screen, on the user's main screen (the app was not opened from its own page on Mika's screen, so the system put it on the main screen).
 * [packageName] is that app (when the system asks which one to open, the package of the window asking), [app] is its display name.
 * [pulledBack]: already moved to Mika's screen and on top; when false it stayed untouched on the user's main screen (the app the user is using, or the system is asking the user).
 * [inProfile]: when this app is installed twice (app clone, work profile), which copy opened: [MAIN_PROFILE] the original one, [OTHER_PROFILE] the other one; null if only installed once or it cannot be told.
 * [picker]: what opened is the system window asking "Open with" (the same app installed twice, several apps can open it, and so on). It is never moved: it is left for the user to choose on their own screen,
 * and the task waits until they choose; [app] is the name of the app being asked about (when recognizable).
 * [closed]: the user dismissed that question and nothing was opened. [byUser]: the chosen app needs the user to handle it themselves; the user handled it on their own screen and tapped continue.
 * [needsUser]: what popped up on the main screen is a dialog the user must handle themselves (sign-in verification, account confirmation, payment confirmation and the like), left on the main screen for them to tap.
 */
data class OpenedElsewhere(
    val packageName: String, val app: String?, val pulledBack: Boolean, val inProfile: String? = null, val picker: Boolean = false,
    val closed: Boolean = false, val byUser: Boolean = false, val needsUser: Boolean = false,
) {
    /** Still on the user's main screen at this moment (the user is using it, or the system is asking the user). */
    val onUserScreen: Boolean get() = !pulledBack && !closed && !byUser

    fun toJson(): JsonObject = buildJsonObject {
        put("package", packageName)
        app?.let { put("app", it) }
        put("pulledBack", pulledBack)
        if (onUserScreen) put("onUserScreen", true)
        if (needsUser) put("needsUser", true)
        inProfile?.let { put("inProfile", it) }
        if (picker) put("picker", true)
        if (closed) put("closed", true)
        if (byUser) put("byUser", true)
    }

    companion object {
        const val MAIN_PROFILE = "main"
        const val OTHER_PROFILE = "other"
    }
}

/** A UI event received from the current task's virtual display; notification events may come from the whole device. */
data class ScreenEvent(val type: String, val packageName: String?, val text: String?)

/** Result of the targeted search for a splash "Skip" (see [ScreenPort.skipScan]): the package of the top app window and the few controls matched by text / control id; [width]/[height] are screen pixels. */
data class SkipScan(val packageName: String?, val nodes: List<SkipNode>, val width: Int, val height: Int)

/** One matched control: [bounds] in 0–999, [centerX]/[centerY] in pixels; [key] is passed back to [ScreenPort.clickSkip]. */
data class SkipNode(val key: Int, val text: String, val id: String?, val bounds: List<Int>, val centerX: Int, val centerY: Int)

/**
 * Remembers, per app, the control id of the splash "Skip" button that was tapped (the full `package:id/name`), so the next launch looks it up first and hits it at once.
 * Just a small table for the program; it does not go into app knowledge or prompts. The most recently hit ones come first.
 */
interface SplashMemory {
    fun ids(pkg: String): List<String>
    fun remember(pkg: String, id: String)

    object None : SplashMemory {
        override fun ids(pkg: String) = emptyList<String>()
        override fun remember(pkg: String, id: String) {}
    }
}

/** Text lines read by on-device OCR from the current screen image, with bounds in the same 0–999 coordinates as accessibility elements; [confidence] is the 0–1 confidence from recognition, null if none. */
data class VisibleTextLine(val text: String, val bounds: List<Int>, val confidence: Float? = null)

/** Result of a command run by the built-in helper as the Android shell user. */
data class SystemCommandResult(val exitCode: Int, val output: String)

/** Result of reading back the input field after typing; UNKNOWN when it cannot be read back (password field, node not readable). */
enum class Verification(val wire: String) { MATCH("match"), MISMATCH("mismatch"), UNKNOWN("unknown") }

sealed interface ActionResult {
    /**
     * The action was sent. The other fields are facts the port verified afterwards; null/false means not verified or not applicable:
     * [changed] whether the UI changed between before and after the action; [appSwitched] the current package when the foreground is no longer the target app;
     * [relocated] the ref had expired and the action ran after the original element was found again in the new UI by its features; [relocatedTo] is the current name of the element found;
     * [switchedByTarget] the new foreground was opened by the target app in its own task (such as sharing to another app), not an outside interruption; [verification] the input read-back result;
     * [hint] the port's additional note on this result (for example why it could not be verified), passed to the model as is;
     * [secret] the input target is a password field (the run record does not log the original text because of this);
     * [settled] on the web with DevTools, true when the network went idle and the page was quiet after the action, false when it had not settled by the limit, null otherwise;
     * [coveredBy] when the opened app is already on top but a window from another package covers it (permission dialog, account picker), that package;
     * [chooser] after opening the app, the system first asks "Open with" (the same app installed twice and so on); the app is not in the foreground until a choice is made;
     * [opened] this action made an app open on the user's main screen (see [OpenedElsewhere]);
     * [inProfile] when the app that just came to the foreground is installed twice, which copy opened (see [OpenedElsewhere.inProfile]): reported every time after the system has asked which one to open,
     * and whenever the target app has listed another copy or the other copy is the one wanted; [profileUser] is the user number that the copy on screen right now belongs to,
     * [requestedUser] is the user of the copy requested when opening (null when the original copy was requested).
     */
    data class Ok(
        val changed: Boolean? = null,
        val appSwitched: String? = null,
        val relocated: Boolean = false,
        val relocatedTo: String? = null,
        val switchedByTarget: Boolean = false,
        val verification: Verification? = null,
        val hint: String? = null,
        val secret: Boolean = false,
        val settled: Boolean? = null,
        val coveredBy: String? = null,
        val chooser: LaunchChoice? = null,
        val opened: OpenedElsewhere? = null,
        val inProfile: String? = null,
        val profileUser: Int? = null,
        val requestedUser: Int? = null,
    ) : ActionResult

    /** reason is "ref_expired" when the ref has expired. [hint] is the port's additional note (for example what is covering the target), appended as is after the error explanation. */
    data class Failed(val reason: String, val hint: String? = null) : ActionResult
}

/** When opening an app, the app is in use by another task (the same app can only be on one screen at a time). */
const val APP_IN_USE_BY_OTHER_TASK = "app_in_use_by_other_task"

/** Result of [ScreenPort.awaitAppFree]. */
enum class AppWait {
    /** Released; it can be opened now. */
    Free,
    /** Still held when the time limit ran out. */
    TimedOut,
    /** The task holding it is waiting for an app this task holds: waiting would get nobody anywhere, so no wait happened. */
    WouldDeadlock,
    /** This port does not compete with other tasks for apps; there is nothing to wait for. */
    Unsupported,
}

/** The only entry point for the agent to observe and operate the phone screen; implemented by the Android module. */
interface ScreenPort {
    val appAccess: com.wangzan101.mika.core.device.access.AppAccessPolicy get() = com.wangzan101.mika.core.device.access.AppAccessPolicy.ALLOW

    /** Only checks window ownership, without reading screen content. An empty screen is fine; a window with unknown ownership is refused. */
    suspend fun checkAppAccess() {}

    suspend fun snapshot(): ScreenSnapshot

    /** Reads a screen without registering refs (refs the model holds are not affected); used for the irreversibility judgment. */
    suspend fun peek(): ScreenSnapshot = snapshot()
    suspend fun screenshotPng(): ByteArray?
    /** Optional on-device text recognition; null means the current frame is not readable or the port has no OCR. */
    suspend fun readVisibleText(): List<VisibleTextLine>? = null
    suspend fun tapRef(ref: String, snapshotId: String): ActionResult
    suspend fun tapXY(x: Int, y: Int): ActionResult
    /** Double tap (the gap between the two taps is within the system's double-tap timeout); ports that do not support it report double_tap_unsupported. */
    suspend fun doubleTapRef(ref: String, snapshotId: String): ActionResult = ActionResult.Failed(DOUBLE_TAP_UNSUPPORTED)
    suspend fun doubleTapXY(x: Int, y: Int): ActionResult = ActionResult.Failed(DOUBLE_TAP_UNSUPPORTED)
    /**
     * Long press: hold on the target for [holdMs] milliseconds before lifting, for controls that only open a menu on long press.
     * Sends the control's own long-click action if it has one, otherwise holds in place at the control's center; ports that do not support it report long_press_unsupported.
     */
    suspend fun longPressRef(ref: String, snapshotId: String, holdMs: Long): ActionResult = ActionResult.Failed(LONG_PRESS_UNSUPPORTED)
    suspend fun longPressXY(x: Int, y: Int, holdMs: Long): ActionResult = ActionResult.Failed(LONG_PRESS_UNSUPPORTED)
    suspend fun typeText(ref: String?, snapshotId: String?, text: String): ActionResult
    suspend fun clearText(ref: String?, snapshotId: String?): ActionResult

    /**
     * Types into the input field at this point ([x], [y] in pixels): taps it first; if that brings up an input field holding focus, types as usual; when no input field is visible in the tree, pastes via the clipboard,
     * checking the on-screen text before and after typing; if nothing changed at all after pasting, point_not_typed (that point is most likely not an input field, or did not get focus).
     * By default it taps first, then types into the focused field, without checking that point separately.
     */
    suspend fun typeAt(x: Int, y: Int, text: String): ActionResult =
        tapXY(x, y).let { if (it is ActionResult.Ok) typeText(null, null, text) else it }

    /** Clears the input field at this point, the same way as [typeAt]. */
    suspend fun clearAt(x: Int, y: Int): ActionResult =
        tapXY(x, y).let { if (it is ActionResult.Ok) clearText(null, null) else it }
    suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean): ActionResult
    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long = DEFAULT_SWIPE_MS): ActionResult

    /**
     * Scrolls gently while dwelling ([fraction] of the screen or viewport height, positive is down) without tapping anything. On the web it uses the same native input as scrolling down, without moving the pointer;
     * on the phone it slowly swipes a short distance on the scrollable content that takes up most of the screen. When scrolling is inconvenient right now (a dialog is open, the input method is showing, an input field holds focus, no scrollable content is visible) it does not scroll,
     * and returns false; true if it scrolled. Does not scroll by default.
     */
    suspend fun idleScroll(fraction: Double): Boolean = false
    /** Multi-touch gesture; each path is a list of pixel points in time order, and all fingers move at the same time. */
    suspend fun gesture(paths: List<List<Pair<Int, Int>>>, durationMs: Long): ActionResult = ActionResult.Failed("unsupported")
    suspend fun back(): ActionResult
    suspend fun pressKey(keyCode: Int): ActionResult
    suspend fun openApp(packageName: String, cold: Boolean = false): ActionResult

    /**
     * Opens the copy of [packageName] installed under another user [userId] (app clone, work profile, see [appCopies]); otherwise the same as [openApp].
     * Fails with copy_not_found when that user is unavailable or the app is not installed there. Ports that do not support it return unsupported.
     */
    suspend fun openAppCopy(packageName: String, userId: Int, cold: Boolean = false): ActionResult = ActionResult.Failed("unsupported")

    /**
     * When [packageName] (the copy under another user [userId]; null is the original copy) is in use by another task ([APP_IN_USE_BY_OTHER_TASK]),
     * waits at most [timeoutMs] for it to be released. It only waits and does not open: once released, the caller opens it again. When the task holding it is itself waiting for an
     * app this task holds (waiting on each other, neither would ever get it), it does not wait and returns [AppWait.WouldDeadlock] right away. Ports that do not compete with other tasks for apps return [AppWait.Unsupported].
     */
    suspend fun awaitAppFree(packageName: String, userId: Int?, timeoutMs: Long): AppWait = AppWait.Unsupported

    /**
     * Opens a link or an Android settings page on the agent's screen (when [action] is null, opens [uri] with VIEW); [packageName] restricts which app opens it.
     * Failure reasons: link_unresolved (no app can open it), invalid_link, app_in_use_by_user. Ports that do not support it return unsupported.
     */
    suspend fun openLink(action: String?, uri: String?, packageName: String?): ActionResult = ActionResult.Failed("unsupported")

    /**
     * Shares a piece of text to [packageName] (ACTION_SEND text/plain), opening its share page on the agent's screen; it only opens it and does not send.
     * Fails with cannot_share when the app has no page that receives text shares; otherwise the same as [openApp] (creating the display, the user is using it, the system asks which one to open). Ports that do not support it return unsupported.
     */
    suspend fun shareText(packageName: String, text: String): ActionResult = ActionResult.Failed("unsupported")

    /** Whether this port can share audio; if not, the phone tools do not offer phone_share_audio. */
    val canShareAudio: Boolean get() = false

    /**
     * Shares a piece of audio from the workspace to [packageName] (ACTION_SEND + EXTRA_STREAM, the content URI lets the receiver read it), opening its share page on the agent's screen;
     * it only opens it and does not send. Fails with cannot_share when the app has no page that receives audio shares; ports that do not support it return unsupported.
     */
    suspend fun shareAudio(packageName: String, path: String, text: String?): ActionResult = ActionResult.Failed("unsupported")
    /** Whether this port can share images (ACTION_SEND + EXTRA_STREAM); if not, the phone tools do not offer phone_share_image. */
    val canShareImage: Boolean get() = false

    /**
     * Shares an image from the workspace to [packageName] (ACTION_SEND + EXTRA_STREAM, the content URI lets the receiver read it), opening its share page on the agent's screen;
     * it only opens it and does not send. Fails with cannot_share when the app has no page that receives image shares; ports that do not support it return unsupported.
     */
    suspend fun shareImage(packageName: String, path: String, text: String?): ActionResult = ActionResult.Failed("unsupported")

    /** Whether this port can share video; if not, the phone tools do not offer phone_share_video. */
    val canShareVideo: Boolean get() = false

    /**
     * Shares a video from the workspace to [packageName] (ACTION_SEND + EXTRA_STREAM, the content URI lets the receiver read it), opening the share page on the agent's screen;
     * it only opens it and does not send. Fails with cannot_share when the app has no page that receives video shares; ports that do not support it return unsupported.
     */
    suspend fun shareVideo(packageName: String, path: String, text: String?): ActionResult = ActionResult.Failed("unsupported")

    /**
     * Performs a system action through standard Android interfaces (see [SystemAction]): first checks whether any app handles it, reporting not_supported if none; if one does, hands it over on the agent's screen
     * (the display is created on first use; it does not open when the user is using that app on the main screen). Ports that do not support it return unsupported.
     */
    suspend fun systemAction(action: SystemAction): SystemActionResult = SystemActionResult(ActionResult.Failed("unsupported"))

    /**
     * Writes a batch of events at once through the Android calendar provider, without opening the calendar UI. The caller has already fully validated all events;
     * when permission is missing, there is no writable calendar, or the write result is uncertain, it returns the matching failure reason and does not switch paths to write again.
     */
    suspend fun bulkCalendarInsert(events: List<SystemAction.AddCalendarEvent>): SystemActionResult =
        SystemActionResult(ActionResult.Failed(SystemActionResult.NOT_SUPPORTED))

    /**
     * Turns the wheel with ref [ref] (or an item in the wheel) until it shows [value]: done in one go inside the port (types if typing works, scrolls step by step if accessibility scrolling works,
     * otherwise drags by the height of one step), reading back every few moves. Ports that do not support it report unsupported.
     */
    suspend fun setWheel(ref: String, snapshotId: String, value: String): WheelOutcome =
        WheelOutcome(false, null, null, 0, "none", error = "unsupported")
    suspend fun waitStable(timeoutMs: Long): Boolean
    /**
     * Waits for the next UI change on this screen, at most [timeoutMs]; returns true if one came. Event-driven ports wake on UI events (accessibility events, page mutations);
     * ports that do not support it wait out the full timeout and return false, and the caller re-reads at intervals.
     */
    suspend fun awaitChange(timeoutMs: Long): Boolean { delay(timeoutMs.coerceAtLeast(0)); return false }
    /** Waits for an event-driven UI condition; condition: appear/disappear/activity/stable. */
    suspend fun waitFor(condition: String, value: String?, timeoutMs: Long): Boolean = false
    /** Listens for UI events from the virtual display, or global notifications; subscribes only for the duration of the call. */
    suspend fun nextEvent(kind: String, packageName: String?, timeoutMs: Long): ScreenEvent? = null
    /** Keeps collecting events over a period of time; a single subscription does not miss changes between two events. */
    suspend fun watchEvents(kind: String, packageName: String?, durationMs: Long, maxEvents: Int): List<ScreenEvent> =
        listOfNotNull(nextEvent(kind, packageName, durationMs))
    /** Runs a command directly through the shell helper held by the task. */
    suspend fun systemCommand(command: String): SystemCommandResult? = null
    suspend fun listApps(): List<Pair<String, String>> // package name, display name

    /** Apps also installed under another user on this phone (app clone, work profile and so on): package name -> the names of those users. Empty when it cannot be queried or is not supported. */
    suspend fun otherProfiles(): Map<String, List<String>> = emptyMap()

    /** Other copies of apps that can be opened (installed under another user such as an app clone or work profile, rules in [AppCopies]); empty when it cannot be queried or is not supported. */
    suspend fun appCopies(): List<AppCopy> = emptyList()

    /**
     * What to do with this app when the task ends (see [AfterTaskMarks]): only recorded, nothing is touched right now. null for ports that do not support it (no keep-or-close at task end).
     */
    val afterTask: AfterTaskMarks? get() = null

    /** Picks up the app currently open on the user's main screen onto the agent's screen to continue there; ports that do not support it report unsupported. */
    suspend fun takeUserApp(): ActionResult = ActionResult.Failed("unsupported")

    /** Moves the app in use on the agent's screen to the top of the user's main screen (handing it back to the user). */
    suspend fun presentToUser(): ActionResult = ActionResult.Failed("unsupported")

    /** Screen diagnosis; null when the port does not support it, and the caller makes a rough judgment from the element list. */
    suspend fun checkScreen(): ScreenCheck? = null

    /** Whether the current page is protected by the system's screenshot protection. */
    suspend fun isProtected(): Boolean = false

    /**
     * Targeted search for splash ads: has the system search inside the app process for words such as "跳过" / "skip" and common ad control ids, passing back only the few matches without reading the whole tree (fast even on large pages).
     * When [thorough] is false, only the most common words are searched (each lookup needs an answer from the app, which is busy right after launch).
     * [ids] are remembered button ids (see [SplashMemory]), searched first in every round; if one matches, the words are not searched in that round. null for ports that do not support it.
     */
    suspend fun skipScan(thorough: Boolean = true, ids: List<String> = emptyList()): SkipScan? = null

    /** Skip buttons remembered for each app on this phone; ports that do not support it remember nothing. */
    val splashMemory: SplashMemory get() = SplashMemory.None

    /** Number of controls with text or that are clickable in the top app window, stopping once it reaches [cap]: used to tell a "splash page" from a "normal page". Large pages need nodes fetched one by one, which is slow (seconds); keep it off paths that need to be fast. */
    suspend fun pageContent(cap: Int): Int? = null

    /** Taps the [key] last given by [skipScan]: sends an accessibility click to the control (or a clickable ancestor), and if that fails, a gesture at its center. */
    suspend fun clickSkip(key: Int): Boolean = false

    /** A quick tap at ([x],[y]) without waiting for the effect check (used for the second tap on a skip button, which must be fast); defaults to [tapXY]. */
    suspend fun tapSkip(x: Int, y: Int): Boolean = tapXY(x, y) is ActionResult.Ok

    /** A signal that the UI changed on this screen (content, page, window); only a reminder, carrying no content. Ports that do not support it have no signal. */
    fun uiChanges(): kotlinx.coroutines.flow.Flow<Unit> = kotlinx.coroutines.flow.emptyFlow()

    /** The current frame shrunk into a brightness grid (used to judge action effects, see [FrameGrid.sample]); null when there is no frame or the port does not support it. Must be cheap: no image encoding. */
    suspend fun frameGrid(): FrameGrid? = null
}
