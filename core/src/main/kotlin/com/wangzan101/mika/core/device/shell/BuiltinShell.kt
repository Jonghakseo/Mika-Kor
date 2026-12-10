// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.device.shell

import kotlinx.coroutines.flow.StateFlow

/**
 * Current state of the built-in helper (the privileged process started as shell through this phone's Wireless debugging, a computer or su).
 * The UI, the settings page and task entry points only look at this; the pairing, connection and watchdog implementations each write their result as one of these.
 */
sealed interface BuiltinShellStatus {
    /** Never paired (or unpaired): needs to go through the guide. */
    data object NotPaired : BuiltinShellStatus

    /** Paired, but Wireless debugging is off: it connects automatically once turned on. */
    data object WirelessDebuggingOff : BuiltinShellStatus

    /** Pairing, connecting or starting the helper. */
    data object Connecting : BuiltinShellStatus

    data object Running : BuiltinShellStatus

    /**
     * The user paused Mika manually: the helper has stopped and the watchdog won't bring it back.
     * The pairing is kept (key and port cache are still there); on resume it reconnects with the paired connection, no need to pair again.
     * [BuiltinShellControl.paired] is still true, so this is not [NotPaired].
     */
    data object Paused : BuiltinShellStatus

    /** Something went wrong: [reason] says which kind, [fix] is the path the one-tap fix takes. */
    data class Failed(val reason: BuiltinShellFailure, val fix: BuiltinShellFix = reason.defaultFix) : BuiltinShellStatus
}

/** Failure kinds. The wording lives in the UI layer; this only distinguishes cases where "what the user should do" differs. */
enum class BuiltinShellFailure(val defaultFix: BuiltinShellFix, val duringPairing: Boolean) {
    /** The pairing code is wrong or has expired. */
    WrongCode(BuiltinShellFix.RePair, duringPairing = true),
    /** The pairing window closed before the code was entered (the pairing port can't be found). */
    PairingWindowClosed(BuiltinShellFix.RePair, duringPairing = true),
    /** No Wi-Fi: Wireless debugging can't be turned on or connected. */
    NoWifi(BuiltinShellFix.OpenWifi, duringPairing = false),
    /** Mika turned Wireless debugging on for the user and the system turned it off again right away: this Wi-Fi isn't allowed for Wireless debugging yet, so the user has to turn it on once by hand and allow it. */
    WifiNotAllowed(BuiltinShellFix.OpenWirelessDebugging, duringPairing = false),
    /** Can't connect to Wireless debugging on this phone. */
    ConnectFailed(BuiltinShellFix.Retry, duringPairing = false),
    /** The ADB target is not this phone's own address: a caller error, not a network fault that recovers by itself. */
    NotLocal(BuiltinShellFix.Retry, duringPairing = false),
    /** The paired authorization is no longer accepted (revoked by the system after long disuse, or deleted by the user in the system). */
    AuthorizationRevoked(BuiltinShellFix.RePair, duringPairing = false),
    /** The pairing key is stored but can no longer be read: the device only accepts that one key and it can't be swapped quietly, so pair again (a new key is only made when pairing). */
    KeyUnreadable(BuiltinShellFix.RePair, duringPairing = false),
    /** Connected, but the helper failed to start or hand off. */
    HelperStartFailed(BuiltinShellFix.Retry, duringPairing = false),
    /**
     * The helper started by the USB start command has stopped (most likely the phone restarted), and Wireless debugging was never paired, so Mika can't start it by itself:
     * run the start command again. Don't point to Wireless debugging: some phones have no usable Wireless debugging at all.
     */
    UsbHelperStopped(BuiltinShellFix.RunUsbCommand, duringPairing = false),
    /** "Start the phone helper with root" is on, but su refused: don't ask again by ourselves, wait for the user to tap Retry (on retry su shows its authorization prompt again). */
    RootDenied(BuiltinShellFix.Retry, duringPairing = false),
    /** su didn't answer (nobody tapped the authorization prompt): likewise wait for the user to tap Retry. */
    RootNoAnswer(BuiltinShellFix.Retry, duringPairing = false),
    /** "Start the phone helper with root" is on, but su can no longer be found on the phone (root was removed): turn this option off, or pair Wireless debugging. */
    RootUnavailable(BuiltinShellFix.RePair, duringPairing = false),
    /** su agreed but couldn't switch to the shell identity: this kind of su can't start the helper, use Wireless debugging or a computer instead. */
    RootNoShellUid(BuiltinShellFix.RePair, duringPairing = false),
    /** Shizuku is not installed on the phone yet. */
    ShizukuNotInstalled(BuiltinShellFix.Retry, duringPairing = false),
    /** Shizuku is installed but its service isn't running (for example not activated yet after a restart). */
    ShizukuNotRunning(BuiltinShellFix.Retry, duringPairing = false),
    /** Shizuku is running but hasn't authorized Mika yet. */
    ShizukuPermissionNeeded(BuiltinShellFix.Retry, duringPairing = false),
    /** The helper was started through Shizuku but couldn't be bound or handed off. */
    ShizukuBindFailed(BuiltinShellFix.Retry, duringPairing = false),
    Unknown(BuiltinShellFix.Retry, duringPairing = false),
}

enum class BuiltinShellFix {
    /** Connect again with the paired key. */
    Retry,
    /** Go through the pairing step again. */
    RePair,
    /** Go to the system Wi-Fi settings. */
    OpenWifi,
    /** Go to Developer options and turn on Wireless debugging by hand. */
    OpenWirelessDebugging,
    /** Run the USB start command again (the UI shows the command and a copy button). */
    RunUsbCommand,
}

/**
 * How the helper gets back up after it stops, which depends on how it was started last time. Where to send the user when it stops, and what the success page and settings page say, all follow from this.
 */
enum class HelperRestart {
    /** Not set up yet. */
    None,
    /** Wireless debugging was paired: Mika restarts the helper through it by itself; after a phone restart just turn on Wireless debugging (not even that when Mika can turn it on for the user). */
    Wireless,
    /**
     * Only ever started with the USB start command and Wireless debugging never paired: Mika can't start it by itself, so when it stops (for example after a phone restart) the command has to be run again.
     * Some phones have no usable Wireless debugging and this is the only way, so in this case there is no prompt to turn on Wireless debugging.
     */
    UsbCommand,
    /**
     * Started with the USB start command, which also opened this phone's `adb tcpip` port, and Mika's key was accepted: until the next restart,
     * whenever the helper stops or Mika is updated, Mika starts the helper itself through this port; after a restart the port is closed and the command has to be run again.
     */
    LocalPort,
    /** The helper is started through Shizuku: no Wireless debugging or computer command needed. */
    Shizuku,
}

/** Result of looking for the pairing port advertised by the "Pair device with pairing code" window (local mDNS). */
sealed interface PairingDiscovery {
    data object Idle : PairingDiscovery
    data object Searching : PairingDiscovery
    data class Found(val port: Int, internal val otherPorts: List<Int> = emptyList()) : PairingDiscovery
}

/**
 * The built-in helper's interface to the UI. The implementation handles pairing (finding the port over mDNS, the 6-digit code), connecting to this phone's adbd, and starting and watching the helper;
 * every result is reflected in [status], and the actions themselves don't throw.
 */
interface BuiltinShellControl {
    val status: StateFlow<BuiltinShellStatus>
    val pairingDiscovery: StateFlow<PairingDiscovery>

    /** Wireless debugging has been paired (Mika can start the helper and run commands through it by itself). The helper may also have been started by a computer over USB, so running doesn't mean paired. */
    val paired: Boolean get() = status.value != BuiltinShellStatus.NotPaired

    /** How the helper gets back up after it stops (see [HelperRestart]). */
    val restart: HelperRestart get() = when {
        status.value == BuiltinShellStatus.Failed(BuiltinShellFailure.UsbHelperStopped) -> HelperRestart.UsbCommand
        paired -> HelperRestart.Wireless
        else -> HelperRestart.None
    }

    /** The user has turned on "Start the phone helper with root" and it is usable right now: the watchdog starts the helper through su first (while the status is connecting, the UI says it is starting with root). */
    val rootStart: Boolean get() = false

    /** Shizuku is preferred for starting the helper right now (not in Wireless-debugging-only mode, and Shizuku is ready). */
    val shizukuStart: Boolean get() = false

    /** The currently selected start channel. */
    val transport: ShellTransport get() = ShellTransport.Auto

    /** Switches the start channel. */
    fun selectTransport(transport: ShellTransport) {}

    /** Starts looking for the pairing port (the user is on the way to opening the pairing window). Calling it again is harmless: if it is still looking, the timer restarts from now. */
    fun startDiscovery()
    fun stopDiscovery()

    /** Pairs with the 6-digit pairing code, then connects and starts the helper on success. When [port] is null the discovered pairing port is used. */
    suspend fun startPairing(code: String, port: Int? = null)

    /** Reconnects with the paired key and starts the helper. */
    suspend fun retry()

    /** Deletes the pairing key, stops the helper and revokes the permissions the helper gave Mika; afterwards the status is [BuiltinShellStatus.NotPaired]. */
    suspend fun unpair()

    /** Whether the user has paused Mika (reads the persisted pause flag, not stored separately): while paused the watchdog doesn't restart the helper, and [status] is [BuiltinShellStatus.Paused]. */
    val paused: Boolean get() = false

    /**
     * The pause flag has just changed; re-project from it: on pause stop the helper and cancel retries and pairing discovery; on resume reconnect using the existing pairing.
     * The pairing is kept, with the key and port cache. Calling it again is harmless.
     */
    fun pauseChanged() {}
}

/** Pairing code: 6 digits. The user may include spaces, dashes or full-width digits, all of which are normalized; returns null if it isn't 6 digits. */
object PairingCode {
    const val LENGTH = 6

    /** The various dashes an input method may type: half-width, full-width, hyphen, en dash, em dash. */
    private const val DASHES = "-－‐‑–—"

    fun normalize(input: String): String? {
        val digits = input.filterNot { it.isWhitespace() || it in DASHES }
            .map { c -> if (c in '０'..'９') '0' + (c - '０') else c }
            .joinToString("")
        return digits.takeIf { it.length == LENGTH && it.all { c -> c in '0'..'9' } }
    }

    /** A manually entered port: 1–65535. */
    fun port(input: String): Int? = input.trim().toIntOrNull()?.takeIf { it in 1..65535 }
}
