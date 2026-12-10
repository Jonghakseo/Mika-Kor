// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.takeover

import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.safety.gate.TargetAppRestoreFailed
import com.wangzan101.mika.core.tool.HandBack
import com.wangzan101.mika.core.tool.HandBackOutcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Device capabilities and agent actions a takeover needs; implemented by the task service for the current task. -1 when the task ID is invalid. */
interface TakeoverPort {
    /** The top task on the agent's virtual display. */
    suspend fun agentTopTask(): Int
    /** The task and package opened by launch_app. */
    suspend fun targetTask(): Int
    fun targetPackage(): String?
    suspend fun packageOf(taskId: Int): String?
    /** The display the task is on; -1 when the task is gone (the page finished and closed itself). */
    suspend fun displayOf(taskId: Int): Int
    suspend fun moveToMain(taskId: Int): Boolean
    suspend fun moveBack(taskId: Int): Boolean
    /** Move back to the target app. If the old task has disappeared, restore the same copy of the app; throws [TargetAppRestoreFailed] if that fails. */
    suspend fun restoreTarget(): Boolean
    /** Turn the app's sound on or off. */
    fun setSound(packageName: String, on: Boolean)
    /** The user explicitly restores sound; the implementation must also update this task's auto-mute rules. */
    fun unmute(packageName: String) = setSound(packageName, true)
    /** The user explicitly mutes again; the implementation skips the auto-mute judgment (explicit intent wins) and also updates this task's auto-mute rules. */
    fun muteAgain(packageName: String) = setSound(packageName, false)
    /** Start counting the user's actions on this package on the main screen; called when the app is handed to the user. */
    fun watchInput(packageName: String)
    /** The actions counted so far and the current page; null when not counting. */
    suspend fun handoverActivity(): HandoverActivity?
    fun stopWatching()
    /** Hand the takeover outcome back to the agent loop. */
    suspend fun resume(result: HandBack)
    fun cancel()

    /**
     * When the current UI is a web page, bring the current tab (the same page) to the main screen for the user: true on success, false on failure; null when it isn't a web UI, which takes the old path of moving the task.
     * [key] is the ID of this wait; the buttons on the web takeover UI carry it.
     */
    suspend fun showWeb(reason: String, key: Int): Boolean? = null

    /** Put the web tab back in the background and return the action count and page title from the takeover; when [loggedIn], record the current site as "the user has signed in". */
    suspend fun returnWeb(loggedIn: Boolean): HandoverActivity? = null

    /** The web UI on the main screen is occupied right now (website sign-in in settings is open): when [showWeb] fails, this is used to tell the user "finish that first" instead of "move failed". */
    fun webBusy(): Boolean = false
}

/**
 * The main screen hands only one app to the user at a time: when several tasks request a takeover at once they queue in order, and only the first can use "I'll handle it".
 * The queue holds each task's [Takeover]; [changes] changes on every enqueue and dequeue, and the task service redraws the notification from it.
 * Those further back don't count toward the wait limit; timing starts only once they reach the front (see [Takeover.reachedFront]).
 */
class TakeoverQueue {
    private val waiting = mutableListOf<Takeover>()
    private val _changes = MutableStateFlow(0)
    val changes: StateFlow<Int> = _changes.asStateFlow()

    @Synchronized fun join(owner: Takeover) {
        if (waiting.none { it === owner }) { waiting += owner; _changes.value++ }
    }

    fun leave(owner: Takeover) {
        val front = synchronized(this) {
            val wasFirst = waiting.firstOrNull() === owner
            if (!waiting.removeAll { it === owner }) return
            _changes.value++
            waiting.firstOrNull()?.takeIf { wasFirst }
        }
        front?.reachedFront()
    }

    /** Something not in the queue (not waiting for a takeover) also counts as first: it doesn't block others and isn't blocked by them. */
    @Synchronized fun isFirst(owner: Any): Boolean = waiting.indexOfFirst { it === owner } <= 0

    /** How many tasks ahead of [owner] are waiting for the user; -1 when it is not in the queue. */
    @Synchronized fun ahead(owner: Any): Int = waiting.indexOfFirst { it === owner }

    /** How many tasks behind [owner] are waiting for the user. */
    @Synchronized fun behind(owner: Any): Int {
        val i = waiting.indexOfFirst { it === owner }
        return if (i < 0) 0 else waiting.size - 1 - i
    }
}

/**
 * Takeover state machine: the agent requests a takeover -> waiting -> "I'll handle it" moves the top task of the virtual display to the main screen ->
 * "Done"/"I did it myself" moves it back and hands back to the agent; "Skip" hands back without handling it (if the app is on the main screen, it is moved back first);
 * "Cancel task" is available at any time, and on cancel the app stays where it is.
 * When nobody taps "I'll handle it", the task and its state are kept and a reminder goes out every [TAKEOVER_WAIT_TIMEOUT_MS]; the wait never turns into a failure;
 * once taken over, timing stops. Timers run on [scope], and [now] measures how long the user held it; tests swap in virtual time.
 * When [queue] is given, it queues with other tasks' takeovers, and those further back can't use "I'll handle it".
 */
class Takeover(
    private val port: TakeoverPort,
    private val scope: CoroutineScope,
    private val queue: TakeoverQueue? = null,
    private val remind: () -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
) {
    enum class Stage { None, Waiting, HandedOver }
    enum class Problem { MoveToMainFailed, MoveBackFailed, WebBusy }

    private val _stage = MutableStateFlow(Stage.None)
    val stage: StateFlow<Stage> = _stage.asStateFlow()
    private val _problem = MutableStateFlow<Problem?>(null)
    /** The reason the last move failed; cleared after the next success. */
    val problem: StateFlow<Problem?> = _problem.asStateFlow()

    /** The app is in the user's hands (main screen): its absence from the virtual display is intentional and does not count as "taken away by the user". */
    val handedOver: Boolean get() = _stage.value == Stage.HandedOver

    private val mutex = Mutex()
    /** The current wait, and the one already handed back; when the same state is published again before the loop moves on, it must not enter waiting again. */
    @Volatile private var current: TaskState.WaitingTakeover? = null
    @Volatile private var answered: TaskState.WaitingTakeover? = null
    /** The wait's sequence number; notification buttons carry it, and a tap left over from a previous wait doesn't count. */
    @Volatile var waitKey = 0
        private set
    /** What was handed to the user is a web tab (not a task moved to the main screen). */
    private var handedWeb = false
    /** The task moved to the main screen and its package. */
    private var handed = -1
    private var handedPackage: String? = null
    private var handedAt = 0L
    private var timer: Job? = null

    fun onState(state: TaskState) {
        when (state) {
            is TaskState.WaitingTakeover -> if (state !== answered && _stage.value == Stage.None) {
                current = state
                queue?.join(this)
                waitKey++
                _problem.value = null
                _stage.value = Stage.Waiting
                // When queued behind another task's takeover, don't start timing yet: the user has no time to look at it yet
                if (queue == null || queue.isFirst(this)) armTimer(state)
            }
            // While waiting for a takeover the loop stays put and publishes no other state; any other state means it moved on after the hand-back, or the task ended
            else -> {
                stopTimer()
                if (_stage.value == Stage.HandedOver) port.stopWatching()
                current = null
                answered = null
                handedWeb = false
                queue?.leave(this)
                handed = -1
                handedPackage = null
                _stage.value = Stage.None
                _problem.value = null
            }
        }
    }

    /** "I'll handle it". */
    suspend fun handOver(key: Int? = null): Boolean = mutex.withLock {
        if (_stage.value != Stage.Waiting || !keyMatches(key)) return false
        if (queue != null && !queue.isFirst(this)) return false
        // Mark first, then move: a monitor polling for "moved away" may see it the moment the move completes
        _stage.value = Stage.HandedOver
        // Web UI: bring the same tab in front of the user, without moving the task or touching the sound
        when (port.showWeb(current?.reason ?: "other", waitKey)) {
            true -> {
                handedWeb = true
                stopTimer()
                handedAt = now()
                _problem.value = null
                return true
            }
            false -> {
                _stage.value = Stage.Waiting
                _problem.value = if (port.webBusy()) Problem.WebBusy else Problem.MoveToMainFailed
                return false
            }
            null -> Unit
        }
        // Move the top task of the virtual display: apps often open sign-in and payment pages in another task
        val id = port.agentTopTask().takeIf { it >= 0 } ?: port.targetTask()
        if (id >= 0) {
            if (!port.moveToMain(id)) {
                _stage.value = Stage.Waiting
                _problem.value = Problem.MoveToMainFailed
                return false
            }
            handed = id
            handedPackage = port.packageOf(id) ?: port.targetPackage()
        }
        stopTimer()
        handedAt = now()
        _problem.value = null
        handedPackage?.let {
            port.setSound(it, true)
            port.watchInput(it)
        }
        true
    }

    /** "Done": the agent first reads the screen to verify, then continues. */
    suspend fun handBack(key: Int? = null): Boolean = giveBack(HandBack(HandBackOutcome.complete), key)

    /** "I did it myself": the agent no longer operates; it only verifies the result and ends. */
    suspend fun finishedMyself(key: Int? = null): Boolean = giveBack(HandBack(HandBackOutcome.complete, userFinished = true), key)

    /**
     * Restoring sound from the overlay only takes over for an app really handed to the user; waiting for a takeover, a web takeover, or no target package all return false,
     * so the caller takes the normal phone audio path. true means this takeover path handled it, not that the shell write necessarily succeeded.
     */
    @Synchronized
    fun unmute(): Boolean {
        if (_stage.value != Stage.HandedOver || handedWeb) return false
        val packageName = handedPackage ?: return false
        port.unmute(packageName)
        return true
    }

    /** The overlay mutes the sound again; conditions and routing as in [unmute]. */
    @Synchronized
    fun muteBack(): Boolean {
        if (_stage.value != Stage.HandedOver || handedWeb) return false
        val packageName = handedPackage ?: return false
        port.muteAgain(packageName)
        return true
    }

    /** The package handed to the user (not a web page); null in all other states. The overlay's sound switch takes its key from this. */
    val handedOverPackage: String? get() = handedPackage.takeIf { _stage.value == Stage.HandedOver && !handedWeb }

    /** "Skip": not handled; tells the agent that no hand-back happened. If the app is on the main screen, move it back first; if that fails, leave it as it is. */
    suspend fun skip(key: Int? = null): Boolean = giveBack(HandBack(HandBackOutcome.skipped), key)

    /**
     * Pressing the system Back key on the web takeover UI = "set it aside for now": the tab goes back to the background and the task returns to waiting for a takeover (the notification stays, and "I'll handle it" can be tapped again),
     * and the wait resumes reminding at intervals. Only valid once taken over.
     */
    suspend fun putAside(key: Int? = null): Boolean = mutex.withLock {
        if (_stage.value != Stage.HandedOver || !handedWeb || !keyMatches(key)) return false
        port.returnWeb(loggedIn = false)
        handedWeb = false
        _stage.value = Stage.Waiting
        current?.let(::armTimer)
        true
    }

    /** "Cancel task": if the app is on the main screen it stays there, not pulled away from in front of the user; a web tab goes back to the background (the task's tabs are closed afterwards). */
    suspend fun cancel() = mutex.withLock {
        stopTimer()
        if (handedWeb) {
            port.returnWeb(loggedIn = false)
            handedWeb = false
        }
        if (_stage.value == Stage.HandedOver) port.stopWatching()
        handed = -1
        handedPackage = null
        _stage.value = Stage.None
        _problem.value = null
        queue?.leave(this)
        port.cancel()
    }

    /** Without a key (in-app button) it is always accepted; with one, it must be the current wait. */
    private fun keyMatches(key: Int?) = key == null || key == waitKey

    private suspend fun giveBack(result: HandBack, key: Int?): Boolean = mutex.withLock {
        if (!keyMatches(key)) false else giveBackLocked(result)
    }

    private suspend fun giveBackLocked(given: HandBack): Boolean {
        val from = _stage.value
        if (from == Stage.None) return false
        var result = given
        if (from == Stage.HandedOver && handedWeb) {
            // Handing back (Done or I did it myself) counts as the user having signed in on this site; Skip does not
            val done = result.outcome == HandBackOutcome.complete
            val activity = port.returnWeb(loggedIn = done)
            if (done) result = result.copy(durationMs = now() - handedAt, inputCount = activity?.inputCount, stoppedAt = activity?.stoppedAt, url = activity?.url)
            handedWeb = false
        } else if (from == Stage.HandedOver) {
            // Check which page it stopped on before moving back: after moving back it is no longer on the main screen
            if (result.outcome == HandBackOutcome.complete) {
                val activity = port.handoverActivity()
                result = result.copy(durationMs = now() - handedAt, inputCount = activity?.inputCount, stoppedAt = activity?.stoppedAt)
            }
            // Other pages handed out may have closed once finished; the launch_app target must be restored even if its task ID changed
            val target = port.targetTask()
            if (handed >= 0 && handed != target && port.displayOf(handed) == MAIN_DISPLAY && !port.moveBack(handed)) {
                _problem.value = Problem.MoveBackFailed
                return false
            }
            try {
                if (target >= 0 && !port.restoreTarget()) {
                    _problem.value = Problem.MoveBackFailed
                    return false
                }
            } catch (e: TargetAppRestoreFailed) {
                result = result.copy(appReturnFailure = e.message)
            }
            port.stopWatching()
            setOfNotNull(handedPackage, port.targetPackage()).forEach { port.setSound(it, false) }
            handed = -1
            handedPackage = null
        }
        stopTimer()
        _problem.value = null
        _stage.value = Stage.None
        answered = current
        queue?.leave(this)
        port.resume(result)
        return true
    }

    /** The takeovers ahead are done and it's this one's turn: remind at intervals from now on. */
    internal fun reachedFront() {
        val waiting = current
        if (_stage.value == Stage.Waiting && waiting != null && timer == null) armTimer(waiting)
    }

    private fun armTimer(state: TaskState.WaitingTakeover) {
        timer?.cancel()
        timer = scope.launch {
            while (true) {
                delay(TAKEOVER_WAIT_TIMEOUT_MS)
                val waiting = mutex.withLock {
                    // No more reminders once taken over, handed back, or replaced by the next wait.
                    _stage.value == Stage.Waiting && current === state
                }
                if (!waiting) break
                remind()
            }
        }
    }

    private fun stopTimer() {
        timer?.cancel()
        timer = null
    }

    companion object {
        private const val MAIN_DISPLAY = 0
        /** Interval between repeated reminders while "I'll handle it" hasn't been tapped; no reminders after taking over, and the task never fails because of the wait. */
        const val TAKEOVER_WAIT_TIMEOUT_MS = 15 * 60_000L
    }
}
