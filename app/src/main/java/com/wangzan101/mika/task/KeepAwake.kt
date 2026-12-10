// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import android.content.Context
import android.os.PowerManager
import com.wangzan101.mika.core.agent.TaskState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

interface WakeLockPort {
    fun acquire()
    fun release()
}

/**
 * Keeps the screen from turning off while a task runs: holds a screen wake lock, without changing any system setting or the brightness.
 * With the screen off, the system drops injected touches and then locks, so the screen must not turn off by itself while the agent works;
 * but when the user isn't operating, the screen doesn't need to stay fully bright, and dims at the system timeout as usual (see [ScreenWakeLock]).
 *
 * Held only while Running (including waiting for another task to finish with some app) and while queued behind other tasks for a virtual display. While waiting for a takeover/answer/continue/unlock, the screen doesn't need to stay on for the agent,
 * so it is kept for [GRACE_MS] more (the user is most likely about to deal with it; don't let the screen go off in front of them) and then released, and held again when the task runs on.
 * Released immediately on end, failure or cancel. The lock goes with the process: if Mika exits abnormally the system reclaims it, so no persisted recovery is needed.
 * The user can still turn the screen off with the power button (ACQUIRE_CAUSES_WAKEUP is not set); the gate then makes the task wait for unlock.
 *
 * The task's CPU lock ([CpuWakeLock]) uses the same rules, only with keepThroughEnd: held from the start of the run until the task's finish (result delivered, ledger recorded);
 * while waiting for you it is likewise released after the grace period, so a task waiting for an answer doesn't hold the CPU all night.
 */
class KeepAwake(
    private val lock: WakeLockPort,
    private val scope: CoroutineScope,
    /** Keep holding even in a terminal state (and in Idle before the run starts) until [close]: the CPU lock must last until the result is delivered and the schedule ledger is recorded; the screen wake lock doesn't need to. */
    private val keepThroughEnd: Boolean = false,
) {
    private var held = false
    private var pendingRelease: Job? = null
    private var closed = false

    @Synchronized
    fun onState(state: TaskState) {
        if (closed) return
        when (state) {
            is TaskState.Running -> hold()
            // Queued behind other tasks for a virtual display: still working and doesn't need you, so keep holding;
            // if released after the grace period, the moment that other task ends and drops its share, the screen could go off right then, and creating the display and starting work could only wait for unlock.
            // Waiting for a phone seat doesn't count: no telling how long it takes (the seat holder may be waiting for your reply), so don't keep the screen on for another task; once the seat is taken, a screen-off goes through the normal unlock
            is TaskState.Held -> if (state.reason.queued) hold() else releaseLater()
            TaskState.Idle, is TaskState.Succeeded, is TaskState.Failed, TaskState.Cancelled -> if (keepThroughEnd) hold() else release()
            else -> releaseLater()
        }
    }

    private fun hold() {
        pendingRelease?.cancel()
        pendingRelease = null
        if (!held) {
            lock.acquire()
            held = true
        }
    }

    private fun releaseLater() {
        if (held && pendingRelease == null) {
            pendingRelease = scope.launch {
                delay(GRACE_MS)
                synchronized(this@KeepAwake) {
                    pendingRelease = null
                    release()
                }
            }
        }
    }

    @Synchronized
    fun release() {
        pendingRelease?.cancel()
        pendingRelease = null
        if (held) {
            lock.release()
            held = false
        }
    }

    /** Task ended: release and ignore any state arriving afterwards (a late publish from a side coroutine must not take the lock again). */
    @Synchronized
    fun close() {
        closed = true
        release()
    }

    companion object {
        const val GRACE_MS = 30_000L
    }
}

/**
 * Several tasks share one screen wake lock: each task takes a [lease]; acquired when the first one holds, released when the last one lets go.
 * Each lease tracks whether it holds, so repeated acquires or releases aren't counted twice.
 */
class SharedWakeLock(private val lock: WakeLockPort) {
    private var count = 0

    fun lease(): WakeLockPort = object : WakeLockPort {
        private var held = false

        override fun acquire() {
            synchronized(this@SharedWakeLock) {
                if (held) return
                held = true
                if (count++ == 0) lock.acquire()
            }
        }

        override fun release() {
            synchronized(this@SharedWakeLock) {
                if (!held) return
                held = false
                if (--count == 0) lock.release()
            }
        }
    }
}

/**
 * The screen wake lock uses SCREEN_DIM_WAKE_LOCK: the screen stays on and the system dims it as usual when the user hasn't touched the phone for a while,
 * and a touch brings back the original brightness. It does not change the system brightness or turn it up. While dimmed, the screen is still on and interactive,
 * and injected touches still arrive; the agent operates on a separate virtual display, whose input isn't affected by the main screen's brightness either.
 * This kind of lock is deprecated (the window flag FLAG_KEEP_SCREEN_ON is recommended), but Mika has no window of its own when running tasks in the background,
 * and this kind of lock held by a foreground service still works.
 */
class ScreenWakeLock(context: Context) : WakeLockPort {
    private val lock = context.getSystemService(PowerManager::class.java)
        .newWakeLock(LEVEL, "Mika:task")
        .apply { setReferenceCounted(false) }

    override fun acquire() = lock.acquire(MAX_HOLD_MS)
    override fun release() { if (lock.isHeld) lock.release() }

    companion object {
        /** Keep the screen on but let the system dim it at the timeout. */
        @Suppress("DEPRECATION")
        const val LEVEL = PowerManager.SCREEN_DIM_WAKE_LOCK

        /** Last-resort cap in case some path forgets to release; normally released by the task state. */
        private const val MAX_HOLD_MS = 6 * 60 * 60 * 1000L
    }
}

/**
 * CPU wake lock (PARTIAL_WAKE_LOCK): keeps the task's networking and inference going with the screen off and in Doze, without turning the screen on.
 * Like the screen wake lock, [SharedWakeLock] splits it so each task holds its own share, taken and released by task state (see keepThroughEnd of [KeepAwake]);
 * [MAX_HOLD_MS] is only a last resort for a missed release.
 */
class CpuWakeLock(context: Context, tag: String) : WakeLockPort {
    private val lock = context.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, tag)
        .apply { setReferenceCounted(false) }

    override fun acquire() = lock.acquire(MAX_HOLD_MS)
    override fun release() { if (lock.isHeld) lock.release() }

    companion object {
        private const val MAX_HOLD_MS = 6 * 60 * 60 * 1000L
    }
}

/**
 * CPU wakeup between a scheduled fire and the task service taking over. Once the alarm broadcast ends, the system no longer keeps the CPU up for the app,
 * while the foreground service's onStartCommand and the task getting its own CPU lock both come after that: the dispatcher ([TaskService.startTrigger]) takes it first,
 * and the service releases it once it has handled this start (run started, queued, or not started because of pause/quit); if the service doesn't come up, it is released automatically after [HANDOFF_MS].
 * Only this one dispatch window needs covering, so there is one lock per process with no counting: two fires in a row just push the deadline later.
 */
internal object TriggerHandoffWake {
    private var lock: PowerManager.WakeLock? = null

    @Synchronized fun hold(context: Context) {
        val l = lock ?: context.applicationContext.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Mika:trigger-handoff")
            .apply { setReferenceCounted(false) }.also { lock = it }
        l.acquire(HANDOFF_MS)
    }

    @Synchronized fun release() { lock?.takeIf { it.isHeld }?.release() }

    const val HANDOFF_MS = 60_000L
}
