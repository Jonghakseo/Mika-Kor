// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.view.Display
import com.wangzan101.mika.device.MainScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Device state: whether the main screen can't be operated (screen off or locked), and whether the user moved the agent's app task to the main screen.
 * With the screen off the system drops injected touches, so screen off is also treated as "locked".
 */
class DeviceStateWatcher(
    context: Context,
    private val topTaskId: (displayId: Int) -> Int,
) {
    private val appContext = context.applicationContext
    private val mainScreen = MainScreen(appContext)
    private val keyguard = appContext.getSystemService(KeyguardManager::class.java)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = LockState({ LockState.Reading(mainScreen.on, keyguard.isKeyguardLocked, keyguard.isDeviceLocked) }, scope)
    val locked: StateFlow<Boolean> = lock.locked

    // Broadcasts are used only as a signal to "take another look"; the state itself is read from the system every time, never inferred from broadcast order
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            lock.refresh()
        }
    }

    init {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            appContext.registerReceiver(receiver, filter)
        }
        lock.refresh() // Changes between before and after registration
    }

    /** When another display group (Mika's virtual display, a secondary display) is awake, the main screen turning off sends no SCREEN_OFF; watching the main screen's own state changes fills that gap. */
    private val unwatchMain = mainScreen.watch { lock.refresh() }

    /**
     * Poll the top tasks of both displays: if [taskId] is not on top of the virtual display but is on top of the main screen, the user moved it away.
     * Each "moved away" is emitted only once; if it is moved back and then away again, it is emitted again. When the query fails (shell disconnected), this round is skipped.
     */
    fun taskMovedAway(displayId: Int, taskId: Int): Flow<Unit> = flow {
        var away = false
        while (true) {
            val now = runCatching {
                isMovedAway(topTaskId(displayId), topTaskId(Display.DEFAULT_DISPLAY), taskId)
            }.getOrNull()
            if (now != null) {
                if (now && !away) emit(Unit)
                away = now
            }
            delay(POLL_MS)
        }
    }

    /** Re-read right after this process has finished waking/unlocking, without waiting for the next system broadcast. */
    fun refresh() = lock.refresh()

    fun close() {
        runCatching { appContext.unregisterReceiver(receiver) }
        unwatchMain()
        scope.cancel()
    }

    companion object {
        const val POLL_MS = 500L

        internal fun isMovedAway(agentTop: Int, mainTop: Int, taskId: Int) =
            taskId >= 0 && agentTop != taskId && mainTop == taskId
    }
}

/**
 * Whether the main screen can't be operated (screen off or locked). Re-read once whenever a broadcast arrives; but on unlock the system sends USER_PRESENT first,
 * and [android.app.KeyguardManager.isKeyguardLocked] only changes once the lock screen has really gone away, so at that moment it still reads "locked",
 * and no further broadcast comes. So as long as someone is watching this state and the last read was still "locked" (screen off is one kind of locked),
 * re-read every [DeviceStateWatcher.POLL_MS] until it reads unlocked. Re-read while the screen is off as well: SCREEN_ON / USER_PRESENT
 * are sometimes not sent on some ROMs, and if it waited only for broadcasts, nothing would trigger a re-read after the screen is turned on and unlocked, and the task would stay at "Waiting for you to unlock" forever (#638).
 * The polling criterion is [Reading.locked] (= screen off or deviceLocked), not keyguardLocked: on some ROMs the lock screen
 * goes away before the device unlock state does (keyguardLocked already false, deviceLocked still true); looking only at keyguardLocked would stop polling too early,
 * and the task would get stuck at "Waiting for you to unlock" (#590 / #627).
 */
internal class LockState(private val read: () -> Reading, scope: CoroutineScope) {
    data class Reading(val interactive: Boolean, val keyguardLocked: Boolean, val deviceLocked: Boolean) {
        /**
         * Locked is judged by [android.app.KeyguardManager.isDeviceLocked] (whether the device is really locked by PIN/pattern/password),
         * not [android.app.KeyguardManager.isKeyguardLocked]. The latter still reports true after unlocking on some ROMs (such as HyperOS),
         * leaving the task stuck at "Waiting for you to unlock" (#590). Swipe to unlock (no credentials) does not count as "locked"; the task can swipe it open itself.
         * [keyguardLocked] is still kept, only to judge whether the lock screen is still going away (whether to keep polling and re-reading).
         */
        val locked get() = !interactive || deviceLocked
    }

    @Volatile private var last = read()
    private val _locked = MutableStateFlow(last.locked)
    val locked: StateFlow<Boolean> = _locked.asStateFlow()

    fun refresh() {
        last = read()
        _locked.value = last.locked
    }

    init {
        scope.launch {
            _locked.subscriptionCount.map { it > 0 }.distinctUntilChanged().collectLatest { watched ->
                if (watched) {
                    refresh() // Re-read once right when the subscription starts, so a stale old value (a missed screen-on/unlock) doesn't live one more polling period
                    while (watched) {
                        delay(DeviceStateWatcher.POLL_MS)
                        if (last.locked) refresh()
                    }
                }
            }
        }
    }
}
