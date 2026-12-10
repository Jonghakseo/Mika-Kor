// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.device.shell

import com.wangzan101.mika.core.device.adb.AdbConnectionException
import com.wangzan101.mika.core.device.adb.AdbKeyUnreadableException
import com.wangzan101.mika.core.device.adb.AdbPairingException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Platform capabilities the engine needs. Blocking calls all run on the IO dispatcher. */
interface BuiltinShellPlatform {
    fun paired(): Boolean
    fun setPaired(paired: Boolean)
    /** The Wireless debugging switch; null if it can't be read (doesn't block going ahead). */
    fun wirelessDebugging(): Boolean?
    fun wifiConnected(): Boolean
    suspend fun findPairingPorts(timeoutMs: Long): List<Int>
    /** Pairs with the pairing code; throws [AdbPairingException] on failure. */
    fun pair(port: Int, code: String)
    /** Connects to this phone's adbd and starts the helper (doesn't wait for the handoff); throws [AdbConnectionException] on failure, and [AdbKeyUnreadableException] when the stored key can't be read. */
    suspend fun launchHelper()
    /** Asks the running helper to undo its changes and exit; does nothing if there is none. */
    fun stopHelper()
    /** Deletes the pairing key and the handoff nonces; also turns off "Start the phone helper with root" (unpairing means stopping phone control, so the watchdog no longer brings the helper back through su). */
    fun forget()
    /** A helper was accepted while not paired (a computer started it over USB): when it stops, tell the user how to start it again instead of treating it as never set up. Persisted. */
    fun usbStarted(): Boolean
    fun setUsbStarted(on: Boolean)
    /** Whether "Start the phone helper with root" is usable right now (the user's switch, whether su exists, su's last answer); by default this path doesn't exist. */
    fun rootStart(): RootStart = RootStart.Off
    /**
     * Starts the helper as shell through su (doesn't wait for the handoff) and returns su's answer: with [SuAnswer.Granted] the helper is already starting and the engine waits for the handoff;
     * null when su can no longer be found on the phone. Throws on failure (treated as an unknown cause).
     */
    suspend fun launchHelperAsRoot(): SuAnswer? = null
    /** Records su's answer, persisted; null forgets the previous refusal (the user tapped Retry). */
    fun setRootAnswer(answer: SuAnswer?) {}
    /** The user explicitly tapped Retry after a root failure. Returns true when the platform has started an asynchronous authorization and will notify the engine when it completes. */
    fun requestRootStart(): Boolean = false
    /** The currently selected start channel; defaults to [ShellTransport.Auto]. */
    fun transport(): ShellTransport = ShellTransport.Auto
    /** Persists and updates the start channel choice. */
    fun setTransport(transport: ShellTransport) {}
    /** Shizuku's current install, running and authorization state; unavailable by default. */
    fun shizukuState(): ShizukuPlatformState = ShizukuPlatformState.Unavailable
    /** Starts the helper through Shizuku (doesn't wait for the handoff); returns null on success, the specific cause on failure. */
    suspend fun launchHelperViaShizuku(): BuiltinShellFailure? = BuiltinShellFailure.ShizukuNotRunning
    /** Mika's key has been trusted on this phone's `adb tcpip` port (the user tapped "Allow USB debugging?"): while the port is open Mika can start the helper itself. Persisted. */
    fun localPortAuthorized(): Boolean = false
    fun setLocalPortAuthorized(on: Boolean) {}
    /** Starts the helper through this phone's `adb tcpip` port (doesn't wait for the handoff); throws [AdbConnectionException] on failure. */
    suspend fun launchHelperViaLocalPort() {
        throw AdbConnectionException(AdbConnectionException.Reason.CONNECT_FAILED, "no local adb port")
    }
    /**
     * While this phone's `adb tcpip` port is open, has it remember Mika's key: the phone shows "Allow USB debugging?".
     * Returns true if accepted; false if the port isn't open or nobody allowed it.
     */
    suspend fun authorizeLocalPort(): Boolean = false
}

/** Interval for the watchdog restarting the helper: after the n-th failure wait base·2^(n-1), capped at [maxMs]; after [maxAttempts] consecutive failures stop and wait for a person or a switch change. */
data class Backoff(val baseMs: Long = 2_000, val maxMs: Long = 60_000, val maxAttempts: Int = 5) {
    fun delayAfter(failures: Int): Long? {
        if (failures >= maxAttempts) return null
        return (baseMs shl (failures - 1).coerceIn(0, 20)).coerceAtMost(maxMs)
    }
}

object BuiltinShellFailures {
    fun ofPairing(reason: AdbPairingException.Reason) = when (reason) {
        AdbPairingException.Reason.WRONG_CODE -> BuiltinShellFailure.WrongCode
        // None of the pairing ports can be connected: the pairing window has probably closed (the ports disappear with the window)
        AdbPairingException.Reason.CONNECT_FAILED -> BuiltinShellFailure.PairingWindowClosed
        AdbPairingException.Reason.TLS_FAILED, AdbPairingException.Reason.PROTOCOL -> BuiltinShellFailure.Unknown
        AdbPairingException.Reason.NOT_LOCAL -> BuiltinShellFailure.NotLocal
    }

    fun ofConnection(reason: AdbConnectionException.Reason) = when (reason) {
        AdbConnectionException.Reason.UNAUTHORIZED -> BuiltinShellFailure.AuthorizationRevoked
        AdbConnectionException.Reason.NOT_LOCAL -> BuiltinShellFailure.NotLocal
        AdbConnectionException.Reason.CONNECT_FAILED,
        AdbConnectionException.Reason.TLS_FAILED,
        AdbConnectionException.Reason.PROTOCOL -> BuiltinShellFailure.ConnectFailed
    }

    /** Whether it helps for the watchdog to retry by itself: a revoked key, an invalid address, no Wi-Fi, or missing Shizuku/authorization have to wait for the user or a switch change. */
    fun retryable(f: BuiltinShellFailure) = f == BuiltinShellFailure.ConnectFailed ||
        f == BuiltinShellFailure.HelperStartFailed || f == BuiltinShellFailure.ShizukuBindFailed ||
        f == BuiltinShellFailure.Unknown
}

/**
 * The built-in helper's state and watchdog. When [helper] has a value, the helper's Binder is in hand (Running);
 * when it doesn't: if Mika can start it by itself (the user turned on "Start the phone helper with root" and it is usable, or it has been paired), first wait [graceMs] (a helper that is still alive hands off by itself once the Mika process is up),
 * then start one: through su first (see [BuiltinShellPlatform.rootStart]), and if that fails or is off, through adbd; failures are retried per [backoff].
 * When su refuses or doesn't answer, record it and don't ask again by ourselves; wait for the user to tap Retry.
 * If Wireless debugging is off when the helper needs starting and there is an [autoOn], turn it on for the user first (for the conditions and the rules for stopping see [WirelessDebuggingAutoOn]).
 */
class BuiltinShellEngine(
    private val platform: BuiltinShellPlatform,
    private val helper: StateFlow<Any?>,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val backoff: Backoff = Backoff(),
    private val graceMs: Long = 3_000,
    private val handoffTimeoutMs: Long = 15_000,
    private val discoveryTimeoutMs: Long = 10 * 60_000L,
    private val pairingPortTimeoutMs: Long = 5_000,
    private val autoOn: WirelessDebuggingAutoOn? = null,
    /**
     * Whether the user has paused Mika: reads the persisted pause flag, which is the single source of truth; the engine keeps no copy of its own.
     * It is read again at every asynchronous handoff point (before and after starting the helper, watchdog retries, a Binder being handed in).
     */
    private val pausedFlag: () -> Boolean = { false },
) : BuiltinShellControl {
    private val _status = MutableStateFlow(initialStatus())
    override val status: StateFlow<BuiltinShellStatus> = _status.asStateFlow()
    private val _discovery = MutableStateFlow<PairingDiscovery>(PairingDiscovery.Idle)
    override val pairingDiscovery: StateFlow<PairingDiscovery> = _discovery.asStateFlow()

    /** Exception kind and message of the latest pairing or connection failure (for diagnostics, raw text not redacted); cleared once connected. */
    @Volatile var lastError: String? = null
        private set

    private val launchLock = Mutex()
    /** The helper start in progress (holds [launchLock]); cancelled on pause. */
    @Volatile private var launchJob: Job? = null
    /** This helper start turned Wireless debugging on for the user; only read and written while holding [launchLock]. */
    private var turnedOnThisLaunch = false
    private var failures = 0
    private var retryJob: Job? = null
    private val pairingLock = Mutex()
    private val discoveryLock = Mutex()
    private var discoveryJob: Job? = null
    private var pendingImmediate = false
    private var started = false

    override val paused: Boolean get() = pausedFlag()

    /**
     * The pause flag changed; re-project the state from it.
     * Pause: cancel queued retries and pairing discovery, stop the running helper, and the watchdog no longer brings it back;
     * [BuiltinShellPlatform.forget] is not called: the pairing key, port cache and the "paired" flag all stay.
     * Resume: reconnect using the existing pairing (if the helper is still in hand it counts as running right away); if never paired and it can't be started, go back to the not-set-up state and let the UI guide pairing.
     */
    override fun pauseChanged() {
        if (pausedFlag()) {
            synchronized(this) {
                retryJob?.cancel()
                retryJob = null
                pendingImmediate = false
                stopDiscovery()
            }
            // Also cancel the start in progress: it may be waiting for Wireless debugging to turn on or for the handoff, and when it wraps up it turns off the Wireless debugging it turned on for the user
            launchJob?.cancel()
            runCatching { platform.stopHelper() }
            _status.value = BuiltinShellStatus.Paused
            return
        }
        if (_status.value != BuiltinShellStatus.Paused) return
        synchronized(this) { failures = 0 }
        when {
            helper.value != null -> _status.value = BuiltinShellStatus.Running
            selfStart() -> {
                _status.value = BuiltinShellStatus.Connecting
                schedule(0)
            }
            else -> _status.value = idleStatus()
        }
    }

    override val paired: Boolean get() = platform.paired()

    override val transport: ShellTransport get() = platform.transport()

    override val shizukuStart: Boolean
        get() = platform.transport() != ShellTransport.WirelessDebugging && platform.shizukuState().ready

    override val restart: HelperRestart get() = when {
        platform.transport() == ShellTransport.Shizuku ||
            (platform.transport() == ShellTransport.Auto &&
                (platform.shizukuState().ready || (!platform.paired() && platform.shizukuState().installed))) -> HelperRestart.Shizuku
        platform.paired() -> HelperRestart.Wireless
        platform.localPortAuthorized() -> HelperRestart.LocalPort
        platform.usbStarted() -> HelperRestart.UsbCommand
        else -> HelperRestart.None
    }

    override val rootStart: Boolean get() = platform.rootStart() == RootStart.Ready

    /** Mika can start the helper by itself: depending on the current channel, look at Shizuku, su, paired Wireless debugging or an authorized local port. */
    private fun selfStart(): Boolean = when (platform.transport()) {
        ShellTransport.Shizuku -> platform.shizukuState().ready
        ShellTransport.WirelessDebugging -> rootStart || adbStart()
        ShellTransport.Auto -> platform.shizukuState().ready || rootStart || adbStart()
    }

    /** Can be started through adbd: Wireless debugging is paired, or this phone's `adb tcpip` port has accepted Mika's key. */
    private fun adbStart(): Boolean = platform.paired() || platform.localPortAuthorized()

    /** Only accessed by the collector coroutine for helper handoffs, so that two handoffs don't request authorization at the same time. */
    private var localPortAuthorization: Job? = null

    /**
     * The helper was started by a computer over USB (not paired, local port never authorized): if the command also opened this phone's port, have it accept Mika's key while the user is right next to the phone,
     * so that later, when the helper stops or Mika is updated, Mika can start the helper itself through this port. Does nothing if the port isn't open.
     */
    private fun askLocalPort() {
        if (localPortAuthorization?.isCompleted == false || platform.paired() || platform.localPortAuthorized()) return
        if (platform.rootStart() != RootStart.Off || platform.transport() == ShellTransport.Shizuku) return
        localPortAuthorization = scope.launch {
            val ok = runCatching { withContext(io) { platform.authorizeLocalPort() } }.getOrDefault(false)
            if (ok) platform.setLocalPortAuthorized(true)
        }
    }

    private fun initialStatus(): BuiltinShellStatus = when {
        pausedFlag() -> BuiltinShellStatus.Paused
        helper.value != null -> BuiltinShellStatus.Running
        selfStart() -> BuiltinShellStatus.Connecting
        // A helper started by a computer may still be alive; wait for it to hand off
        platform.transport() != ShellTransport.Shizuku && platform.usbStarted() -> BuiltinShellStatus.Connecting
        else -> idleStatus()
    }

    /**
     * The state when Mika can't start the helper by itself and has none in hand: in Shizuku mode report which step Shizuku is missing;
     * in Auto mode, if not paired and Shizuku is installed, say so as well; otherwise it depends on root, computer start or not paired.
     */
    private fun idleStatus(): BuiltinShellStatus =
        if (pausedFlag()) BuiltinShellStatus.Paused
        else when (platform.transport()) {
            ShellTransport.Shizuku -> BuiltinShellStatus.Failed(platform.shizukuState().failure())
            ShellTransport.WirelessDebugging -> wirelessOrRootIdleStatus()
            ShellTransport.Auto -> {
                if (!platform.paired() && platform.rootStart() == RootStart.Off && !platform.usbStarted() && platform.shizukuState().installed) {
                    BuiltinShellStatus.Failed(platform.shizukuState().failure())
                } else {
                    wirelessOrRootIdleStatus()
                }
            }
        }

    private fun wirelessOrRootIdleStatus(): BuiltinShellStatus {
        platform.rootStart().failure?.let { return BuiltinShellStatus.Failed(it) }
        return if (platform.usbStarted()) BuiltinShellStatus.Failed(BuiltinShellFailure.UsbHelperStopped) else BuiltinShellStatus.NotPaired
    }

    /** Starts watching the helper: restart it when it drops. Only call when the feature is on. */
    @Synchronized
    fun start() {
        if (started) return
        started = true
        var first = true
        scope.launch {
            helper.collect { h ->
                // Paused: the user wanted the helper disconnected, so don't restart it; if a helper hands off late, stop it immediately too.
                if (pausedFlag()) {
                    if (h != null) runCatching { platform.stopHelper() }
                    _status.value = BuiltinShellStatus.Paused
                    return@collect
                }
                if (h != null) {
                    synchronized(this@BuiltinShellEngine) { failures = 0; retryJob?.cancel(); pendingImmediate = false }
                    lastError = null
                    autoOn?.reset()
                    // It arrived without pairing, root or Shizuku: a computer started it over USB. Record that, so when it stops we know what to tell the user
                    if (!platform.paired() && platform.rootStart() == RootStart.Off && !shizukuStart && platform.transport() != ShellTransport.Shizuku) {
                        platform.setUsbStarted(true)
                        askLocalPort()
                    }
                    _status.value = BuiltinShellStatus.Running
                } else if (!selfStart()) {
                    // Right after the app starts, a helper that is still alive hands off by itself; a drop while in use may also mean a new one is about to hand off:
                    // either way wait a while before saying it stopped, so the UI doesn't flash "stopped"
                    if (platform.transport() != ShellTransport.Shizuku && platform.usbStarted()) {
                        _status.value = BuiltinShellStatus.Connecting
                        schedule(graceMs)
                    } else {
                        _status.value = idleStatus()
                    }
                } else {
                    if (_status.value == BuiltinShellStatus.Running) _status.value = BuiltinShellStatus.Connecting
                    val alreadyImmediate = synchronized(this@BuiltinShellEngine) { pendingImmediate && retryJob?.isActive == true }
                    if (!alreadyImmediate) {
                        schedule(if (first) (if (shizukuStart) 0L else graceMs) else backoff.baseMs)
                    }
                }
                first = false
            }
        }
    }

    /** Someone needs the helper and there is none: if it isn't starting and no retry is queued, start one right away. */
    fun need() {
        if (pausedFlag()) return
        if (helper.value != null || !selfStart()) return
        synchronized(this) { if (retryJob?.isActive == true) return }
        if (launchLock.isLocked) return
        schedule(0)
    }

    /**
     * The "Start the phone helper with root" switch or su's answer changed (the user turned it on, off or re-authorized in settings or the guide): if there is no helper, try again from scratch under the new conditions;
     * if Mika can no longer start it by itself, update the state to say so.
     */
    fun rootChanged() {
        if (pausedFlag()) return
        if (platform.transport() == ShellTransport.Shizuku) return
        if (helper.value != null) return
        synchronized(this) {
            failures = 0
            retryJob?.cancel()
            retryJob = null
            pendingImmediate = false
        }
        if (selfStart()) schedule(0) else _status.value = idleStatus()
    }

    /** Switches the start channel: stop the helper on the old channel and reconnect or update the state for the new one. */
    override fun selectTransport(transport: ShellTransport) {
        if (platform.transport() == transport) return
        platform.setTransport(transport)
        runCatching { platform.stopHelper() }
        synchronized(this) {
            failures = 0
            retryJob?.cancel()
            retryJob = null
            pendingImmediate = false
        }
        if (pausedFlag()) {
            _status.value = BuiltinShellStatus.Paused
            return
        }
        if (selfStart()) {
            _status.value = BuiltinShellStatus.Connecting
            schedule(0)
        } else {
            _status.value = idleStatus()
        }
    }

    /** Shizuku state or authorization changed: in Wireless-debugging-only mode do nothing; with a helper keep it running; otherwise try right away under the new state or update the state to say so. */
    fun shizukuChanged() {
        if (pausedFlag()) {
            _status.value = BuiltinShellStatus.Paused
            return
        }
        if (platform.transport() == ShellTransport.WirelessDebugging) return
        synchronized(this) {
            failures = 0
            retryJob?.cancel()
            retryJob = null
            pendingImmediate = false
        }
        if (helper.value != null) return
        if (selfStart()) schedule(0) else _status.value = idleStatus()
    }

    /**
     * The Wireless debugging switch changed: if it was just turned on, try again from scratch. When turned off only update the state and don't turn it on for the user right away (the user may have turned it off by hand); deal with it when the helper is needed.
     * Don't react while Mika itself is writing this switch: the system may flip it back right away, and the writing side decides.
     */
    fun wirelessDebuggingChanged() {
        if (pausedFlag()) return
        // Starting the helper through su or Shizuku alone doesn't depend on Wireless debugging
        if (helper.value != null || !platform.paired() || rootStart || platform.transport() == ShellTransport.Shizuku) return
        if (autoOn?.writing == true) return
        if (platform.wirelessDebugging() == false) {
            if (!shizukuStart) _status.value = offStatus()
            return
        }
        autoOn?.reset()
        synchronized(this) { failures = 0 }
        schedule(0)
    }

    /**
     * Connected to Wi-Fi: if previously stuck on "no Wi-Fi", try again right away (internet access isn't needed); when Wireless debugging can be turned on for the user,
     * also retry right away if stuck on Wireless debugging being off (including the previous network not allowing it). On a new network, a refusal on the previous one no longer counts.
     */
    fun wifiAvailable() {
        if (pausedFlag()) return
        if (platform.transport() == ShellTransport.Shizuku) return
        autoOn?.reset()
        val s = _status.value
        val off = s == BuiltinShellStatus.WirelessDebuggingOff || s == BuiltinShellStatus.Failed(BuiltinShellFailure.WifiNotAllowed)
        if (s != BuiltinShellStatus.Failed(BuiltinShellFailure.NoWifi) && !(autoOn != null && off)) return
        synchronized(this) { failures = 0 }
        schedule(0)
    }

    /** The state shown when Wireless debugging is off: if the system just switched it back off on this Wi-Fi, say so plainly; otherwise it is just off. */
    private fun offStatus(): BuiltinShellStatus =
        if (autoOn?.blocked?.value == AutoOnBlock.NotAllowedHere) BuiltinShellStatus.Failed(BuiltinShellFailure.WifiNotAllowed)
        else BuiltinShellStatus.WirelessDebuggingOff

    /** Wireless debugging is off: if it can be turned on for the user, turn it on and return true to go on connecting if it isn't flipped back; otherwise set the state and return false. */
    private suspend fun turnOnWirelessDebugging(): Boolean {
        val auto = autoOn ?: return false.also { _status.value = offStatus() }
        when (val g = auto.gate(platform.wifiConnected())) {
            AutoOnGate.Act -> {
                _status.value = BuiltinShellStatus.Connecting
                // Record it before writing: if a pause cancels us during the few seconds the system takes to process it, the wrap-up must still turn it back off
                turnedOnThisLaunch = true
                if (withContext(io) { auto.turnOn() }) return true
            }
            // Too soon after the previous write: try again when the time comes
            is AutoOnGate.Wait -> synchronized(this) {
                retryJob = scope.launch {
                    delay(g.ms)
                    launchOnce()
                }
            }
            is AutoOnGate.Skip -> Unit
        }
        _status.value = offStatus()
        return false
    }

    @Synchronized
    private fun schedule(delayMs: Long) {
        if (pausedFlag()) {
            _status.value = BuiltinShellStatus.Paused
            return
        }
        pendingImmediate = delayMs == 0L
        retryJob?.cancel()
        retryJob = scope.launch {
            delay(delayMs)
            launchOnce()
        }
    }

    /**
     * Starts the helper once. Holds [launchLock] throughout; the start in progress is kept in [launchJob], which [pauseChanged] cancels when the user pauses.
     * The pause flag is re-read before every connection step (Shizuku, root, the paired connection); if this start turned Wireless debugging on for the user to connect
     * but didn't connect because of a pause, the wrap-up turns Wireless debugging back off (pausing wants it off anyway).
     */
    private suspend fun launchOnce(): Unit = launchLock.withLock {
        turnedOnThisLaunch = false
        // Start in its own child coroutine: a pause cancels only this start, not the caller along with it
        coroutineScope {
            val job = launch {
                try {
                    launchSteps()
                } finally {
                    if (turnedOnThisLaunch && pausedFlag()) withContext(NonCancellable + io) { runCatching { autoOn?.turnOff() } }
                    turnedOnThisLaunch = false
                    if (pausedFlag()) _status.value = BuiltinShellStatus.Paused
                }
            }
            launchJob = job
            job.join()
            launchJob = null
        }
    }

    /** If paused, settle on Paused and return true; a helper that is half started is stopped too. */
    private fun stoppedByPause(): Boolean {
        if (!pausedFlag()) return false
        if (helper.value != null) runCatching { platform.stopHelper() }
        _status.value = BuiltinShellStatus.Paused
        return true
    }

    private suspend fun launchSteps() {
        synchronized(this) { pendingImmediate = false }
        if (stoppedByPause()) return
        if (helper.value != null) return
        when (platform.transport()) {
            ShellTransport.Shizuku -> {
                val shizuku = platform.shizukuState()
                if (!shizuku.ready) {
                    failed(shizuku.failure())
                    return
                }
                if (stoppedByPause()) return
                _status.value = BuiltinShellStatus.Connecting
                val failure = attemptShizuku()
                if (stoppedByPause()) return
                if (failure == null) {
                    lastError = null
                    _status.value = BuiltinShellStatus.Running
                } else {
                    failed(failure)
                }
                return
            }
            ShellTransport.Auto -> {
                if (platform.shizukuState().ready) {
                    if (stoppedByPause()) return
                    _status.value = BuiltinShellStatus.Connecting
                    val failure = attemptShizuku()
                    if (stoppedByPause()) return
                    if (failure == null) {
                        lastError = null
                        _status.value = BuiltinShellStatus.Running
                        return
                    }
                    if (!rootStart && !adbStart()) {
                        failed(failure)
                        return
                    }
                }
            }
            ShellTransport.WirelessDebugging -> Unit
        }
        // Root first: no pairing or Wi-Fi needed; if it fails and Wireless debugging is paired, go on with Wireless debugging
        if (rootStart) {
            if (stoppedByPause()) return
            _status.value = BuiltinShellStatus.Connecting
            val failure = attemptRoot()
            if (stoppedByPause()) return
            if (failure == null) {
                lastError = null
                _status.value = BuiltinShellStatus.Running
                return
            }
            if (!adbStart()) {
                failed(failure)
                return
            }
        }
        // This phone's adb tcpip port: no pairing or Wi-Fi needed; if the port isn't open (most likely after a restart) and not paired, have the user plug in the cable and run the command again
        if (platform.localPortAuthorized()) {
            if (stoppedByPause()) return
            _status.value = BuiltinShellStatus.Connecting
            val failure = attemptLocalPort()
            if (stoppedByPause()) return
            if (failure == null) {
                lastError = null
                _status.value = BuiltinShellStatus.Running
                return
            }
            if (!platform.paired()) {
                failed(failure)
                return
            }
        }
        if (!platform.paired()) {
            _status.value = idleStatus()
            return
        }
        if (stoppedByPause()) return
        if (platform.wirelessDebugging() == false && !turnOnWirelessDebugging()) return
        // Turning on Wireless debugging takes the system a few seconds: if the user paused during that time, don't connect
        if (stoppedByPause()) return
        _status.value = BuiltinShellStatus.Connecting
        val failure = attempt()
        if (stoppedByPause()) return
        if (failure == null) {
            lastError = null
            _status.value = BuiltinShellStatus.Running
            return
        }
        failed(failure)
    }

    /** Reports a failure; for failures where a watchdog retry helps, schedules the next one per [backoff]. */
    private fun failed(failure: BuiltinShellFailure) {
        if (pausedFlag()) {
            _status.value = BuiltinShellStatus.Paused
            return
        }
        _status.value = BuiltinShellStatus.Failed(failure)
        val next = synchronized(this) { ++failures }
        if (BuiltinShellFailures.retryable(failure)) backoff.delayAfter(next)?.let { d ->
            synchronized(this) {
                retryJob = scope.launch {
                    delay(d)
                    launchOnce()
                }
            }
        }
    }

    /** Starts the helper once through Shizuku and waits for the handoff. */
    private suspend fun attemptShizuku(): BuiltinShellFailure? {
        val failure = try {
            withContext(io) { platform.launchHelperViaShizuku() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            lastError = describe(e)
            return BuiltinShellFailure.ShizukuBindFailed
        }
        if (failure != null) {
            lastError = "shizuku: ${failure.name}"
            return failure
        }
        if (withTimeoutOrNull(handoffTimeoutMs) { helper.first { it != null } } != null) return null
        runCatching { platform.stopHelper() }
        lastError = "helper handoff timed out (shizuku)"
        return BuiltinShellFailure.ShizukuBindFailed
    }

    /** Starts the helper once through su and waits for the handoff; su's answer is recorded (after a refusal or no answer we don't ask again by ourselves). */
    private suspend fun attemptRoot(): BuiltinShellFailure? {
        val answer = try {
            withContext(io) { platform.launchHelperAsRoot() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            lastError = describe(e)
            return BuiltinShellFailure.Unknown
        } ?: return BuiltinShellFailure.RootUnavailable.also { lastError = "su not found" }
        platform.setRootAnswer(answer)
        return when (answer) {
            SuAnswer.Granted ->
                if (withTimeoutOrNull(handoffTimeoutMs) { helper.first { it != null } } != null) null
                else BuiltinShellFailure.HelperStartFailed.also { lastError = "helper handoff timed out (root)" }
            SuAnswer.Denied -> BuiltinShellFailure.RootDenied.also { lastError = "su denied" }
            SuAnswer.NoAnswer -> BuiltinShellFailure.RootNoAnswer.also { lastError = "su did not answer" }
            SuAnswer.WrongUid -> BuiltinShellFailure.RootNoShellUid.also { lastError = "su cannot switch to the shell uid" }
        }
    }

    /** Starts the helper once through this phone's adb tcpip port and waits for the handoff. If the key is no longer accepted (the user revoked USB debugging authorizations), forget this path. */
    private suspend fun attemptLocalPort(): BuiltinShellFailure? = try {
        withContext(io) { platform.launchHelperViaLocalPort() }
        if (withTimeoutOrNull(handoffTimeoutMs) { helper.first { it != null } } != null) null
        else BuiltinShellFailure.HelperStartFailed.also { lastError = "helper handoff timed out (local port)" }
    } catch (e: CancellationException) {
        throw e
    } catch (e: AdbConnectionException) {
        lastError = "local port: " + describe(e)
        if (e.reason == AdbConnectionException.Reason.UNAUTHORIZED) platform.setLocalPortAuthorized(false)
        if (e.reason == AdbConnectionException.Reason.UNAUTHORIZED || e.reason == AdbConnectionException.Reason.CONNECT_FAILED) {
            BuiltinShellFailure.UsbHelperStopped
        } else {
            BuiltinShellFailures.ofConnection(e.reason)
        }
    } catch (e: Exception) {
        lastError = "local port: " + describe(e)
        BuiltinShellFailure.Unknown
    }

    private suspend fun attempt(): BuiltinShellFailure? = try {
        withContext(io) { platform.launchHelper() }
        if (withTimeoutOrNull(handoffTimeoutMs) { helper.first { it != null } } != null) null
        else BuiltinShellFailure.HelperStartFailed.also { lastError = "helper handoff timed out" }
    } catch (e: CancellationException) {
        throw e
    } catch (e: AdbConnectionException) {
        lastError = describe(e)
        val f = BuiltinShellFailures.ofConnection(e.reason)
        if (f == BuiltinShellFailure.ConnectFailed && !platform.wifiConnected()) BuiltinShellFailure.NoWifi else f
    } catch (e: AdbKeyUnreadableException) {
        lastError = describe(e)
        BuiltinShellFailure.KeyUnreadable
    } catch (e: Exception) {
        lastError = describe(e)
        BuiltinShellFailure.Unknown
    }

    private fun describe(e: Exception): String =
        e.javaClass.simpleName + ((e as? AdbConnectionException)?.reason?.let { "($it)" } ?: (e as? AdbPairingException)?.reason?.let { "($it)" } ?: "") +
            (e.message?.let { ": " + it.take(200) } ?: "")

    override fun startDiscovery() {
        synchronized(this) {
            if (pausedFlag() || pairingLock.isLocked) return
            // After a wrong pairing code we are back at the pairing step (guide page refreshed, pairing dialog reopened): search again as usual, since reopening the pairing dialog changes the port;
            // until a new one is found, keep the port that just answered so the input field in the notification doesn't disappear, and replace it once a new one is found
            val answered = (_discovery.value as? PairingDiscovery.Found)
                ?.takeIf { _status.value == BuiltinShellStatus.Failed(BuiltinShellFailure.WrongCode) }
            // Restart even if still searching: the user has come back to pairing, so the search time limit counts from now
            discoveryJob?.cancel()
            if (answered == null) _discovery.value = PairingDiscovery.Searching
            discoveryJob = scope.launch {
                val ports = findPairingPorts(discoveryTimeoutMs)
                synchronized(this@BuiltinShellEngine) {
                    ensureActive()
                    _discovery.value = ports.firstOrNull()?.let { PairingDiscovery.Found(it, ports.drop(1)) }
                        ?: answered ?: PairingDiscovery.Idle
                }
            }
        }
    }

    // Wait for the previous search to unregister its system listener before querying, including a background search cancelled by pairing.
    private suspend fun findPairingPorts(timeoutMs: Long): List<Int> = discoveryLock.withLock {
        withContext(io) { if (pausedFlag()) emptyList() else platform.findPairingPorts(timeoutMs) }
    }

    override fun stopDiscovery() {
        synchronized(this) {
            discoveryJob?.cancel()
            discoveryJob = null
            _discovery.value = PairingDiscovery.Idle
        }
    }

    override suspend fun startPairing(code: String, port: Int?) {
        if (!pairingLock.tryLock()) return
        try {
            if (pausedFlag()) {
                _status.value = BuiltinShellStatus.Paused
                return
            }
            val previousStatus = _status.getAndUpdate { BuiltinShellStatus.Connecting }
            val candidates = synchronized(this) {
                val found = _discovery.value as? PairingDiscovery.Found
                stopDiscovery()
                listOfNotNull(port, found?.port) + found?.otherPorts.orEmpty()
            }
            val paired = try {
                pairWithFallback(code, candidates)
            } catch (e: CancellationException) {
                val restored = if (pausedFlag()) BuiltinShellStatus.Paused else previousStatus
                _status.compareAndSet(BuiltinShellStatus.Connecting, restored)
                throw e
            } catch (e: Exception) {
                val wrongCode = e as? WrongCodeAtPort
                val error = wrongCode?.error ?: e
                lastError = describe(error)
                val failure = (error as? AdbPairingException)?.let { BuiltinShellFailures.ofPairing(it.reason) }
                    ?: BuiltinShellFailure.Unknown
                synchronized(this) {
                    if (pausedFlag()) {
                        _status.value = BuiltinShellStatus.Paused
                    } else {
                        if (wrongCode != null) _discovery.value = PairingDiscovery.Found(wrongCode.port)
                        _status.value = BuiltinShellStatus.Failed(failure)
                    }
                }
                return
            }
            if (!paired) {
                _status.value = BuiltinShellStatus.Paused
                return
            }
            platform.setPaired(true)
            retry()
        } finally {
            pairingLock.unlock()
        }
    }

    private class WrongCodeAtPort(val port: Int, val error: AdbPairingException) : Exception(error)

    private suspend fun pairWithFallback(code: String, candidates: List<Int>): Boolean = withContext(io) {
        val tried = HashSet<Int>()
        var connectionFailure: AdbPairingException? = null
        fun tryPorts(ports: List<Int>): Boolean {
            for (port in ports) {
                ensureActive()
                if (pausedFlag()) return false
                if (port !in 1..65535 || !tried.add(port)) continue
                try {
                    platform.pair(port, code)
                    return true
                } catch (e: AdbPairingException) {
                    when (e.reason) {
                        AdbPairingException.Reason.WRONG_CODE -> throw WrongCodeAtPort(port, e)
                        AdbPairingException.Reason.CONNECT_FAILED -> connectionFailure = e
                        else -> throw e
                    }
                }
            }
            return false
        }
        if (tryPorts(candidates)) return@withContext true
        if (pausedFlag()) return@withContext false
        if (tryPorts(findPairingPorts(pairingPortTimeoutMs))) return@withContext true
        if (pausedFlag()) return@withContext false
        throw connectionFailure ?: AdbPairingException(AdbPairingException.Reason.CONNECT_FAILED, "pairing port not found")
    }

    override suspend fun retry() {
        if (pausedFlag()) {
            _status.value = BuiltinShellStatus.Paused
            return
        }
        synchronized(this) {
            failures = 0
            retryJob?.cancel()
            retryJob = null
            pendingImmediate = false
        }
        // The user tapped Retry while looking at the su refused / no answer message: the platform explicitly asks once more; the unauthorized state never asks su automatically
        val s = _status.value
        if (platform.transport() != ShellTransport.Shizuku && s is BuiltinShellStatus.Failed && s.reason in ROOT_ASKABLE) {
            if (platform.requestRootStart()) {
                _status.value = BuiltinShellStatus.Connecting
                return
            }
            platform.setRootAnswer(null)
        }
        // The user tapped Retry: earlier refusals when turning on Wireless debugging for the user no longer count (on a network that isn't allowed the system will ask again)
        autoOn?.reset()
        if (helper.value != null) {
            _status.value = BuiltinShellStatus.Running
            return
        }
        launchOnce()
    }

    override suspend fun unpair() {
        synchronized(this) {
            retryJob?.cancel()
            retryJob = null
            pendingImmediate = false
        }
        launchLock.withLock {
            withContext(io) {
                // First forget "started by a computer": once the helper stops the state is not set up, with no prompt to run the command again
                platform.setUsbStarted(false)
                runCatching { platform.stopHelper() }
                platform.forget()
            }
            platform.setPaired(false)
            _status.value = BuiltinShellStatus.NotPaired
        }
    }

    private companion object {
        /** The failures for which tapping Retry asks su again. */
        val ROOT_ASKABLE = setOf(BuiltinShellFailure.RootDenied, BuiltinShellFailure.RootNoAnswer, BuiltinShellFailure.RootNoShellUid)
    }
}
