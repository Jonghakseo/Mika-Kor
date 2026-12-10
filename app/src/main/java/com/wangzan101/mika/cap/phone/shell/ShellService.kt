// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.shell

import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.os.UserHandle
import android.util.Log
import android.view.Display
import android.view.KeyCharacterMap
import android.view.Surface
import com.wangzan101.mika.core.device.shell.DevtoolsSocket
import com.wangzan101.mika.core.device.shell.HelperHandoff
import com.wangzan101.mika.core.device.shell.KeyInjection
import com.wangzan101.mika.core.screen.uistate.AppCopies
import com.wangzan101.mika.device.MainScreen
import java.io.File
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess
import com.wangzan101.mika.shell.IMikaShell

/**
 * Stays resident as shell (uid 2000), holds the Agent's virtual displays, and runs in the built-in helper process ([HelperMain]).
 * When the process ends, the virtual displays and the apps on them are destroyed with it, so it must stay resident rather than be a one-shot command.
 *
 * Hidden interfaces are always called via reflection; when reflection fails, it falls back to a shell command with the same effect.
 */
class ShellService(
    /** Only accepts calls from this uid (Mika). */
    internal val allowedUid: Int,
    /** Directory for the mute records; a location shell can write to. */
    stateDir: File = File("/data/local/tmp"),
) : IMikaShell.Stub() {
    internal val context: Context = ShellContext.create()
    internal val displays = HashMap<Int, VirtualDisplay>()
    internal var orientationWatch: DisplayOrientationWatch? = null
    internal val requestedOrientations = ConcurrentHashMap<Int, Int>()
    /** Muted package → PLAY_AUDIO mode before muting ("default" means not set before), stored in [stateDir], so that after the process is killed the next start continues restoring. */
    internal val muted = AudioMuteLedger(File(stateDir, "mika_audio_mute_$allowedUid"))
    /** Keys ([AppAudioKey]) where PLAY_AUDIO couldn't block it and a mute curve was applied to the players instead → IDs of the players it was applied to; removed together when PLAY_AUDIO is restored. */
    internal val silencedPlayers = HashMap<String, MutableSet<Int>>()
    internal val callAudio = ShellCallAudio(context)
    // Bundle copies nested PFDs into the reply but doesn't close the server-side originals. Close them after writing the reply,
    // otherwise when the client closes the pipe, the audio thread never gets EOF.
    internal val returnedCallPipes = ThreadLocal<List<ParcelFileDescriptor>>()
    internal data class FilePolicyState(val session: String, val revision: Long, val roots: List<String>, val recursive: List<Boolean>, val policy: DeviceFilePolicy)
    internal val filePolicyLock = Any()
    @Volatile internal var filePolicy: FilePolicyState? = null
    /** The user Mika runs under: the normal copy of an app is installed here; one in another user is another copy (app clone, work profile). */
    internal val myUser = allowedUid / PER_USER_RANGE

    // Can't use getSystemService: the DisplayManager obtained that way is bound to the system context, whose package name doesn't match the shell uid
    @SuppressLint("PrivateApi")
    internal val displayManager: DisplayManager =
        DisplayManager::class.java.getDeclaredConstructor(Context::class.java)
            .apply { isAccessible = true }.newInstance(context)

    // The clipboard must be accessed with the shell package name (the system only honors the "don't show the copied overlay" flag for clipboards coming from shell); reads bypass the Settings query in ClipboardManager that doesn't work in the shell process
    internal val clipboard = ShellClipboard(context)
    internal val clipLock = Any()
    /** Another task's launch must not slip in between the in-use check and the launch: when two tasks open the same app at once, only one can succeed. */
    internal val launchLock = Any()
    /** The user's clipboard before setClipText (null means it really was empty; an unreadable one is never swapped out); [clipSaved] false means nothing is waiting to be restored. */
    internal var savedClip: ClipData? = null
    internal var clipSaved = false
    /** The text Mika last put in; before restoring, it is used to judge whether the clipboard is still Mika's (if the user copied something else in the meantime, it is left alone). */
    internal var ourText: String? = null

    internal val taskManager: Any by lazy {
        Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)!!
    }

    /** The 12-parameter version of IActivityTaskManager.startActivityAsUser; looked up once and kept (Binder classes have hundreds of methods). When not found, every use throws and the caller falls back to another path. */
    internal val startActivityAsUser: Method by lazy {
        taskManager.javaClass.methods.first { it.name == "startActivityAsUser" && it.parameterTypes.size == 12 }
    }

    override fun createDisplay(surface: Surface, width: Int, height: Int, dpi: Int): Int = try {
        createVirtualDisplay(surface, width, height, dpi, trusted = true)
    } catch (t: Throwable) {
        if (!retryWithoutTrust(t)) {
            Log.e(TAG, "createDisplay failed", t)
            -1
        } else {
            // When shell lacks ADD_TRUSTED_DISPLAY (some systems don't grant it): drop the few flags only available to trusted displays and create it again.
            // After this fallback the display has no focus of its own; the self-check page reads its flags, reports "own focus no" and warns that the main screen's focus may be affected (Advice.FocusShared).
            Log.w(TAG, "createDisplay without trusted display flags, retrying", t)
            try {
                createVirtualDisplay(surface, width, height, dpi, trusted = false)
            } catch (t: Throwable) {
                Log.e(TAG, "createDisplay failed", t)
                -1
            }
        }
    }

    override fun resizeDisplay(displayId: Int, surface: Surface, width: Int, height: Int, dpi: Int): Boolean = synchronized(displays) {
        val vd = displays[displayId] ?: return@synchronized false
        if (width !in 1..4096 || height !in 1..4096 || dpi !in 72..1000 || !surface.isValid) return@synchronized false
        val old = android.util.DisplayMetrics().also { vd.display.getRealMetrics(it) }
        val oldMode = vd.display.mode
        val oldSurface = vd.surface
        try {
            vd.resize(width, height, dpi)
            vd.surface = surface
            oldSurface?.release()
            true
        } catch (e: Exception) {
            runCatching { vd.resize(oldMode.physicalWidth, oldMode.physicalHeight, old.densityDpi); vd.surface = oldSurface }
            Log.w(TAG, "resizeDisplay failed", e)
            false
        }
    }

    /** A virtual display in its own group never sleeps, see [DisplayAwake]. */
    internal val awake by lazy {
        val timer = Executors.newSingleThreadScheduledExecutor { Thread(it, "mika-display-awake").apply { isDaemon = true } }
        DisplayAwake(::pokeDisplay, { r ->
            val f = timer.scheduleWithFixedDelay(r, 0, DisplayAwake.PERIOD_MS, TimeUnit.MILLISECONDS)
            return@DisplayAwake { f.cancel(false) }
        }, wake = ::wakeOwnDisplay, mainOn = { mainScreen.on }, now = SystemClock::uptimeMillis, pause = SystemClock::sleep)
    }

    /** Whether the user's main screen is on (ignoring the group of Mika's virtual display), see [MainScreen]. */
    internal val mainScreen by lazy { MainScreen(context) }

    /**
     * Only wakes the group of Mika's own virtual display, leaving the main screen alone, see [DisplayWake]. The main screen and others' displays are not touched;
     * returns false when the system has no wake-by-display-ID interface, without falling back to a global wake that would turn on the main screen.
     */
    internal fun wakeOwnDisplay(displayId: Int): Boolean =
        displayId > Display.DEFAULT_DISPLAY && ownDisplay(displayId) &&
            DisplayWake.wake(powerService, wakeWithDisplay, context.opPackageName, SystemClock.uptimeMillis(), displayId)

    /** The system IPowerManager; null when it can't be obtained. */
    @get:SuppressLint("PrivateApi")
    private val powerService: Any? by lazy {
        runCatching {
            val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "power")
            Class.forName("android.os.IPowerManager\$Stub").getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder)!!
        }.onFailure { Log.w(TAG, "IPowerManager unavailable: ${it.message}") }.getOrNull()
    }

    /** IPowerManager and its method for reporting user activity per display; null when it can't be obtained (logged only once; the display is used as usual, just nobody keeps it lit). */
    internal val userActivity: Pair<Any, Method>? by lazy {
        runCatching {
            val power = powerService ?: error("no IPowerManager")
            power to (DisplayAwake.userActivityMethod(power.javaClass) ?: error("no per-display userActivity"))
        }.onFailure { Log.w(TAG, "display keep-awake unavailable: ${it.message}") }.getOrNull()
    }

    /** The wake-by-display-ID method on IPowerManager, see [DisplayWake]; null when missing. */
    private val wakeWithDisplay: Method? by lazy {
        powerService?.let { DisplayWake.method(it.javaClass) }.also { if (it == null) Log.i(TAG, "no wakeUpWithDisplayId: legacy main-screen wake, no per-display wake") }
    }

    override fun releaseDisplay(displayId: Int) {
        awake.stop(displayId)
        // Only detach inside the lock; closing the listener (binder) and releasing the display happen outside the lock
        val (vd, watch) = synchronized(displays) {
            displays.remove(displayId) to (if (displays.isEmpty()) orientationWatch.also { orientationWatch = null } else null)
        }
        watch?.close()
        if (watch != null) requestedOrientations.clear()
        vd?.release()
    }

    /**
     * First makes sure the user isn't using this app on the main screen: if it has a visible task on the main screen it is not launched (returns [START_IN_USE_ON_MAIN]),
     * otherwise the system would move away or interrupt the screen the user is looking at. Background tasks can be pulled onto the virtual display.
     * Then resolves the launch entry point (some Activities in a package are trampolines; launching them directly jumps away at once and leaves only an empty task on the virtual display),
     * and calls IActivityTaskManager.startActivityAsUser with the shell package name, with ActivityOptions.setLaunchDisplayId.
     * The in-use check only looks at the normal copy (in the user Mika runs under): when the user is using the copy installed in another user on the main screen, this copy is not blocked.
     */
    override fun startApp(displayId: Int, packageName: String): Int = start(displayId, packageName, myUser)

    /** ILauncherApps (the system service behind LauncherApps); null when it can't be obtained. */
    internal val launcherApps: Any? by lazy {
        runCatching {
            val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "launcherapps")
            Class.forName("android.content.pm.ILauncherApps\$Stub").getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder)
        }.onFailure { Log.w(TAG, "launcherapps service unavailable", it) }.getOrNull()
    }

    /**
     * Only ends the process and relaunches (back to the initial page) when all of this app's tasks are on Mika's displays.
     * If it still has tasks on other displays (the user's state) it is never ended; it is launched normally instead and returns [START_OK_COLD_IGNORED];
     * not launched when the user is using it on the main screen.
     */
    override fun restartApp(displayId: Int, packageName: String): Int = restart(displayId, packageName, myUser)

    /** Opens in another user: only the copies [appCopyUsers] judges usable are accepted (private space and other people's users are never touched); rules in [AppCopies]. */
    override fun startAppInUser(displayId: Int, packageName: String, userId: Int, cold: Boolean): Int {
        if (userId == myUser) return if (cold) restartApp(displayId, packageName) else startApp(displayId, packageName)
        if (!ownDisplay(displayId)) return START_ERROR
        val usable = try {
            users()?.let { AppCopies.usable(myUser, it) }
        } catch (t: Throwable) {
            Log.e(TAG, "cannot read users", t)
            null
        } ?: return START_ERROR
        if (userId !in usable) {
            Log.w(TAG, "refused to start $packageName in user $userId")
            return START_USER_NOT_ALLOWED
        }
        return if (cold) restart(displayId, packageName, userId) else start(displayId, packageName, userId)
    }

    override fun appCopyUsers(): Bundle? = try {
        users()?.let { users ->
            Bundle().apply {
                putIntArray(KEY_COPY_USERS, AppCopies.usable(myUser, users).toIntArray())
                putString(KEY_COPY_SUMMARY, AppCopies.summary(myUser, users))
            }
        }
    } catch (t: Throwable) {
        Log.e(TAG, "appCopyUsers failed", t)
        null
    }

    /**
     * Opens a link or a settings page. The shell side checks the link again against [ShellLinks]; returns [START_UNRESOLVED] when it can't be resolved.
     * Not launched when an app that can open it has a task on the main screen: a link with NEW_TASK may land in that task and appear in front of the user.
     * When only one app can open it, that page is targeted directly, to avoid the system choosing another.
     */
    override fun startView(displayId: Int, action: String?, uri: String?, packageName: String?): Int =
        launchView(displayId, action, uri, packageName)

    /**
     * Shares text with [packageName]: ACTION_SEND text/plain with EXTRA_TEXT, handed to this package only. Returns [START_UNRESOLVED] when it has no page receiving text shares;
     * like [startApp], not launched when the user is using it on the main screen. When there is only one receiving page it is targeted directly; with several, the system asks which one to use.
     */
    override fun startShare(displayId: Int, packageName: String, text: String): Int = launchShare(displayId, packageName, text)

    /**
     * Shares one workspace file with [packageName]: ACTION_SEND + EXTRA_STREAM, the other side is allowed to read the content URI, handed to this package only.
     * Returns [START_UNRESOLVED] when it has no page receiving this kind of share; not launched when the user is using it on the main screen. Only opens the share page; whether to send is up to the model tapping on that page.
     */
    override fun startShareFile(displayId: Int, packageName: String, uri: String, mime: String, text: String): Int =
        launchShareFile(displayId, packageName, uri, mime, text)

    /**
     * System actions (see [SystemIntents]): only those few intents are let through. Returns [START_UNRESOLVED] when no page handles it; like [startView],
     * not launched when the handling app has a task on the main screen. First launches as shell; if that fails (the handling page requires a permission shell lacks, such as setting an alarm), sends the
     * [asMika] Mika prepared: launched as Mika (permissions checked against Mika), while the display and background start are checked against the sender (shell), so it still lands on this display.
     */
    override fun startSystemAction(displayId: Int, intent: Intent, asMika: android.app.PendingIntent?): Int =
        launchSystemAction(displayId, intent, asMika)

    override fun displayOfTask(taskId: Int): Int = try {
        task(taskId)?.let { TASK_INFO.getField("displayId").getInt(it) } ?: -1
    } catch (t: Throwable) {
        Log.e(TAG, "displayOfTask failed", t)
        -1
    }

    override fun displayOfPackage(packageName: String): Int = try {
        val ours = synchronized(displays) { displays.keys.toSet() }
        val displayField = TASK_INFO.getField("displayId")
        allTasks().filter { packageName in packagesOf(it) }.map { displayField.getInt(it) }.firstOrNull { it in ours } ?: -1
    } catch (t: Throwable) {
        Log.e(TAG, "displayOfPackage failed", t)
        -1
    }

    override fun displayOfPackageInUser(packageName: String, userId: Int): Int = try {
        val ours = synchronized(displays) { displays.keys.toSet() }
        val displayField = TASK_INFO.getField("displayId")
        allTasks().filter { isCopy(it, packageName, userId) }.map { displayField.getInt(it) }.firstOrNull { it in ours } ?: -1
    } catch (t: Throwable) {
        Log.e(TAG, "displayOfPackageInUser failed", t)
        -1
    }

    override fun packageOfTask(taskId: Int): String? = try {
        task(taskId)?.let { t ->
            listOf("topActivity", "baseActivity").firstNotNullOfOrNull { (TASK_INFO.getField(it).get(t) as? ComponentName)?.packageName }
        }
    } catch (t: Throwable) {
        Log.e(TAG, "packageOfTask failed", t)
        null
    }

    override fun findTaskForPackage(packageName: String, userId: Int, displayId: Int): IntArray? = try {
        val user = TASK_INFO.getField("userId")
        val display = TASK_INFO.getField("displayId")
        val appUser = userId.takeIf { it >= 0 } ?: myUser
        val current = allTasks().asSequence()
            .filter { user.getInt(it) == appUser && packageName in packagesOf(it) }
            .minByOrNull {
                when (display.getInt(it)) {
                    displayId -> 0
                    Display.DEFAULT_DISPLAY -> 1
                    else -> 2
                }
            }
        if (current == null) intArrayOf()
        else intArrayOf(TASK_INFO.getField("taskId").getInt(current), display.getInt(current))
    } catch (e: Exception) {
        Log.w(TAG, "findTaskForPackage failed", e)
        null
    }

    override fun topTaskId(displayId: Int): Int = try {
        tasksOn(displayId).firstOrNull()?.let { TASK_INFO.getField("taskId").getInt(it) } ?: -1
    } catch (t: Throwable) {
        Log.e(TAG, "topTaskId failed", t)
        -1
    }

    override fun topActivity(displayId: Int): String? = try {
        if (!ownDisplay(displayId)) null else tasksOn(displayId).firstOrNull()?.let {
            (TASK_INFO.getField("topActivity").get(it) as? ComponentName)?.className
        }
    } catch (t: Throwable) {
        Log.e(TAG, "topActivity failed", t)
        null
    }

    /**
     * IActivityTaskManager.moveRootTaskToDisplay(taskId, displayId), the call behind `am display move-stack`.
     * Verified manually on a real device (Android 14): tasks can be moved both ways between the virtual display and the main screen. Tasks Mika launches are all root tasks.
     */
    override fun moveTask(taskId: Int, displayId: Int): Boolean = try {
        taskManager.javaClass.getMethod("moveRootTaskToDisplay", Int::class.java, Int::class.java)
            .invoke(taskManager, taskId, displayId)
        true
    } catch (t: Throwable) {
        Log.w(TAG, "moveRootTaskToDisplay unavailable, falling back to am", t)
        exec("am", "display", "move-stack", "$taskId", "$displayId") == 0
    }

    /**
     * Tasks left behind the main screen when a task run ends: task ID → key ([AppsAfterTask.keyOf]) and the recorded time. The next time Mika opens the same copy of the app, it is moved back ([resumeKept]).
     * Once the user brings it to the foreground themselves it is the user's, and is no longer moved or closed ([KeptTask.userTookOver]).
     * In memory only: after the helper restarts it is not recognized, and opening goes through the launch entry point as usual (the system will most likely pull that background task over too).
     */
    internal val kept = HashMap<Int, KeptTask>()

    /**
     * Task run ends: [AppsAfterTask] decides whether each task on this display stays or goes; those kept are moved to the very back of the main screen, then this display is released (the display has
     * FLAG_DESTROY_CONTENT_ON_REMOVAL, so whatever was not moved is closed with it). Order: decide → move the kept ones → check once more for sound → wait for them to recede out of sight ([SettleBehind])
     * → move those still visible back to this display → release. Muting is restored by Mika after this, so kept apps don't suddenly make sound when it is restored.
     *
     * How they are moved to the very back (all stock Android interfaces): first hide the task with WindowContainerTransaction.setHidden,
     * then moveRootTaskToDisplay to the main screen (the system always puts it on top; while hidden it is not shown, doesn't take focus, and doesn't pause the page the user is using),
     * then in the same transaction reorder it to the very back and unhide it. If hiding or moving itself fails, it is closed with the display as before.
     *
     * Moving and wrap-up happen inside [launchLock]; the wait for the transition in between (at most [SettleBehind.TIMEOUT_MS]) doesn't hold the lock, so other tasks can still open apps.
     * Anything another task takes onto its display during this time is no longer handled; kept tasks are only recorded into [kept] at wrap-up, so [resumeKept] won't take them during the wait.
     */
    override fun finishDisplay(displayId: Int, keep: Array<String>?, close: Array<String>?): Bundle? {
        val sorting = synchronized(launchLock) {
            if (!ownDisplay(displayId)) return null
            sortAndMove(displayId, keep, close)
        }
        val settled = settleBehind(sorting.moved.mapTo(LinkedHashSet()) { it.task.id })
        return synchronized(launchLock) { closeOut(displayId, sorting, settled) }
    }

    /** The first stage of [finishDisplay]: those kept ([moved]) have been moved to the main screen; [hidden] are those whose unhiding failed after the move. */
    internal class Sorting(
        val moved: MutableList<AppsAfterTask.Fate>,
        val closed: MutableList<String>,
        val notes: MutableSet<String>,
        val hidden: Set<Int>,
    )

    /** OK: moved to the very back of the main screen; HIDDEN: moved, but unhiding failed and it is still hidden; UNSUPPORTED: this system can't move it. */
    internal enum class Behind { OK, HIDDEN, UNSUPPORTED }

    internal val ownPackages: Set<String> by lazy {
        runCatching { context.packageManager.getPackagesForUid(allowedUid)?.toSet() }.getOrNull().orEmpty()
    }

    /** Record of main screen tasks: watching starts before an Agent action, see [MainScreenWatch]. Created on first use (thread, task stack listener). */
    internal val mainWatch by lazy { MainScreenWatch({ taskManager }, ::taskRows) }

    override fun watchMainScreen(windowMs: Int): Int = try {
        mainWatch.watch(windowMs)
    } catch (t: Throwable) {
        Log.e(TAG, "watchMainScreen failed", t)
        -1
    }

    override fun mainArrivals(sinceUptimeMs: Long): Bundle? = try {
        mainWatch.arrivals(sinceUptimeMs)
    } catch (t: Throwable) {
        Log.e(TAG, "mainArrivals failed", t)
        null
    }

    override fun userOfTask(taskId: Int): Int = try {
        task(taskId)?.let { TASK_INFO.getField("userId").getInt(it) } ?: -1
    } catch (t: Throwable) {
        Log.e(TAG, "userOfTask failed", t)
        -1
    }

    /** Result of the most recent key injection (a [KeyInjection] value), recorded in the injection entry points in ShellInputOps.kt. */
    @Volatile internal var keyInjectResult = KeyInjection.UNKNOWN

    /** When no key has been injected yet, check whether the helper has INJECT_EVENTS: on some systems shell lacks it when the debugging security switch is off (#1107). */
    override fun keyInjectState(): Int {
        val r = keyInjectResult
        if (r != KeyInjection.UNKNOWN) return r
        val granted = runCatching {
            context.checkPermission(INJECT_EVENTS, Process.myPid(), Process.myUid()) == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(true)
        return if (granted) KeyInjection.UNKNOWN else KeyInjection.NOT_GRANTED
    }

    // For injecting keys, text and touches see ShellInputOps.kt
    override fun injectKey(displayId: Int, keyCode: Int): Boolean = sendKey(displayId, keyCode)

    /** Ctrl+A / Ctrl+V on our own virtual display, sending the modifier key down and up together; a failure to release the modifier does not mark text already sent as unsent. */
    override fun injectCtrlKey(displayId: Int, keyCode: Int): Int = sendCtrlKey(displayId, keyCode)

    override fun injectAsciiText(displayId: Int, taskId: Int, packageName: String, text: String): Int = sendAsciiText(displayId, taskId, packageName, text)

    override fun injectTap(displayId: Int, x: Int, y: Int): Boolean = sendTap(displayId, x, y)

    /**
     * One stroke of one finger: down, moving point by point by [times], up at the last point; each event is injected only when its time comes (the event time is that moment),
     * so the speed the app sees is exactly the pacing Mika laid out. Only sent to Mika's own display. Returns false when the down was not injected (the caller switches to another path);
     * after the down, if some point midway fails to inject it carries on anyway, and always sends the up at the end, so the finger is never left pressed.
     */
    override fun injectStroke(displayId: Int, xs: IntArray, ys: IntArray, times: LongArray): Boolean = sendStroke(displayId, xs, ys, times)

    override fun injectTouchEvent(
        displayId: Int,
        action: Int,
        downTime: Long,
        eventTime: Long,
        pointerIds: IntArray?,
        xs: FloatArray?,
        ys: FloatArray?,
    ): Boolean = sendTouchEvent(displayId, action, downTime, eventTime, pointerIds, xs, ys)

    override fun listUsers(): String? = sh("pm", "list", "users").takeIf { it.first == 0 }?.second

    override fun listPackages(userId: Int): String? =
        sh("pm", "list", "packages", "--user", "$userId").takeIf { it.first == 0 }?.second

    override fun isSystemPackage(packageName: String): Boolean = try {
        val flags = context.packageManager.getApplicationInfo(packageName, 0).flags
        flags and (android.content.pm.ApplicationInfo.FLAG_SYSTEM or android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    /**
     * `appops set <pkg> PLAY_AUDIO deny`; on the first mute, records the original mode (also written to a file), and restores it on unmute.
     * deny rather than ignore: `ignore` only suppresses the sound; the app is still "playing" and still holds audio focus, taking the sound away from the app playing in the foreground (#483/#228);
     * `deny` stops its audio from starting, so it doesn't hold focus either. When it was never set before it is restored to allow, not default (see [AudioMuteLedger.restoreMode]).
     * Returns false when the command fails, and does not record the original mode (if the original value can't be read, nothing is changed). Acts on the user Mika runs under (the normal copy).
     */
    override fun setAudioMuted(packageName: String, muted: Boolean): Boolean = audioMuted(packageName, null, muted)

    /** Same as [setAudioMuted], acting on the copy in user [userId] (app clone, work profile); records are kept separately by [AppAudioKey]. */
    override fun setAudioMutedInUser(packageName: String, userId: Int, muted: Boolean): Boolean {
        if (userId == myUser) return audioMuted(packageName, null, muted)
        return audioMuted(packageName, otherUser(userId) ?: return false, muted)
    }

    /** At startup, restores the packages not restored last time (only those in the record). */
    fun recoverMuted() {
        synchronized(muted) { muted.restoreAll(::writeRecorded) }
    }

    override fun getAudioMode(packageName: String): String? = audioMode(packageName, null)

    override fun getAudioModeInUser(packageName: String, userId: Int): String? {
        if (userId == myUser) return audioMode(packageName, null)
        return audioMode(packageName, otherUser(userId) ?: return null)
    }

    /** "default" (never set) is written as allow, for the same reason as [AudioMuteLedger.restoreMode]. */
    override fun setAudioMode(packageName: String, mode: String): Boolean = audioMode(packageName, null, mode)

    override fun setAudioModeInUser(packageName: String, userId: Int, mode: String): Boolean {
        if (userId == myUser) return audioMode(packageName, null, mode)
        return audioMode(packageName, otherUser(userId) ?: return false, mode)
    }

    /**
     * Among the apps in [keys] (muted keys, see [AppAudioKey]) and the apps on Mika's display [displayId], those really making sound right now (playing and not silenced for any reason,
     * rules in [AudiblePlayback]). null when the system doesn't report players' mute reasons (before Android 14) or they can't be read.
     */
    override fun audibleApps(displayId: Int, keys: Array<String>?): Array<String>? = try {
        audibleKeysOn(displayId, keys)
    } catch (t: Throwable) {
        Log.w(TAG, "cannot read audible apps", t)
        null
    }

    /** The second path when PLAY_AUDIO can't block it: applies a mute curve to the players this copy of the app is playing right now; returns true if applied to at least one. Removed together when PLAY_AUDIO is restored. */
    override fun silencePlayers(packageName: String, userId: Int): Boolean {
        val user = if (userId == myUser) null else otherUser(userId) ?: return false
        return try {
            silenceApp(packageName, user)
        } catch (t: Throwable) {
            Log.w(TAG, "cannot silence players", t)
            false
        }
    }

    /**
     * The package (the copy in user [userId]) has a visible task on the main screen: the user is using it on the main screen. Muting acts per package, so muting it now would also silence it in the user's hands,
     * and Mika uses this to not mute it. When the main screen can't be read clearly, answer "in use": better not to mute than to mute what the user is using.
     */
    override fun visibleOnMainScreen(packageName: String, userId: Int): Boolean =
        try {
            inUseOnMainScreen(packageName, userId)
        } catch (t: Throwable) {
            Log.e(TAG, "cannot inspect main-screen tasks", t)
            true
        }

    /**
     * Only touches the user's original clipboard when it can be read: if it can't, "it was empty" and "it has content that can't be seen" can't be told apart,
     * and once overwritten it can't be restored, so in that case it returns [CLIP_UNREADABLE] and the clipboard stays unchanged.
     */
    override fun setClipText(text: String): Int = putClipText(text)

    override fun restoreClip(): Boolean = restoreSavedClip()

    override fun savedClipText(): String? = savedClipTextNow()

    override fun readClipText(): String? = runCatching {
        if (!canReadClipboard()) return@runCatching null
        clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
    }.getOrNull()

    override fun restoreClipText(original: String, ours: String): Boolean = restoreClipTextTo(original, ours)

    private val systemAudio by lazy { ShellSystemAudio(context) }

    override fun recordSystemAudio(seconds: Int, info: Bundle): android.os.ParcelFileDescriptor? = try {
        val (fd, meta) = systemAudio.open(seconds)
        info.putAll(meta)
        fd
    } catch (t: Throwable) {
        Log.w(TAG, "recordSystemAudio failed", t)
        info.putString("error", t.message ?: t.javaClass.simpleName)
        null
    }

    public override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        // The built-in helper's process doesn't end with Mika, and the Binder may also be obtained by someone else: only Mika may call the interface methods
        if (code in FIRST_CALL_TRANSACTION..LAST_CALL_TRANSACTION &&
            Binder.getCallingUid() != allowedUid
        ) {
            throw SecurityException("caller ${Binder.getCallingUid()} is not allowed")
        }
        try {
            return super.onTransact(code, data, reply, flags)
        } finally {
            returnedCallPipes.get()?.let { pipes ->
                returnedCallPipes.remove()
                pipes.forEach { runCatching { it.close() } }
            }
        }
    }

    override fun setDeviceFilePolicy(protocol: Int, session: String?, revision: Long, roots: Array<out String>?, recursive: BooleanArray?): Bundle = asCallAudioShell {
        synchronized(filePolicyLock) {
            fun reply(status: String) = Bundle().apply { putString("status", status); putInt("protocol", 1); putString("session", session); putLong("revision", revision) }
            if (protocol != 1 || session.isNullOrBlank() || session.length > 64 || revision < 0 || roots == null || recursive == null) return@synchronized reply("invalid")
            val previous = filePolicy?.takeIf { it.session == session }
            val paths = roots.toList()
            val flags = recursive.toList()
            if (previous != null && (revision < previous.revision || (revision == previous.revision && (paths != previous.roots || flags != previous.recursive)))) {
                return@synchronized reply("stale_policy")
            }
            if (previous != null && revision == previous.revision) return@synchronized reply("ok")
            val policy = try { DeviceFilePolicy.create(roots, recursive, myUser) } catch (_: Exception) { return@synchronized reply("invalid") }
            filePolicy = FilePolicyState(session, revision, paths, flags, policy)
            reply("ok")
        }
    }

    override fun listFiles(path: String?, afterName: String?, limit: Int): Bundle =
        deviceFileCall { ShellFiles.list(path, afterName, limit, myUser, it) }

    override fun searchFiles(path: String?, name: String?, extension: String?, modifiedAfter: Long, modifiedBefore: Long, maxDepth: Int, maxEntries: Int, timeoutMs: Int): Bundle =
        deviceFileCall { ShellFiles.search(path, name, extension, modifiedAfter, modifiedBefore, maxDepth, maxEntries, timeoutMs, myUser, it) }

    override fun openFile(path: String?): Bundle = deviceFileCall { ShellFiles.open(path, myUser, it) }

    override fun probeCallAudio(mode: Int): Bundle = asCallAudioShell { callAudio.probe(mode) }

    override fun openCallAudio(mode: Int, owner: IBinder): Bundle = asCallAudioShell {
        callAudio.open(mode, owner).also { result ->
            if (result.getBoolean("ready")) {
                val down = result.getParcelable<ParcelFileDescriptor>("downlink")
                val up = result.getParcelable<ParcelFileDescriptor>("uplink")
                returnedCallPipes.set(listOfNotNull(down, up))
            }
        }
    }

    override fun stopCallAudio(owner: IBinder) = asCallAudioShell { callAudio.stop(owner) }

    override fun flushCallAudio(owner: IBinder): Boolean = asCallAudioShell { callAudio.flush(owner) }

    override fun callAudioStats(owner: IBinder): Bundle = asCallAudioShell { callAudio.stats(owner) }

    override fun identity(): IntArray = intArrayOf(Process.myUid(), Process.myPid())

    /**
     * When this service is root (in Shizuku's root mode, UserService is uid 0 like Shizuku), starts a built-in helper: it is root too,
     * and its entry point drops to shell and restarts the same way as when adbd is root (see HelperProcess.relaunchAsShell); the handoff is the same as for one started through Wireless debugging.
     * This process can't drop privileges itself: Binder recognizes the identity at the time /dev/binder was opened, and after dropping, this service could no longer be used.
     */
    override fun startShellHelper(apkPath: String, packageName: String, appUid: Int, certPin: String, nonce: String): Boolean {
        if (!HelperHandoff.mustDropRoot(Process.myUid())) return false
        return try {
            val p = ProcessBuilder(HelperHandoff.helperArgs(packageName, appUid, certPin))
                .apply { environment()["CLASSPATH"] = apkPath }
                .redirectOutput(File("/dev/null")).redirectError(File("/dev/null"))
                .start()
            p.outputStream.use { it.write(HelperHandoff.stdinLine(nonce)) }
            true
        } catch (t: Throwable) {
            Log.w(TAG, "could not start a shell helper", t)
            false
        }
    }

    override fun runSystemCommand(displayId: Int, command: String): Bundle {
        if (!ownDisplay(displayId)) return commandResult(-1, "No task display is active.")
        return exec(command, displayId)
    }

    override fun runCommand(command: String): Bundle = exec(command, null)

    /** The helper process looks at the wish Mika handed over (see [setRestoreWish]); after Mika dies it uses it to decide whether to bring Mika back up. */
    @Volatile var onRestoreWish: ((Int) -> Unit)? = null

    override fun setRestoreWish(flags: Int) {
        onRestoreWish?.invoke(flags)
    }

    internal val deviceUnlock by lazy { DeviceUnlockInput(context,
        inject = { inject(it, Display.DEFAULT_DISPLAY, waitForFinish = true) },
        injectTo = { event, uid -> injectTo(event, Display.DEFAULT_DISPLAY, uid) },
        command = { exec(*it.toTypedArray()) == 0 },
        wakeMain = { DisplayWake.wake(powerService, wakeWithDisplay, context.opPackageName, SystemClock.uptimeMillis(), Display.DEFAULT_DISPLAY) }) }

    override fun wakeDevice(): Boolean = deviceUnlock.wake()
    override fun dismissDeviceKeyguard(): Boolean = deviceUnlock.dismiss()
    override fun revealDeviceCredential(): Boolean = deviceUnlock.reveal()
    override fun revealDeviceCredentialTap(x: Int, y: Int): Boolean = deviceUnlock.tap(x, y)
    override fun enterDeviceCredential(kind: Int, credential: ByteArray, clear: Int): Boolean = deviceUnlock.enter(kind, credential, clear)

    override fun openDevtoolsSocket(name: String): ParcelFileDescriptor? {
        val pid = DevtoolsSocket.pidOf(name) ?: return null
        // Only connect to the debugging socket of Mika's own process: other apps' web pages don't go through here
        val uid = runCatching { DevtoolsSocket.procUid(File("/proc/$pid/status").readText()) }.getOrNull()
        if (uid != allowedUid) {
            Log.w(TAG, "devtools socket refused: pid $pid is not Mika's (uid $uid)")
            return null
        }
        val socket = LocalSocket()
        return try {
            socket.connect(LocalSocketAddress(name, LocalSocketAddress.Namespace.ABSTRACT))
            ParcelFileDescriptor.dup(socket.fileDescriptor)
        } catch (e: Exception) {
            Log.w(TAG, "devtools socket $name: ${e.message}")
            null
        } finally {
            // What is handed out is a duplicated fd; close this one
            runCatching { socket.close() }
        }
    }

    override fun releaseAll() {
        synchronized(filePolicyLock) { filePolicy = null }
        asCallAudioShell { callAudio.stopAll() }
        restoreClip()
        synchronized(muted) { muted.packages() }.forEach { key ->
            AppAudioKey.parse(key)?.let { (pkg, user) -> audioMuted(pkg, user, false) } ?: synchronized(muted) { muted.remove(key) }
        }
        awake.stopAll()
        val (all, watch) = synchronized(displays) {
            displays.values.toList().also { displays.clear() } to orientationWatch.also { orientationWatch = null }
        }
        watch?.close()
        all.forEach { it.release() }
    }

    override fun destroy() {
        releaseAll()
        exitProcess(0)
    }

    companion object {
        internal const val TAG = "MikaShell"
        internal const val INJECT_EVENTS = "android.permission.INJECT_EVENTS"
        internal const val MAX_TASKS = 100
        internal const val TAP_MS = 50L
        // Limits for one injectStroke stroke: number of points, and milliseconds from down to up
        internal const val STROKE_MAX_POINTS = 1_024
        internal const val STROKE_MAX_MS = 10_000L
        internal const val CMD_TIMEOUT_S = 10L
        internal const val COMMAND_OUTPUT_MAX = 64 * 1024
        internal const val READER_JOIN_MS = 1_000L
        internal val MODE_RE = Regex("[a-z_]+")
        internal const val PER_USER_RANGE = 100_000

        const val START_OK = 0
        const val START_IN_USE_ON_MAIN = 1
        const val START_NOT_FOUND = 2
        const val START_ERROR = 3
        /** The cold start was turned into a normal launch: the app has tasks outside Mika's displays. */
        const val START_OK_COLD_IGNORED = 4
        /** startView: no app can open this link. */
        const val START_UNRESOLVED = 5
        /** startView: the link may not be opened (see [ShellLinks]). */
        const val START_INVALID_LINK = 6
        /** This app is being used by another task on another Mika display. */
        const val START_IN_USE_BY_OTHER = 7
        /** startAppInUser: that user is not among the usable ones (see [AppCopies]). */
        const val START_USER_NOT_ALLOWED = 8

        // Bundle of appCopyUsers
        const val KEY_COPY_USERS = "users"
        const val KEY_COPY_SUMMARY = "summary"
        // UserProperties.PROFILE_API_VISIBILITY_HIDDEN
        internal const val PROFILE_API_VISIBILITY_HIDDEN = 1

        // Results of setClipText
        const val CLIP_SET = 0
        const val CLIP_UNREADABLE = 1
        const val CLIP_FAILED = 2
        internal const val CLIP_LABEL = "Mika"
        // This name is hidden in AppOpsManager
        internal const val OPSTR_READ_CLIPBOARD = "android:read_clipboard"
        internal const val READ_CLIPBOARD_IN_BACKGROUND = "android.permission.READ_CLIPBOARD_IN_BACKGROUND"

        internal val TASK_INFO: Class<*> by lazy { Class.forName("android.app.TaskInfo") }
        internal val WCT: Class<*> by lazy { Class.forName("android.window.WindowContainerTransaction") }
        internal const val INJECT_MODE_ASYNC = 0 // InputManager.INJECT_INPUT_EVENT_MODE_ASYNC
        internal const val INJECT_MODE_WAIT_FOR_RESULT = 1 // InputManager.INJECT_INPUT_EVENT_MODE_WAIT_FOR_RESULT
        internal const val INJECT_MODE_WAIT_FOR_FINISH = 2 // InputManager.INJECT_INPUT_EVENT_MODE_WAIT_FOR_FINISH
        internal const val VIRTUAL_KEYBOARD = -1 // KeyCharacterMap.VIRTUAL_KEYBOARD
        internal const val USER_CURRENT = -2 // UserHandle.USER_CURRENT
        // WindowConfiguration.ACTIVITY_TYPE_*: home screen, recents, assistant and the like are other types
        internal const val ACTIVITY_TYPE_UNDEFINED = 0
        internal const val ACTIVITY_TYPE_STANDARD = 1

        // DisplayManager.VIRTUAL_DISPLAY_FLAG_* (some are hidden constants)
        internal const val FLAG_PUBLIC = 1 shl 0
        internal const val FLAG_OWN_CONTENT_ONLY = 1 shl 3
        internal const val FLAG_SUPPORTS_TOUCH = 1 shl 6
        internal const val FLAG_ROTATES_WITH_CONTENT = 1 shl 7
        internal const val FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 shl 8
        internal const val FLAG_TRUSTED = 1 shl 10
        internal const val FLAG_OWN_DISPLAY_GROUP = 1 shl 11
        internal const val FLAG_ALWAYS_UNLOCKED = 1 shl 12
        internal const val FLAG_TOUCH_FEEDBACK_DISABLED = 1 shl 13
        internal const val FLAG_OWN_FOCUS = 1 shl 14
        internal const val FLAG_STEAL_TOP_FOCUS_DISABLED = 1 shl 16

        /**
         * Flags for creating the virtual display. When [trusted] is false, the few that depend on a trusted display are dropped: on some systems shell lacks
         * ADD_TRUSTED_DISPLAY, and with TRUSTED set the system refuses with a SecurityException; OWN_DISPLAY_GROUP, ALWAYS_UNLOCKED
         * and OWN_FOCUS/STEAL_TOP_FOCUS_DISABLED are likewise only available to trusted displays. The rest don't depend on trust and stay as before.
         */
        internal fun displayFlags(sdk: Int, trusted: Boolean): Int {
            var flags = FLAG_PUBLIC or FLAG_OWN_CONTENT_ONLY or FLAG_SUPPORTS_TOUCH or
                FLAG_ROTATES_WITH_CONTENT or FLAG_DESTROY_CONTENT_ON_REMOVAL
            if (sdk >= Build.VERSION_CODES.TIRAMISU) {
                flags = flags or FLAG_TOUCH_FEEDBACK_DISABLED
                if (trusted) flags = flags or FLAG_TRUSTED or FLAG_OWN_DISPLAY_GROUP or FLAG_ALWAYS_UNLOCKED
            }
            // With only OWN_FOCUS, launching an app on the virtual display or the app opening a new page itself makes it the "top focused display",
            // and the main screen's focused window is cleared as a result; STEAL_TOP_FOCUS_DISABLED (needs OWN_FOCUS and TRUSTED as well) keeps it from taking the main screen's focus
            if (sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && trusted) {
                flags = flags or FLAG_OWN_FOCUS or FLAG_STEAL_TOP_FOCUS_DISABLED
            }
            return flags
        }

        /**
         * Injection mode. Keys wait until the system decides where they go (WAIT_FOR_RESULT): when no window on the display can take keys, the injection reports failure, so the caller falls back to the shell command
         * or reports the action as failed, instead of "sent means succeeded"; it only waits for dispatch, not for the app to finish handling, and at most until the system's own injection timeout.
         * Touches still don't wait (ASYNC): a stroke has to be sent point by point on time, and waiting for dispatch would upset the pacing. [waitForFinish] (unlock input on the main screen) waits for the app to finish handling.
         */
        internal fun injectMode(key: Boolean, waitForFinish: Boolean): Int = when {
            waitForFinish -> INJECT_MODE_WAIT_FOR_FINISH
            key -> INJECT_MODE_WAIT_FOR_RESULT
            else -> INJECT_MODE_ASYNC
        }

        /**
         * A down/up pair: [fallback] (shell command) is only taken when the down itself failed to inject; falling back after the down was delivered would cause an extra full tap/key press,
         * so in that case only the up is resent (retried once on failure).
         */
        internal inline fun sendPair(down: () -> Boolean, up: () -> Boolean, fallback: () -> Boolean): Boolean {
            if (!down()) return fallback()
            return up() || up()
        }

        /**
         * Whether there is a target uid for targeted injection. The targeted injection overload (`injectInputEvent(event, mode, targetUid)`) exists only from Android 13;
         * earlier versions can only use untargeted injection. A missing package name or a negative uid (not installed) also counts as not targetable.
         */
        internal fun resolveTargetUid(sdkInt: Int, packageName: String?, userId: Int, uidLookup: (String, Int) -> Int): Int? =
            if (sdkInt < 33 || packageName == null) null else uidLookup(packageName, userId).takeIf { it >= 0 }

        /** Only a missing permission (SecurityException, such as shell lacking ADD_TRUSTED_DISPLAY) is worth a retry without the trusted flag; other failures are reported as before. */
        internal fun retryWithoutTrust(t: Throwable): Boolean = t is SecurityException

        /** The system rejected the injection for a missing permission: with reflective calls the SecurityException is wrapped in InvocationTargetException, so walk the cause chain. */
        internal fun deniedByPermission(t: Throwable): Boolean = generateSequence(t) { it.cause }.any { it is SecurityException }

        // WindowManager.DISPLAY_IME_POLICY_LOCAL = 0, _FALLBACK_DISPLAY = 1, _HIDE = 2.
        // Tested LOCAL on a real device (Android 14): after focusing an input field on the virtual display the IME window appears on the virtual display, main-screen focus is unchanged, HIDE is not needed.
        internal const val IME_POLICY = 0

        // SystemUI convention: a clipboard entry from shell that carries this does not show the "Copied" overlay (otherwise it would pop up on the user's main screen)
        internal const val EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE" // ClipDescription.EXTRA_IS_SENSITIVE(API 33)
        internal const val EXTRA_SUPPRESS_CLIPBOARD_OVERLAY = "com.android.systemui.SUPPRESS_CLIPBOARD_OVERLAY"

        /**
         * Whether a task (packages of its pages [taskPackages], owning user [taskUser], null when unreadable) is the copy of [packageName] in user [userId].
         * When [userId] is null any copy counts; when the task's user can't be read it counts as a match (better to treat it as in use than risk disturbing the user).
         */
        internal fun sameCopy(taskPackages: Collection<String>, taskUser: Int?, packageName: String, userId: Int?): Boolean =
            packageName in taskPackages && (userId == null || taskUser == null || taskUser == userId)

        /** Parses `appops get <pkg> PLAY_AUDIO`: "PLAY_AUDIO: ignore; time=..." -> "ignore"; not set -> "default". */
        internal fun parsePlayAudioMode(output: String): String = AudioMuteLedger.parseSetMode(output) ?: "default"
    }
}
