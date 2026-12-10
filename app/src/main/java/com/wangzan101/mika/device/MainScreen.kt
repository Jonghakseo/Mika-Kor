// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.device

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.Display

/**
 * Whether the main screen (DEFAULT_DISPLAY, the screen the user is looking at in their hand) is on.
 *
 * [PowerManager.isInteractive] means "any display group is awake": it is also true when Mika's own kept-awake virtual display (a group of its own, see
 * [com.wangzan101.mika.cap.phone.shell.DisplayAwake]), the secondary screen of a model with one, or an external display is awake,
 * while the main screen is actually dark; and no SCREEN_OFF broadcast comes then either. So "is the main screen on" is judged by the main screen's own [Display.getState],
 * falling back to [PowerManager.isInteractive] when that can't be read (no main screen, unknown state).
 * When a foldable switches between inner and outer screens, DEFAULT_DISPLAY moves to the one in use, so the check still holds.
 */
class MainScreen(context: Context) {
    private val displays = context.getSystemService(DisplayManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)

    private fun state(): Int? = runCatching { displays?.getDisplay(Display.DEFAULT_DISPLAY)?.state }.getOrNull()

    val on: Boolean get() = isOn(state()) { power?.isInteractive == true }

    /**
     * Call [onChange] (main thread) whenever the main screen state changes; returns a way to unregister. Fills the broadcasts' gap: no SCREEN_OFF when the main screen turns off while another display group is awake.
     * Only called when the state really changed; changes such as refresh rate do not count.
     */
    fun watch(onChange: () -> Unit): () -> Unit {
        val dm = displays ?: return {}
        var last = state()
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayChanged(displayId: Int) {
                if (displayId != Display.DEFAULT_DISPLAY) return
                val now = state()
                if (now != last) { last = now; onChange() }
            }
            override fun onDisplayAdded(displayId: Int) {}
            override fun onDisplayRemoved(displayId: Int) {}
        }
        runCatching { dm.registerDisplayListener(listener, Handler(Looper.getMainLooper())) }.onFailure { return {} }
        return { runCatching { dm.unregisterDisplayListener(listener) } }
    }

    companion object {
        /** Following AOSP Display.isOnState: ON / VR / ON_SUSPEND count as on; OFF / DOZE (always-on display) / DOZE_SUSPEND count as off; anything else (UNKNOWN, unreadable) falls back to [interactive]. */
        internal fun isOn(state: Int?, interactive: () -> Boolean): Boolean = when (state) {
            Display.STATE_ON, Display.STATE_VR, Display.STATE_ON_SUSPEND -> true
            Display.STATE_OFF, Display.STATE_DOZE, Display.STATE_DOZE_SUSPEND -> false
            else -> interactive()
        }
    }
}
