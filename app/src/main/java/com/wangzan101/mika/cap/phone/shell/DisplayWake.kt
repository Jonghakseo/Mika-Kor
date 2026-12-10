// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.shell

import android.util.Log
import java.lang.reflect.Method

/**
 * Wakes the display group (power group) a display belongs to, by display ID, leaving other groups alone. Two uses:
 * - Main screen (DEFAULT_DISPLAY): turns on the user's screen before unlocking, see [DeviceUnlockInput.wake].
 * - Mika's own virtual display (its own group): when the phone is locked or the main screen is off, the system puts this group to sleep too, InputDispatcher treats it as non-interactive,
 *   and injected touches are silently dropped; reporting user activity per display ([DisplayAwake]) can't wake a group that is already asleep, and a wake without a display ID only turns on the main screen.
 *   Only the virtual display's group is woken; the main screen stays dark. See [DisplayAwake.beforeUse].
 *
 * From Android 16, AOSP has on IPowerManager
 * `wakeUpWithDisplayId(long time, int reason, String details, String opPackageName, int displayId)`
 * (Android 13–15 only have the 4-argument `wakeUp` without a display ID, which only wakes the default group); it needs DEVICE_POWER, which shell has. When the group is already awake the system does nothing.
 * Does not check the system version, only looks the method up by signature: if the vendor ported it, it is used; if it is not found or the call fails, returns false.
 */
internal object DisplayWake {
    /** PowerManager.WAKE_REASON_APPLICATION (hidden constant) */
    const val WAKE_REASON_APPLICATION = 2
    private const val TAG = "MikaShell"

    private val SIGNATURE = arrayOf<Class<*>>(Long::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!,
        String::class.java, String::class.java, Int::class.javaPrimitiveType!!)

    /** The wake method with a display ID on IPowerManager; null when missing (older versions, or a vendor changed the signature). */
    fun method(cls: Class<*>): Method? = cls.methods.firstOrNull {
        it.name == "wakeUpWithDisplayId" && it.parameterTypes.contentEquals(SIGNATURE)
    }

    /**
     * Turns on the main screen before unlocking: tries the wake with a display ID first, but its not throwing does not mean the screen is on (the vendor's old wakeUp may do extra handling that the display-ID path is not wired to).
     * It only counts if [mainOn] shows the main screen really on within [settleMs]; otherwise go through [legacy] as before (a global wake such as a WakeLock, with no side effect when the screen is already on).
     */
    fun wakeMain(perDisplay: () -> Boolean, mainOn: () -> Boolean, legacy: () -> Boolean,
        sleep: (Long) -> Unit, settleMs: Long = MAIN_SETTLE_MS, pollMs: Long = MAIN_POLL_MS): Boolean {
        if (perDisplay()) {
            var waited = 0L
            while (true) {
                if (mainOn()) return true
                if (waited >= settleMs) break
                sleep(pollMs); waited += pollMs
            }
        }
        return legacy()
    }

    const val MAIN_SETTLE_MS = 400L
    const val MAIN_POLL_MS = 50L

    /** Wakes the group [displayId] belongs to with [method]; true on success, false when the method is missing or the call fails (does not fall back to another wake). */
    fun wake(power: Any?, method: Method?, opPackageName: String, now: Long, displayId: Int): Boolean {
        if (power == null || method == null) return false
        return try {
            method.invoke(power, now, WAKE_REASON_APPLICATION, "mika:wake", opPackageName, displayId)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "wakeUpWithDisplayId($displayId) failed", t)
            false
        }
    }
}
