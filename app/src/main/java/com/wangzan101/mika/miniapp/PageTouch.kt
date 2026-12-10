// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.miniapp

import android.os.SystemClock
import com.wangzan101.mika.core.miniapp.PageCaller
import java.util.concurrent.atomic.AtomicLong

/**
 * Record of "the user just tapped" on a mini app page (design doc §6: ask_mika is a dispatch made while the user is present).
 * [touched] is called only by native code on a real touch, a confirm key or an accessibility click (see PageView in MiniAppActivity); page scripts can't reach it and can't fake it.
 * [takeTouch] takes that tap and returns true if there was one within [WINDOW_MS]: one tap lets through only one dispatch; expired ones are cleared as well.
 * Time is milliseconds since boot ([now]), so changing the system time has no effect.
 */
class PageTouch(private val now: () -> Long = SystemClock::uptimeMillis) : PageCaller {
    private val last = AtomicLong(NONE)

    fun touched() {
        last.set(now())
    }

    override fun takeTouch(): Boolean {
        val at = last.getAndSet(NONE)
        return at != NONE && now() - at in 0..WINDOW_MS
    }

    companion object {
        /** How long after a tap a dispatch started by the page still counts as the user's tap: a button's click handler usually calls the bridge within tens of milliseconds; this leaves ample margin for slow phones. */
        const val WINDOW_MS = 2_000L
        private const val NONE = Long.MIN_VALUE
    }
}
