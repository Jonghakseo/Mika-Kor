// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import android.content.pm.ApplicationInfo
import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.KeyEvent
import android.view.MotionEvent
import android.webkit.MimeTypeMap
import com.wangzan101.mika.cap.phone.a11y.AndroidScreen
import com.wangzan101.mika.cap.phone.a11y.AppCopyReader
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.cap.phone.display.AgentDisplay
import com.wangzan101.mika.cap.phone.display.LazyAgentDisplay
import com.wangzan101.mika.cap.phone.display.PipInput
import com.wangzan101.mika.cap.phone.shell.AppAudioKey
import com.wangzan101.mika.cap.sandbox.AndroidSandbox
import com.wangzan101.mika.cap.sandbox.SandboxDirs
import com.wangzan101.mika.cap.sandbox.WorkspaceKey
import com.wangzan101.mika.cap.phone.display.scaleTouchToDisplay
import com.wangzan101.mika.core.agent.RunProgress
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.cap.sandbox.SandboxStatus
import com.wangzan101.mika.core.run.ManualControl
import com.wangzan101.mika.core.workspace.SandboxPaths
import com.wangzan101.mika.media.AudioShareExporter
import com.wangzan101.mika.media.ShareableFile
import com.wangzan101.mika.settings.FeatureFlags
import com.wangzan101.mika.shell.IMikaShell
import com.wangzan101.mika.takeover.Takeover
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The connected phone side: shell, accessibility service, virtual display, muting. */
internal class PhoneSide(
    val shell: IMikaShell, val a11y: ScreenAccessibility, val screen: AndroidScreen,
    val display: LazyAgentDisplay, val audio: AppMuter,
)

/** Small-view input and control switching share the same lock. Before switching, any unfinished gesture is cancelled using the most recently delivered touch point. */
internal class PipInputImpl(
    private val shell: IMikaShell,
    private val display: AgentDisplay,
    private val manualControl: ManualControl,
    private val beginControlFn: suspend (ManualControl.Session) -> Boolean,
    private val endControlFn: () -> Deferred<Unit>,
    private val releaseControlFn: (ManualControl.Session) -> Unit,
    private val targetReady: suspend () -> Boolean,
) : PipInput {
    private data class Touch(
        val downTime: Long,
        val eventTime: Long,
        val ids: IntArray,
        val xs: FloatArray,
        val ys: FloatArray,
    ) {
        fun withoutPointer(index: Int): Touch = copy(
            ids = ids.filterIndexed { i, _ -> i != index }.toIntArray(),
            xs = xs.filterIndexed { i, _ -> i != index }.toFloatArray(),
            ys = ys.filterIndexed { i, _ -> i != index }.toFloatArray(),
        )
    }

    // Read and modified only inside ManualControl's input lock.
    private var activeTouch: Touch? = null

    override val controlState: StateFlow<ManualControl.State> get() = manualControl.state
    override val controlVersion: Long get() = manualControl.version

    override suspend fun beginControl(session: ManualControl.Session): Boolean = beginControlFn(session)

    override fun endControl(): Deferred<Unit> = endControlFn()

    override fun releaseControl(session: ManualControl.Session) {
        session.cancel()
        releaseControlFn(session)
    }

    override fun onInteractiveChanged(interactive: Boolean) = display.setInteractiveQuality(interactive)

    override suspend fun injectTouch(
        version: Long,
        action: Int,
        downTime: Long,
        eventTime: Long,
        pointerIds: IntArray,
        normXs: FloatArray,
        normYs: FloatArray,
    ): Boolean = sendInput(version) {
        val count = pointerIds.size
        if (count == 0 || count != normXs.size || count != normYs.size) return@sendInput false
        val masked = action and MotionEvent.ACTION_MASK
        if (masked == MotionEvent.ACTION_DOWN) cancelActiveTouch()
        else if (activeTouch?.downTime != downTime) return@sendInput false
        val width = display.width
        val height = display.height
        val touch = Touch(
            downTime, eventTime, pointerIds,
            FloatArray(count) { scaleTouchToDisplay(normXs[it], width) },
            FloatArray(count) { scaleTouchToDisplay(normYs[it], height) },
        )
        if (!inject(action, touch)) {
            cancelActiveTouch()
            return@sendInput false
        }
        activeTouch = when (masked) {
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> null
            MotionEvent.ACTION_POINTER_UP -> touch.withoutPointer(
                (action and MotionEvent.ACTION_POINTER_INDEX_MASK) shr MotionEvent.ACTION_POINTER_INDEX_SHIFT,
            )
            else -> touch
        }
        true
    }

    override suspend fun cancelTouch(version: Long, downTime: Long) {
        manualControl.userInput {
            if (controlVersion == version && activeTouch?.downTime == downTime) cancelActiveTouch()
        }
    }

    /** The caller holds the input lock; this includes hand-back, resizing and closing the screen. */
    suspend fun cancelActiveTouch() {
        val touch = activeTouch ?: return
        activeTouch = null
        withContext(NonCancellable + Dispatchers.IO) {
            inject(MotionEvent.ACTION_CANCEL, touch.copy(eventTime = maxOf(touch.eventTime, SystemClock.uptimeMillis())))
        }
    }

    private fun inject(action: Int, touch: Touch): Boolean = runCatching {
        shell.injectTouchEvent(display.displayId, action, touch.downTime, touch.eventTime, touch.ids, touch.xs, touch.ys)
    }.getOrDefault(false)

    override suspend fun tap(version: Long, fx: Float, fy: Float) {
        sendInput(version) {
            shell.injectTap(
                display.displayId,
                scaleTouchToDisplay(fx, display.width).toInt(), scaleTouchToDisplay(fy, display.height).toInt(),
            )
        }
    }

    override suspend fun swipe(version: Long, points: List<Pair<Float, Float>>, durationMs: Long) {
        if (points.size < 2) {
            points.singleOrNull()?.let { (x, y) -> tap(version, x, y) }
            return
        }
        sendInput(version) {
            val width = display.width
            val height = display.height
            shell.injectStroke(
                display.displayId,
                IntArray(points.size) { scaleTouchToDisplay(points[it].first, width).toInt() },
                IntArray(points.size) { scaleTouchToDisplay(points[it].second, height).toInt() },
                LongArray(points.size) { durationMs * it / (points.size - 1) },
            )
        }
    }

    override suspend fun back(version: Long) {
        sendInput(version) {
            cancelActiveTouch()
            shell.injectKey(display.displayId, KeyEvent.KEYCODE_BACK)
        }
    }

    private suspend fun sendInput(version: Long, send: suspend () -> Boolean): Boolean = withContext(Dispatchers.IO) {
        val session = manualControl.currentSession ?: return@withContext false
        manualControl.userInput(session) {
            if (controlVersion != version) return@userInput false
            try {
                if (targetReady() && !session.isCancelled) send()
                else {
                    cancelActiveTouch()
                    false
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                cancelActiveTouch()
                false
            }
        } == true
    }
}

/**
 * Phone-side runtime: overlay sound, muting rules, target app watching, pausing on touches in the browser page, and a few small phone-side helpers.
 * The matching functions of the old TaskRun moved here as a whole; the transient TaskRun fields they need to read/write are injected via lambdas.
 */
internal class PhoneRuntime(
    private val service: TaskService,
    private val conversationId: String,
    private val scope: CoroutineScope,
    private val state: TaskRunState,
    private val publish: (TaskState) -> Unit,
    private val phone: () -> PhoneSide?,
    private val takeover: () -> Takeover?,
    private val gate: () -> TaskGate?,
    private val handoverRef: () -> Takeover?,
    private val sideScope: () -> CoroutineScope?,
    private val sandbox: () -> AndroidSandbox,
    private val setMuteFailedFor: (String?) -> Unit,
    private val workspaceKey: () -> WorkspaceKey = { WorkspaceKey.Conversation(conversationId) },
) {
    /** Sound toggle on the overlay: one tap mutes it when it has sound at this moment ([pipSoundOn]), one tap restores it when it is truly muted (repeated taps retry the real action); does nothing when there is no phone side or target app. */
    fun togglePipSound() {
        scope.launch(Dispatchers.IO) {
            val soundOn = pipSoundOn()
            val targetPkg = phone()?.screen?.target?.value?.packageName
            val handed = takeover()?.handedOverPackage
            Log.i(TAG, "togglePipSound soundOn=$soundOn target=$targetPkg handed=$handed unmuted=${phone()?.audio?.userUnmuted?.value}")
            if (soundOn) mutePipSound(takeover()) {
                val p = phone() ?: return@mutePipSound
                val target = p.screen.target.value ?: return@mutePipSound
                if (!p.audio.muteAgain(target.packageName, copyUser(target.userId))) {
                    Log.w(TAG, "could not mute again ${target.packageName} from pip")
                }
            } else restorePipSound(takeover()) {
                val p = phone() ?: return@restorePipSound
                val target = p.screen.target.value ?: return@restorePipSound
                if (!p.audio.unmute(target.packageName, copyUser(target.userId))) {
                    Log.w(TAG, "could not restore sound of ${target.packageName} from pip")
                }
            }
        }
    }

    /**
     * Whether the current target of the small view has sound at this moment: during a takeover look at the handed-over package, otherwise at the virtual display target; the key is taken the same way as in unmute/muteAgain.
     * Only a truly muted one ([AppMuter.silenced]: muted, and checked to be not playing) counts as silent; one the user restored, one that failed to mute, and one muted but still playing all count as having sound.
     */
    fun pipSoundOn(): Boolean {
        val p = phone() ?: return false
        val target = p.screen.target.value
        val pkg = takeover()?.handedOverPackage ?: target?.packageName ?: return false
        val user = target?.takeIf { it.packageName == pkg }?.let { copyUser(it.userId) }
        return AppAudioKey.of(pkg, user) !in p.audio.silenced.value
    }

    internal suspend fun shareWorkspaceAudio(path: String): ShareableFile? = withContext(Dispatchers.IO) {
        val trimmed = path.trim()
        val prefix = SandboxPaths.WORKSPACE + "/"
        if (!trimmed.startsWith(prefix)) return@withContext null
        val rel = trimmed.removePrefix(prefix)
        if (rel.isEmpty() || rel.split('/').any { it.isEmpty() || it == "." || it == ".." }) return@withContext null
        val dirs = SandboxDirs(service)
        val bytes = dirs.tree.shared {
            dirs.gate.openRead(dirs.workspace(workspaceKey()), rel).use { g ->
                if (g.size > 20L * 1024 * 1024) null else g.read(0, g.size.toInt())
            }
        } ?: return@withContext null
        val mime = MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(trimmed.substringAfterLast('.', "").lowercase())
            ?.takeIf { it.startsWith("audio/") } ?: "audio/wav"
        AudioShareExporter(service).save(bytes, mime, trimmed.substringAfterLast('/'))
    }

    /**
     * The muting rules for this task (see [AppMuter]): Mika itself is not muted; system packages without a home screen entry point are not muted (system UI, choosers and the like);
     * apps the user can see on the main screen are not muted; failures to mute are recorded, and the task progress notes that it may make sound.
     */
    fun appMuter(shell: IMikaShell, audio: AudioMute): AppMuter {
        val pm = service.packageManager
        val own = service.packageName
        fun system(pkg: String) = runCatching {
            pm.getApplicationInfo(pkg, 0).flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
        }.getOrElse { runCatching { shell.isSystemPackage(pkg) }.getOrDefault(false) }
        return AppMuter(
            audio,
            enabled = { FeatureFlags.get(service).muteTarget() },
            mutable = { pkg -> pkg != own && (runCatching { pm.getLaunchIntentForPackage(pkg) }.getOrNull() != null || !system(pkg)) },
            onMainScreen = { pkg, user -> runCatching { shell.visibleOnMainScreen(pkg, user ?: AppCopyReader.myUser) }.getOrDefault(true) },
            failed = { pkg ->
                setMuteFailedFor(pkg)
                publish(state._state.value)
            },
            audible = { displayId, keys -> runCatching { shell.audibleApps(displayId, keys.toTypedArray())?.toSet() }.getOrNull() },
        )
    }

    /** The user the task belongs to -> which copy muting applies to: null for the original copy (or when it can't be read), the user ID for a copy in another user. */
    fun copyUser(userId: Int): Int? = userId.takeIf { it >= 0 && it != AppCopyReader.myUser }

    /**
     * The system asks on the user's main screen which one to open (see [AndroidScreen.userPick]): stop here, the capsule asks the user to pick on the screen, and work continues automatically once picked;
     * if the picked app needs the user to handle it themselves, it stays on the main screen and the user is asked to tap Continue when done. Returns immediately when not waiting.
     */
    suspend fun awaitUserPick(screen: AndroidScreen, gate: TaskGate, setWaiting: (TaskState?) -> Unit) {
        val pick = screen.userPick.value ?: return
        setWaiting(TaskState.Held(TaskGate.userStep(TaskGate.pickCopy(pick.app))))
        val r = screen.awaitUserPick() as? AndroidScreen.PickResult.NeedsUser ?: return
        gate.pauseForUser(TaskGate.finishCopy(r.app), setWaiting)
        screen.afterUserStep(r)
    }

    /**
     * When the target app changes, mute it (it is usually muted before launch already; this catches the ones that failed), and watch whether the user moves it to the main screen.
     */
    fun watchTarget(p: PhoneSide, states: DeviceStateWatcher) {
        val side = sideScope() ?: return
        side.launch(Dispatchers.IO) {
            p.screen.foregroundApps().collect { t ->
                if (handoverRef()?.handedOver == true) return@collect
                // An app the user opened on the main screen from a notification or an icon landed on Mika's display (the system opens it there while focus is on that display): move it back to the user's main screen so the task is not pushed aside
                if (p.screen.openedByUser(t) && p.screen.sendToMain(t)) {
                    Log.i(TAG, "user-opened ${t.packageName} moved off Mika's display")
                    return@collect
                }
                p.audio.opened(t.packageName, copyUser(t.userId))
                delay(FOREGROUND_GAP_MS)
            }
        }
        // A muted app becomes visible on the user's main screen (opened by the user, moved there, opened from a notification): give its sound back whenever the window changes, whether the task is working or stopped
        side.launch(Dispatchers.IO) {
            p.a11y.windowChanges().conflate().collect {
                p.audio.releaseShownOnMain()
                delay(MAIN_CHECK_GAP_MS)
            }
        }
        side.launch(Dispatchers.IO) {
            val stage = takeover()?.stage ?: MutableStateFlow(Takeover.Stage.None)
            combine(p.screen.target, p.audio.silenced, stage) { _, _, _ -> }.collect {
                state._pipSoundOn.value = pipSoundOn()
            }
        }
        // Whether a muted app is really silent: if the system reports it still playing, say so truthfully and take the second path; the small view updates accordingly (see AppMuter.check)
        side.launch(Dispatchers.IO) {
            while (true) {
                delay(PLAYBACK_CHECK_MS)
                if (handoverRef()?.handedOver == true) continue
                p.audio.check(p.display.current?.displayId ?: -1)
            }
        }
        side.launch(Dispatchers.IO) {
            p.screen.target.filterNotNull().collectLatest { t ->
                state._appShown.value = true
                if (handoverRef()?.handedOver != true) p.audio.opened(t.packageName, copyUser(t.userId))
                val displayId = p.display.current?.displayId
                if (t.taskId >= 0 && displayId != null) {
                    states.taskMovedAway(displayId, t.taskId).collect {
                        if (handoverRef()?.handedOver == true) return@collect
                        gate()?.onTaskMovedAway()
                        publish(state._state.value)
                    }
                }
            }
        }
    }

    /**
     * The user touched, by hand, the page lent to this task in the browser page: if it is working, show paused right away and stop before the next tool that changes the screen;
     * it goes on after the user taps "Continue" (see [TaskGate.onUserOnPage]). Other states, such as waiting for the user's answer or a takeover, are left alone. Main thread.
     */
    fun userOnPage() {
        if (state._state.value !is TaskState.Running) return
        val g = gate() ?: return
        g.onUserOnPage()
        publish(state._state.value)
    }

    /** Title of the topmost window of this package on the main screen; windows are ordered top to bottom. */
    fun mainWindowTitle(a11y: ScreenAccessibility, packageName: String): String? = runCatching {
        a11y.windowsOn(Display.DEFAULT_DISPLAY).firstNotNullOfOrNull { w ->
            w.title?.toString()?.takeIf { it.isNotBlank() && w.root?.packageName?.toString() == packageName }
        }
    }.getOrNull()

    /** Writes the description of this sandbox step onto the task card (the note of the current step). */
    fun sandboxNote(text: String) {
        val s = state._state.value as? TaskState.Running ?: return
        publish(s.copy(note = text))
    }

    fun sandboxOnline() = (sandbox().status() as? SandboxStatus.Ready)?.network == true

    /**
     * While waiting for another task to release [app]: the outward progress reads "Waiting for another task to finish with [app]"; it is still Running, not paused and not needs you;
     * when the wait ends (released, timed out, stopped), the line from before the wait is put back. If it was not working before the wait (for example already stopped and needing you), nothing changes.
     */
    suspend fun <T> waitingForApp(app: String, wait: suspend () -> T): T {
        val before = state._state.value as? TaskState.Running ?: return wait()
        val waiting = before.copy(progress = RunProgress.WaitingForApp(app))
        publish(waiting)
        try {
            return wait()
        } finally {
            if (state._state.value == waiting) publish(before)
        }
    }

    @Suppress("DEPRECATION")
    fun mainScreenMetrics(): DisplayMetrics = DisplayMetrics().also {
        service.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(it)
    }

    private companion object {
        const val TAG = "MikaTask"
        /** Minimum gap between two re-reads of the foreground app on Mika's display. */
        const val FOREGROUND_GAP_MS = 300L
        /** After a window change, check once whether a muted app is on the main screen; at least this long between two checks. */
        const val MAIN_CHECK_GAP_MS = 500L
        /** Interval for checking whether a muted app is really silent; it only counts when it is playing on two checks in a row. */
        const val PLAYBACK_CHECK_MS = 3_000L
    }
}
