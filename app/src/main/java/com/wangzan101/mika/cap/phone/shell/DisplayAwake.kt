// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.shell

import java.lang.reflect.Method

/**
 * Keep Mika's virtual display on. A display created with OWN_DISPLAY_GROUP (trusted displays from Android 13) forms its own display group with its own screen-off timer;
 * injected input doesn't count as user activity, so if left alone the group goes to sleep when the screen-off time comes: frames are no longer composed, screenshots don't change, taps have no effect.
 * While the display exists, report user activity for it every [PERIOD_MS] (much shorter than the shortest screen-off time the system allows), and stop when the display is released.
 * When [poke] can't report (the system has no per-display reporting API), stop trying; the display is used as usual.
 *
 * When the device is locked or the main screen is off, the system puts this group to sleep too, reporting user activity can't wake it, and injected touches are dropped (#1058). While the main screen is off:
 * each round first wakes only this group by display ID ([wake], see [DisplayWake]; the system does nothing when the group is awake), and before injecting into or launching on this display, also
 * [beforeUse]: on first use after the main screen turned off, wake it and wait [SETTLE_MS] for it to recover. The main screen stays dark throughout.
 * When the system has no API to wake by display ID, [wake] returns false and things stay as they are, without switching to a global wake that would turn on the main screen.
 */
internal class DisplayAwake(
    /** Report one user activity for this display; returns false when it can't. */
    private val poke: (Int) -> Boolean,
    /** Run once right away and then every [PERIOD_MS]; returns a way to stop it. */
    private val repeat: (Runnable) -> () -> Unit,
    /** Wake only the group this display is in; returns false when there is no such path. */
    private val wake: (Int) -> Boolean = { false },
    /** Whether the main screen (DEFAULT_DISPLAY) is on; see [com.wangzan101.mika.device.MainScreen]. */
    private val mainOn: () -> Boolean = { true },
    private val now: () -> Long = { 0L },
    private val pause: (Long) -> Unit = {},
) {
    private val running = HashMap<Int, () -> Unit>()
    /** The time each display was first woken after the main screen turned off; cleared when the main screen turns on. Same lock as [running]. */
    private val woken = HashMap<Int, Long>()
    @Volatile private var unavailable = false

    fun start(displayId: Int) {
        if (unavailable) return
        val cancel = repeat(Runnable {
            if (!mainOn()) wakeGroup(displayId) else synchronized(running) { woken.clear() }
            if (!poke(displayId)) giveUp()
        })
        synchronized(running) { running.put(displayId, cancel) }?.invoke()
        // When reporting fails the very first time, giveUp may finish before registration: stop once more
        if (unavailable) stopAll()
    }

    /** Call before injecting input into [displayId] or launching an app on it. Does nothing for displays this class isn't keeping awake (the main screen, other owners' displays, displays without their own group). */
    fun beforeUse(displayId: Int) {
        if (displayId <= DEFAULT_DISPLAY || synchronized(running) { displayId !in running }) return
        if (mainOn()) { synchronized(running) { woken.clear() }; return }
        val at = synchronized(running) { woken[displayId] } ?: (if (wakeGroup(displayId)) now() else return)
        val left = at + SETTLE_MS - now()
        if (left > 0) pause(left)
    }

    private fun wakeGroup(displayId: Int): Boolean {
        if (!wake(displayId)) return false
        val t = now()
        synchronized(running) { if (displayId in running) woken.putIfAbsent(displayId, t) }
        return true
    }

    fun stop(displayId: Int) {
        synchronized(running) { woken.remove(displayId); running.remove(displayId) }?.invoke()
    }

    fun stopAll() {
        synchronized(running) { woken.clear(); running.values.toList().also { running.clear() } }.forEach { it() }
    }

    private fun giveUp() {
        unavailable = true
        stopAll()
    }

    companion object {
        const val PERIOD_MS = 4_000L
        /** How long to wait after waking for this display group to accept input again (measured at 300–450 ms in the issue). */
        const val SETTLE_MS = 500L
        private const val DEFAULT_DISPLAY = 0
        // PowerManager.USER_ACTIVITY_EVENT_TOUCH
        const val EVENT_TOUCH = 2
        // Display.DEFAULT_DISPLAY_GROUP (hidden constant)
        private const val DEFAULT_DISPLAY_GROUP = 0

        /**
         * Whether to report for this display: only when it really forms its own group. Reporting to the default group (the group the user's main screen is in) would keep the user's main screen on all the time.
         * [groupId] is null when it can't be read; then it is decided by whether the display was created with [ownGroupFlag].
         */
        fun needed(flags: Int, ownGroupFlag: Int, groupId: Int?): Boolean =
            flags and ownGroupFlag != 0 && groupId != DEFAULT_DISPLAY_GROUP

        /**
         * The overload in IPowerManager that reports user activity per display, `userActivity(int displayId, long time, int event, int flags)` (Android 12 and later);
         * null when only the old overload without a display ID exists: it reports to the default group and would keep the user's main screen on, so it is not used.
         */
        fun userActivityMethod(cls: Class<*>): Method? = cls.methods.firstOrNull {
            it.name == "userActivity" && it.parameterTypes.contentEquals(PER_DISPLAY)
        }

        private val PER_DISPLAY = arrayOf<Class<*>>(Int::class.javaPrimitiveType!!, Long::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)
    }
}
