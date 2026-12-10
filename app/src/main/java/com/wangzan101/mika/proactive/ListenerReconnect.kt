// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.proactive

/**
 * What to do when the listener still isn't connected after asking the system to rebind. Pure logic; [ProactiveRuntime] follows it.
 *
 * "Asking the system to rebind" only works for a listener the system has marked as "paused", that is, one Mika itself asked to unbind (screen locked, fully exited).
 * For one the system failed to bind on its own, the request has no effect at all: some systems refuse to bind a listener when the app isn't running and isn't allowed to auto-start, and never retry
 * (this happens after boot and after a force stop); later the user opens Mika, the listener is authorized, not connected and not "paused", and no request will connect it.
 * In that case first ask the system to unbind it by component name, which puts it in "paused", and then ask to rebind; only then does the system really bind, and since Mika is running right now, the bind succeeds.
 *
 * Only done when all of these hold: watching, screen not locked (while locked it shouldn't be connected anyway), not connected, and notification access still granted;
 * and the system has the unbind-by-component-name API (from [SDK_BY_NAME]). On older systems there is no way, so keep waiting for the system to bind on its own.
 * Doing it once more when the system is just slow to bind does no harm: the bind in progress completes as usual; if it is already bound and only the connected callback is late,
 * it disconnects and reconnects one extra time, and duplicates from the catch-up are stopped by deduplication.
 */
object ListenerReconnect {
    /** How long to wait after asking to rebind before looking again; a normal connection takes under a second. */
    const val WAIT_MS = 3_000L
    /** The unbind-by-component-name API exists from this system version on. */
    const val SDK_BY_NAME = 34

    enum class Step {
        /** Do nothing. */
        None,
        /** Ask the system to unbind by component name, then ask to rebind. */
        Reregister,
    }

    fun next(watching: Boolean, locked: Boolean, connected: Boolean, authorized: Boolean, sdk: Int): Step =
        if (watching && !locked && !connected && authorized && sdk >= SDK_BY_NAME) Step.Reregister else Step.None
}
