// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.device.shell

/** The pairing code and port read from the system pairing window; null when not read or ambiguous. */
data class PairingScreenReading(val code: String?, val port: Int?)

/** Pairs with the code that was read; when [port] is null the discovered pairing port is used. */
data class PairingAttempt(val code: String, val port: Int?)

/**
 * Recognizes the pairing code and "IP:port" from all the text in a window. Only goes by the shape of the text, not by control ids, UI language or any particular layout:
 * the pairing code is a piece of text that is exactly 6 digits (spaces in between allowed); the port is the number after the colon in "IPv4:port" or "[IPv6]:port".
 * If two different codes or ports appear in the same window, treat it as not read; better to fall back to the user entering it by hand.
 */
object PairingScreen {
    private val CODE = Regex("""\d{6}""")
    private val IPV4_PORT = Regex("""(?<![\w.:])(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3}):(\d{1,5})(?![\w.:])""")
    private val IPV6_PORT = Regex("""\[[0-9A-Fa-f]*:[0-9A-Fa-f:.]*(?:%[\w.]+)?]:(\d{1,5})(?![\w.:])""")

    fun read(texts: List<String>): PairingScreenReading {
        val codes = texts.mapNotNull { t -> t.filterNot { it.isWhitespace() }.takeIf { CODE.matches(it) } }.toSet()
        val ports = texts.flatMap(::ports).toSet()
        return PairingScreenReading(codes.singleOrNull(), ports.singleOrNull())
    }

    private fun ports(text: String): List<Int> {
        val v4 = IPV4_PORT.findAll(text)
            .filter { m -> (1..4).all { m.groupValues[it].toInt() <= 255 } }
            .map { it.groupValues[5] }
        val v6 = IPV6_PORT.findAll(text).map { it.groupValues[1] }
        return (v4 + v6).mapNotNull { p -> p.toIntOrNull()?.takeIf { it in 1..65535 } }.toList()
    }

    /**
     * Whether to pair with the code that was read: there is a code, there is a port (read from the screen, or the pairing window was found), this code hasn't been tried,
     * and the helper is waiting to pair (not pairing already and not already done). With a wrong code the same code is not tried again; wait for the pairing window to show a new one.
     */
    fun attempt(
        reading: PairingScreenReading,
        portFound: Boolean,
        status: BuiltinShellStatus,
        tried: Set<String>,
        paused: Boolean = false,
    ): PairingAttempt? {
        if (paused) return null
        val code = reading.code ?: return null
        if (code in tried) return null
        if (reading.port == null && !portFound) return null
        val waiting = when (status) {
            BuiltinShellStatus.NotPaired, BuiltinShellStatus.WirelessDebuggingOff -> true
            is BuiltinShellStatus.Failed -> status.reason.duringPairing || status.fix == BuiltinShellFix.RePair
            // The user has paused Mika: don't pair with a code read from the screen.
            BuiltinShellStatus.Connecting, BuiltinShellStatus.Running, BuiltinShellStatus.Paused -> false
        }
        return if (waiting) PairingAttempt(code, reading.port) else null
    }
}
