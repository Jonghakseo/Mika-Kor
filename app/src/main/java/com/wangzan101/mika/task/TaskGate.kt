// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.core.agent.GateReason
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.run.Attendance
import com.wangzan101.mika.core.safety.gate.TargetAppRestoreFailed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

/**
 * AgentLoop calls [pass] before every tool that changes the screen. Checked in order:
 * 1. The phone control helper is unavailable -> pause, wait until it recovers and the user taps "Continue";
 * 2. The task was moved to the main screen (the user opened this app on the main screen) -> pause, and move it back to the virtual display only after the user taps "Continue";
 *    Mika does not judge by itself whether the user is done, to avoid pulling the app away in front of the user. Unattended runs such as scheduled tasks have nobody waiting to tap "Continue":
 *    wait at most [resumeTimeoutMs] (see [resumeTimeoutFor]), and when it runs out, finish with [UnattendedPauseException];
 * 3. Screen off or locked -> scheduled tasks and separately authorized WeChat tasks try to wake/unlock, other tasks wait for unlocking; once the screen is on and unlocked, continue automatically.
 * These three are only checked when this step uses the phone (phone is true): steps on the web or in the sandbox don't need the helper, can't be moved to the main screen,
 * and don't touch the main screen (the web runs on the app's own private virtual display), so they start and continue as usual with the screen off or locked.
 * Also, when the user touches the page lent to the task in the browser page by hand ([onUserOnPage]) -> stop first whatever the screen, and continue after the user taps "Continue".
 * Steps that don't touch the UI (model reasoning, reading the screen) don't go through here and proceed as usual.
 */
class TaskGate(
    private val locked: StateFlow<Boolean>,
    private val shellAvailable: StateFlow<Boolean>,
    /** Re-read the system lock state synchronously before a write action, to avoid letting it through before the screen-off broadcast has been handled. */
    private val refreshLocked: (() -> Unit)? = null,
    /** Called when an unattended task hits the lock screen; returns the unlock status, and must refresh [locked] from the system state before returning. */
    private val unattendedUnlock: (suspend () -> String)? = null,
    /** The line shown to the user when unlocking fails; the parameter is the status code of the unlock flow (without credentials). */
    private val unlockFailureMessage: (String) -> String = { tr(R.string.trigger_unlock_failed) },
    /** Tasks with local authorization (unlock authorization stored on this phone): after an unlock failure, may switch to waiting for the user to unlock manually instead of finishing as failed. */
    private val recoverUnlockFailure: () -> Boolean = { false },
    /** Reports once when switching to waiting for the user to unlock manually (with a status code that contains no credentials), so a reminder can be sent. */
    private val onRecoveryFailure: (String) -> Unit = {},
    /** The longest wait for "Continue" (see [resumeTimeoutFor]); null means no limit. */
    private val resumeTimeoutMs: Long? = null,
    private val moveBack: suspend () -> Boolean,
) {
    private val movedAway = MutableStateFlow(false)
    private val userOnPage = MutableStateFlow(false)
    private val resumes = MutableStateFlow(0)
    /** Whether the task has done at least one step (passed the gate once): the unlock at the start does not count as "locked midway". */
    private var hasPassed = false
    /** The tap count at the moment the move-away was found: any "Continue" tapped after that counts, even if the agent has not reached the gate yet. */
    @Volatile private var resumesAtMove = 0

    fun onTaskMovedAway() {
        if (!movedAway.value) resumesAtMove = resumes.value
        movedAway.value = true
    }

    /** Found moved away and not yet moved back: the task service shows paused right away based on this, without waiting for the next tool that changes the screen. */
    val movedAwayPending: Boolean get() = movedAway.value

    /**
     * The user touched, by hand, the page lent to the task in the browser page (they are operating it, so Mika can't act at the same time): stop before the next tool that changes the screen
     * and wait for the user to tap "Continue"; the task service shows paused right away based on this.
     */
    fun onUserOnPage() { userOnPage.value = true }

    /** The user is operating on the lent page and has not tapped "Continue" yet. */
    val userOnPagePending: Boolean get() = userOnPage.value

    /** The user tapped "Continue". Only applies to pauses that start after the tap or are in progress; the pause for the user operating on the page is lifted right away. */
    fun resume() {
        resumes.update { it + 1 }
        userOnPage.value = false
    }

    /**
     * Returns true when a screen-lock cycle happened during this wait (after the task started): the caller then discards actions prepared against the old screen
     * and re-reads the current screen first. The first unlock at the start does not count.
     */
    suspend fun pass(phone: () -> Boolean = { true }, setWaiting: (TaskState?) -> Unit): Boolean {
        var recoveredMidRun = false
        while (true) {
            refreshLocked?.invoke()
            val onPhone = phone()
            when {
                userOnPage.value -> {
                    setWaiting(TaskState.Held(paused(USER_ON_PAGE)))
                    userOnPage.first { !it }
                }
                onPhone && !shellAvailable.value -> {
                    pauseUntilResume(SHELL_DOWN, setWaiting)
                }
                onPhone && movedAway.value -> {
                    if (!pauseUntilResume(MOVED_AWAY, setWaiting, seen = resumesAtMove)) throw UnattendedPauseException(gaveUp())
                    try {
                        while (shellAvailable.value && !moveBack()) {
                            if (!pauseUntilResume(MOVE_BACK_FAILED, setWaiting)) throw UnattendedPauseException(gaveUp())
                        }
                    } catch (e: TargetAppRestoreFailed) {
                        movedAway.value = false
                        setWaiting(null)
                        throw e
                    }
                    if (shellAvailable.value) movedAway.value = false
                }
                onPhone && locked.value -> {
                    recoveredMidRun = recoveredMidRun || hasPassed
                    setWaiting(TaskState.Held(LOCKED))
                    if (unattendedUnlock == null) {
                        locked.first { !it }
                    } else {
                        val status = try { unattendedUnlock.invoke() }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { refreshLocked?.invoke(); "internal_error" }
                        // When unattended it can't wait forever for the user to unlock; only the refreshed system state counts, not the flow claiming success.
                        if (locked.value) {
                            // A local-authorization task that has already started is not killed and credentials are not injected again: switch to waiting for the user to unlock manually
                            if (!hasPassed || !recoverUnlockFailure()) throw UnattendedLockException(unlockFailureMessage(status), status)
                            onRecoveryFailure(status)
                            locked.first { !it }
                        }
                    }
                }
                else -> {
                    hasPassed = true
                    setWaiting(null)
                    return recoveredMidRun
                }
            }
        }
    }

    /** The user has to handle a step on the phone by hand and tap "Continue" when done (counts as "Needs you" in the UI). */
    suspend fun pauseForUser(why: String, setWaiting: (TaskState?) -> Unit) {
        val seen = resumes.value
        setWaiting(TaskState.Held(GateReason("paused", why, resumable = true, needsYou = true)))
        resumes.first { it != seen }
    }

    /**
     * [seen]: only a "Continue" after this tap count counts; defaults to the current value (recorded before showing the pause, so a tap right after it shows counts too).
     * Returns false when nobody tapped "Continue" before the limit (only runs with a limit set do this, see [resumeTimeoutFor]).
     */
    private suspend fun pauseUntilResume(why: String, setWaiting: (TaskState?) -> Unit, seen: Int = resumes.value): Boolean {
        setWaiting(TaskState.Held(paused(why)))
        suspend fun continued() = resumes.first { it != seen }
        val limit = resumeTimeoutMs ?: run { continued(); return true }
        return withTimeoutOrNull(limit) { continued() } != null
    }

    /** The reason when the limit is reached; the minutes are computed from this run's limit (less than a minute counts as one minute). */
    private fun gaveUp() = tr(R.string.gate_moved_away_gave_up, ((resumeTimeoutMs ?: 0L) + 59_999) / 60_000)

    companion object {
        /** Screen locked or off: continue automatically after unlocking (recorded as waiting_unlock in the run record). */
        val LOCKED = GateReason("waiting_unlock")

        /** Paused; continues only after the user taps "Continue" (recorded as paused in the run record, with the reason). */
        fun paused(why: String) = GateReason("paused", why, resumable = true)

        /** Waiting for the user to do something on the phone (for example pick one in a system chooser); continues automatically when done (recorded as waiting_user in the run record). */
        fun userStep(why: String) = GateReason("waiting_user", why, needsYou = true)

        /** The line asking the user to pick when the system asks on the user's screen which one to open [app] with; no name is given when it can't be read. */
        fun pickCopy(app: String?) = app?.let { tr(R.string.gate_pick_app, it) } ?: tr(R.string.gate_pick_system)

        /** The line used when the picked [app] needs the user to handle it by hand. */
        fun finishCopy(app: String?) = app?.let { tr(R.string.gate_finish_app, it) } ?: tr(R.string.gate_finish_unknown)

        val MOVED_AWAY: String get() = tr(R.string.gate_moved_away)
        val MOVE_BACK_FAILED: String get() = tr(R.string.gate_move_back_failed)
        val SHELL_DOWN: String get() = tr(R.string.gate_shell_down)
        /** The reason for the pause when the user operates by hand on the page lent to the task in the browser page (the UI recognizes this kind of pause by it). */
        val USER_ON_PAGE: String get() = tr(R.string.gate_user_on_page)

        /** How long an unattended run waits at most for the user to tap "Continue". */
        const val UNATTENDED_RESUME_TIMEOUT_MS = 10 * 60_000L

        /** Only unattended runs (scheduled tasks, subtasks) have a limit on waiting for "Continue"; runs with the user present or only reachable have none. */
        fun resumeTimeoutFor(attendance: Attendance): Long? =
            if (attendance == Attendance.Unattended) UNATTENDED_RESUME_TIMEOUT_MS else null
    }
}

/** An unattended run stopped to wait for the user, and nobody came before the limit; the task service turns this into a failed terminal state with a result. */
internal class UnattendedPauseException(message: String) : Exception(message)

/** An unattended task can't get past the system lock screen; keeps a status code without credentials, which the task service turns into a failed terminal state with a result notification. */
internal class UnattendedLockException(message: String, val status: String) : Exception("$message [$status]")
