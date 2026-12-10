// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.setup

import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.cap.phone.PhoneServices
import com.wangzan101.mika.core.device.shell.BuiltinShellControl
import com.wangzan101.mika.core.device.shell.BuiltinShellFailure
import com.wangzan101.mika.core.device.shell.BuiltinShellStatus
import com.wangzan101.mika.core.device.shell.PairingCode
import com.wangzan101.mika.core.device.shell.PairingDiscovery
import com.wangzan101.mika.settings.MikaPause
import com.wangzan101.mika.settings.ui.PhoneSetupCopy
import com.wangzan101.mika.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The whole process of one pairing: find the pairing window, read the pairing code itself when accessibility is on ([PairingCodeReader]),
 * post a notification with an input field when it can't be read, hand the code to the built-in helper [control], show the result.
 * Lives with the process, not the UI (while the user looks at the pairing code in system Settings, Mika's UI is no longer in the foreground): [com.wangzan101.mika.cap.phone.PhoneServices] builds one instance.
 */
class PairingCoordinator(context: Context, private val control: BuiltinShellControl) {
    private val app = context.applicationContext
    /** Actions such as pairing, retrying and unpairing also run here: they must finish even when the UI is closed. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var watch: Job? = null
    private val deadline = SlidingDeadline(WINDOW_MS) { SystemClock.elapsedRealtime() }
    /** What the notification currently shows; check it before reminding again, and if it has already changed to something else (e.g. a code was just entered), don't post the old one again. */
    @Volatile private var shown: PairingNotice? = null
    private val _repairing = MutableStateFlow(false)
    /** The user tapped "Pair again" and the new pairing hasn't started yet: even if the helper is running, wait for the new pairing. */
    val repairing: StateFlow<Boolean> = _repairing
    /**
     * A code was entered and pairing hasn't started yet (from [submit] until [pair] changes the status to "Pairing"): during this time the notification is always "Pairing".
     * The notification no longer posts an error or input field based on the state before the code was entered, and tracking doesn't end at this point; see [PairingNotice.follow].
     */
    @Volatile private var submitted = false
    /** Tells apart a pairing actually done by this setup guide from an already paired helper reconnecting on its own. */
    @Volatile private var pairingAttempted = false

    fun startRepair() { _repairing.value = true }

    fun cancelRepair() { _repairing.value = false }

    /** Start one pairing: as soon as the status becomes "Pairing", end the wait for re-pairing (so the old running state doesn't get judged as done first) and the wait after a code was entered ([submitted]). */
    suspend fun pair(code: String, port: Int?) = coroutineScope {
        Log.i(TAG, "pairing with ${if (port != null) "port $port" else "the found port"}")
        pairingAttempted = true
        val job = launch(start = CoroutineStart.UNDISPATCHED) { control.startPairing(code, port) }
        _repairing.value = false
        submitted = false
        job.join()
        resumeDiscoveryAfterClosedWindow()
    }

    @Synchronized
    private fun resumeDiscoveryAfterClosedWindow() {
        if (watch?.isActive == true && !control.paused &&
            control.status.value == BuiltinShellStatus.Failed(BuiltinShellFailure.PairingWindowClosed) &&
            control.pairingDiscovery.value == PairingDiscovery.Idle
        ) {
            control.startDiscovery()
        }
    }

    /** Start watching the pairing; if already watching, restart the time limit [WINDOW_MS] from now without starting over (so the notification doesn't pop up from the beginning again). */
    fun begin() = begin(discover = true)

    @Synchronized
    private fun begin(discover: Boolean) {
        if (MikaPause.get(app).paused()) {
            end()
            return
        }
        deadline.extend()
        if (discover) control.startDiscovery()
        if (watch?.isActive == true) {
            Log.i(TAG, "already watching; deadline extended")
            return
        }
        Log.i(TAG, "watching for pairing (status ${control.status.value}, accessibility ${ScreenAccessibility.instance.value != null})")
        pairingAttempted = false
        watch = scope.launch {
            val reader = launch { PairingCodeReader.run(app, control, this@PairingCoordinator) }
            val notices = launch {
                // Each of the three is sent into combine by its own coroutine, and the order they arrive in is not necessarily the order they changed ("Pairing", changed first, may arrive later): always compute from the current values.
                // Read in the reverse order of writing: pair writes "Pairing" first, then clears repairing and submitted
                combine(control.status, control.pairingDiscovery, _repairing) { _, _, _ ->
                    val pending = submitted
                    val r = _repairing.value
                    val status = control.status.value
                    // Before the wrong-pairing-code status is published, the engine keeps the port that answered.
                    val discovery = control.pairingDiscovery.value
                    PairingNotice.follow(status, discovery, r, pending, paused = MikaPause.get(app).paused())
                }
                    .distinctUntilChanged()
                    .onEach { (notice, done) -> Log.i(TAG, "notice ${notice?.let { it::class.simpleName } ?: "none"} (discovery ${control.pairingDiscovery.value}, status ${control.status.value})${if (done) "; done" else ""}") }
                    .transformWhile { emit(it.first); !it.second }
                    // As soon as the state changes, drop pending pop-ups and reminders that aren't due yet
                    .collectLatest { notice ->
                        if (notice == null) return@collectLatest
                        post(notice)
                        if (notice == PairingNotice.Done && pairingAttempted) returnFromSettings()
                    }
            }
            if (!deadline.await(notices)) {
                Log.i(TAG, "stopped watching: no pairing within ${WINDOW_MS / 60_000} min")
                notices.cancel()
                cancelNotice()
            }
            reader.cancel()
            control.stopDiscovery()
        }
    }

    private suspend fun returnFromSettings(): Unit = withContext(Dispatchers.Main.immediate) {
        val service = ScreenAccessibility.instance.value ?: return@withContext
        if (!DeveloperOptionsNavigator.awaitSettingsAfterPairing(service)) return@withContext
        runCatching {
            service.startActivity(Intent(service, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { Log.w(TAG, "could not return to Mika after pairing", it) }
    }

    /** Post [notice]; if nobody responds, post it again after a while, a limited number of times. */
    private suspend fun post(notice: PairingNotice) {
        delay(PairingNotice.delayBefore(notice, autoRead = ScreenAccessibility.instance.value != null))
        show(notice)
        var sent = 0
        while (true) {
            delay(PairingNotice.realertAfter(notice, sent) ?: return)
            if (shown != notice) return
            show(notice)
            sent++
        }
    }

    private fun show(notice: PairingNotice) {
        Log.i(TAG, "show notification ${notice::class.simpleName}")
        shown = notice
        PairingNotifier.show(app, notice)
    }

    private fun cancelNotice() {
        shown = null
        PairingNotifier.cancel(app)
    }

    @Synchronized
    fun end(keepRepairing: Boolean = false) {
        if (watch?.isActive == true) Log.i(TAG, "stopped watching")
        watch?.cancel()
        watch = null
        if (!keepRepairing) _repairing.value = false
        control.stopDiscovery()
        cancelNotice()
    }

    /**
     * The code entered in the notification or the setup guide. If it isn't 6 digits, ask for re-entry in place without trying, and return null; if it is valid, switch to "Pairing" right away so the input field doesn't keep spinning,
     * and return this pairing (the notification side waits for it to finish before ending the broadcast; see [PairingCodeInput]).
     */
    fun submit(raw: String, port: Int?): Job? {
        val code = PairingCode.normalize(raw)
        if (code == null) {
            Log.i(TAG, "entered code is not 6 digits")
            show(PairingNotice.EnterCode(port, PhoneSetupCopy.NOTIFY_CODE_INVALID))
            return null
        }
        submitted = true
        begin(discover = false)
        show(PairingNotice.Working)
        return scope.launch { pair(code, port) }
    }

    private companion object {
        const val TAG = "MikaPairing"
        /** The pairing window stays open only for a limited time; if pairing hasn't succeeded this long after the last [begin], stop searching, and start again on the next [begin]. */
        const val WINDOW_MS = 10 * 60_000L
    }
}

/**
 * Where the notification input field lands. The system may freeze Mika in the background: it unfreezes it when the broadcast arrives, and may freeze it again right after the broadcast ends,
 * leaving pairing halfway. So end the broadcast only after pairing finishes (or at most [HOLD_MS]); during this time the process counts as handling a broadcast and isn't frozen as background.
 */
open class PairingCodeInput : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(PairingNotifier.KEY_CODE)?.toString() ?: return
        val port = intent.getIntExtra(PairingNotifier.EXTRA_PORT, -1).takeIf { it > 0 }
        val pairing = PhoneServices.of(context).pairing
        val job = pairing.submit(code, port) ?: return
        val pending = goAsync()
        pairing.scope.launch {
            try {
                withTimeoutOrNull(HOLD_MS) { job.join() }
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        /** A broadcast not finished within at least 10 seconds counts as unresponsive, so leave a margin. Enough to find the pairing port (5 seconds) and then pair; if the later connection is frozen, it is just a bit late, the pairing is already recorded. */
        const val HOLD_MS = 8_000L
    }
}
