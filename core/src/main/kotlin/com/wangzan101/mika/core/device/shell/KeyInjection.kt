// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.device.shell

/**
 * Result of the built-in helper injecting keys (Back, Delete, Ctrl+A/V, keyboard typing), reported to Mika through `IMikaShell.keyInjectState` (#1107).
 * Injecting keys as shell needs `INJECT_EVENTS`; some systems add a separate security switch in Developer options (such as "USB debugging (Security settings)"),
 * and while it is off shell lacks this permission and the system always rejects injection with a SecurityException. Taps and scrolls go through accessibility gestures first and aren't affected,
 * so only keys fail, which have to be recognized separately so the user can be told where to turn it on.
 */
object KeyInjection {
    /** No key injected yet, and no permission problem found. */
    const val UNKNOWN = 0
    /** The latest key injection was delivered successfully. */
    const val OK = 1
    /** The latest key injection was rejected by the system for lack of permission. */
    const val DENIED = 2
    /** No key injected yet, but the helper was found to lack INJECT_EVENTS (injection will most likely be rejected). */
    const val NOT_GRANTED = 3

    /** The line in "Copy diagnostics"; [state] null means the helper isn't connected or couldn't be asked. */
    fun diagnostics(state: Int?): String = when (state) {
        null -> "unknown (helper not connected)"
        OK -> "ok"
        DENIED -> "DENIED by Android (helper lacks INJECT_EVENTS; a Developer options security switch is off)"
        NOT_GRANTED -> "not tried yet; helper lacks INJECT_EVENTS (key presses will likely be refused)"
        else -> "not tried yet"
    }
}
