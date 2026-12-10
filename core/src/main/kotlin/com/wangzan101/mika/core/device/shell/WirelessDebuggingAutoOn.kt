// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.device.shell

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Why turning on Wireless debugging for the user stopped; after stopping, it only writes again after the Wi-Fi changes, the user turns it on by hand, retry is tapped, or the helper comes up. */
enum class AutoOnBlock {
    /** It was written on and the system immediately flipped it back off: this Wi-Fi is not yet allowed for Wireless debugging (the system also asks the user whether to allow it). */
    NotAllowedHere,
    /** The system does not allow the write (the write throws or returns failure). */
    Refused,
    /** Turned it on for the user [WirelessDebuggingAutoOn.MAX_WRITES] times in a row and the helper still did not come up. */
    GaveUp,
}

/** Whether to turn on Wireless debugging for the user at this moment. */
sealed interface AutoOnGate {
    data object Act : AutoOnGate
    /** Too soon after the last write: come back after [ms]. */
    data class Wait(val ms: Long) : AutoOnGate
    data class Skip(val reason: AutoOnSkip) : AutoOnGate
}

enum class AutoOnSkip {
    /** The user turned off "Turn on Wireless debugging automatically" in Mika. */
    Declined,
    /** Mika does not have the permission to modify system settings. */
    NoPermission,
    /** Not connected to Wi-Fi: the system does not turn on Wireless debugging without Wi-Fi (a write would be flipped back too). */
    NoWifi,
    /** Already stopped, see [AutoOnBlock]. */
    Blocked,
}

/**
 * When the built-in helper needs to start but Wireless debugging is off, turns it on for the user (only turns it on, never off). Once the helper is up it no longer needs Wireless debugging,
 * but starting it again (after a phone restart, after a Mika update, after the helper is gone) depends on Wireless debugging, and stock Android turns it off both when Wi-Fi disconnects and after a restart.
 *
 * Writes only when the user has not turned off "Turn on Wireless debugging automatically", Mika itself holds the permission to modify system settings, and Wi-Fi is connected.
 * When the helper needs to start it is of course not there, and running a command over the paired connection needs Wireless debugging first, so the app writing directly is the only way; if that can't be done nothing is touched, and the UI still offers the way to turn it on by hand.
 *
 * Stock Android behaviour relied on (how AdbDebuggingManager handles `adb_wifi_enabled`):
 * - After the setting is written as 1, the system checks the current Wi-Fi: with no Wi-Fi connected it immediately writes 0 back;
 *   if this network (by BSSID) is not on the "Always allow" list, it also immediately writes 0 back and shows a dialog asking the user "Allow wireless debugging on this network?" (with an "Always allow" checkbox).
 *   If the user taps allow, the system writes 1 back itself and turns it on; if they deny, it stays off.
 * - The network is on the list: it stays 1, and the Wireless debugging service then starts (the port is found by the connection step as usual).
 * So after writing, watch for [settleMs]: if it reads off during that time, treat this Wi-Fi as not yet allowed and stop ([AutoOnBlock.NotAllowedHere]),
 * without writing again and again (each write makes the system show the dialog again), until the Wi-Fi changes, the user turns it on by hand, retry is tapped, or the helper comes up ([reset]).
 * Some systems handle this setting differently (the write is refused, or written but has no effect); those stop too, without digging into each vendor's implementation.
 * Writes are spaced apart by [gapAfter]; after [MAX_WRITES] writes in a row without the helper coming up, it also stops.
 */
class WirelessDebuggingAutoOn(
    /** Whether the user wants this item (has not turned off "Turn on Wireless debugging automatically" in Mika). */
    private val wants: () -> Boolean,
    /** Mika itself holds the permission to modify system settings. */
    private val canWrite: () -> Boolean,
    /** The system's Wireless debugging switch; null if it can't be read. */
    private val read: () -> Boolean?,
    /** Writes the Wireless debugging switch on; returns false or throws when the system does not allow the write. */
    private val write: () -> Boolean,
    /** Writes the Wireless debugging switch off: if it was turned on for the user to start the helper and the user then paused Mika, turn it back off. Returns false if it can't be written. */
    private val writeOff: () -> Boolean = { false },
    private val now: () -> Long = System::currentTimeMillis,
    private val settleMs: Long = SETTLE_MS,
    private val pollMs: Long = POLL_MS,
) {
    private val _blocked = MutableStateFlow<AutoOnBlock?>(null)
    /** Why it stopped; null if not stopped. Gives the settings page and the status one sentence. */
    val blocked: StateFlow<AutoOnBlock?> = _blocked.asStateFlow()

    /** The reason the system gave for [AutoOnBlock.Refused] (the exception the write threw); null if none. Set before [blocked] changes. */
    @Volatile var refusal: String? = null
        private set

    /** Writing and waiting for the system to process it: changes of the switch during this time are judged here, and nobody else should act on them. */
    @Volatile var writing = false
        private set

    private var writes = 0
    private var lastWriteAt = 0L

    @Synchronized
    fun gate(wifi: Boolean): AutoOnGate {
        if (_blocked.value == null && writes >= MAX_WRITES) _blocked.value = AutoOnBlock.GaveUp
        return decide(wants(), canWrite(), wifi, _blocked.value, writes, now() - lastWriteAt)
    }

    /** Writes it on and waits for the system to finish processing. Returns true if the switch stays on; false if refused or flipped back, recording the reason and stopping. */
    suspend fun turnOn(): Boolean {
        synchronized(this) {
            writing = true
            writes++
            lastWriteAt = now()
        }
        try {
            val written = runCatching(write)
            val accepted = written.getOrDefault(false)
            if (!accepted) refusal = written.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }
            if (!accepted || read() == false) return false.also { block(if (accepted) AutoOnBlock.NotAllowedHere else AutoOnBlock.Refused) }
            var waited = 0L
            while (waited < settleMs) {
                delay(pollMs)
                waited += pollMs
                if (read() == false) return false.also { block(AutoOnBlock.NotAllowedHere) }
            }
            return true
        } finally {
            writing = false
        }
    }

    /** Turns back off the Wireless debugging that was turned on for the user (the user paused Mika while connecting). */
    fun turnOff(): Boolean = canWrite() && runCatching(writeOff).getOrDefault(false)

    /** The Wi-Fi changed, the user turned on Wireless debugging by hand or tapped retry, or the helper came up: start counting from scratch. */
    @Synchronized
    fun reset() {
        writes = 0
        lastWriteAt = 0L
        refusal = null
        _blocked.value = null
    }

    private fun block(reason: AutoOnBlock) {
        _blocked.value = reason
    }

    companion object {
        /** How long after writing to watch whether the system flips it back; stock Android handles the setting change as soon as it receives it and flips it back within a few hundred milliseconds. */
        const val SETTLE_MS = 3_000L
        const val POLL_MS = 250L
        const val MAX_WRITES = 3
        const val BASE_GAP_MS = 10_000L
        const val MAX_GAP_MS = 5 * 60_000L

        /** After [writes] writes, the minimum wait before the next one: no wait the first time, then 10 seconds, 20 seconds... capped at 5 minutes. */
        fun gapAfter(writes: Int): Long =
            if (writes <= 0) 0L else (BASE_GAP_MS shl (writes - 1).coerceAtMost(20)).coerceAtMost(MAX_GAP_MS)

        fun decide(wants: Boolean, canWrite: Boolean, wifi: Boolean, blocked: AutoOnBlock?, writes: Int, sinceLastMs: Long): AutoOnGate {
            if (!wants) return AutoOnGate.Skip(AutoOnSkip.Declined)
            if (!canWrite) return AutoOnGate.Skip(AutoOnSkip.NoPermission)
            if (blocked != null || writes >= MAX_WRITES) return AutoOnGate.Skip(AutoOnSkip.Blocked)
            if (!wifi) return AutoOnGate.Skip(AutoOnSkip.NoWifi)
            val gap = gapAfter(writes)
            return if (sinceLastMs < gap) AutoOnGate.Wait(gap - sinceLastMs) else AutoOnGate.Act
        }
    }
}
