// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.proactive

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Proactive's own lock state: so the phone is not woken up for this feature while the screen is off.
 *
 * The state is read from the system every time ([read]: whether the screen is on, whether the keyguard is showing); SCREEN_OFF / SCREEN_ON / USER_PRESENT broadcasts are only taken as
 * "time to look again", forwarded by [ProactiveRuntime] as a call to [refresh]. With the screen off it only waits for broadcasts and does nothing on a timer.
 * The only thing that needs polling is "screen on but keyguard still showing": some unlock paths send USER_PRESENT first and the keyguard goes away a bit later, with no broadcast after that
 * (see the note above [com.wangzan101.mika.task.LockState]). Only when this state is read and while watching (after [start])
 * does it read again every [POLL_MS]; once it reads anything else (screen off or unlocked) it stops polling. Whether to poll is decided by the pure function [shouldPoll].
 *
 * All methods must be called on the serial coroutine of [scope] (broadcasts are posted there first too), so no extra lock is added.
 */
internal class ProactiveLockWatch(private val read: () -> Reading, private val scope: CoroutineScope) {
    data class Reading(val interactive: Boolean, val keyguardLocked: Boolean) {
        val locked get() = !interactive || keyguardLocked
    }

    private var active = false
    private val _locked = MutableStateFlow(true)
    /** Screen off or locked; before [start] it has not been read and is treated as locked (better to read less). */
    val locked: StateFlow<Boolean> = _locked.asStateFlow()

    /** The running poll; exists only while "watching, screen on, keyguard still showing". Tests check it. */
    internal var pollJob: Job? = null
        private set

    /** Start watching: read once. */
    fun start() {
        active = true
        refresh()
    }

    /** Stop watching: stop the poll; afterwards [refresh] still reads, but no longer starts polling. */
    fun stop() {
        active = false
        cancelPoll()
    }

    /** Read once from the system, and from the reading decide whether to start or stop polling. */
    fun refresh() {
        val r = read()
        _locked.value = r.locked
        if (!shouldPoll(active, r)) cancelPoll()
        else if (pollJob?.isActive != true) pollJob = scope.launch { poll() }
    }

    /** When the poll itself reads that it should no longer poll, it exits directly instead of canceling itself through [refresh]. */
    private suspend fun poll() {
        while (true) {
            delay(POLL_MS)
            val r = read()
            _locked.value = r.locked
            if (!shouldPoll(active, r)) {
                pollJob = null
                return
            }
        }
    }

    private fun cancelPoll() {
        pollJob?.cancel()
        pollJob = null
    }

    companion object {
        const val POLL_MS = 500L

        /** Poll only while watching, with the screen on and the keyguard still showing; never poll with the screen off (wait for SCREEN_ON). */
        fun shouldPoll(active: Boolean, r: Reading): Boolean = active && r.interactive && r.keyguardLocked
    }
}
