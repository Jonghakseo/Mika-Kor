// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.selfcheck

/**
 * Pressing back in the self-check and waiting for the page to leave: a press made while the IME is up is used by Android to dismiss the IME (or first to clear uncommitted text) and doesn't count;
 * it only fails if the page is still there after [tries] presses with the IME not up. At most [maxPresses] presses in total, so it won't keep pressing if the IME can't be dismissed.
 */
internal object BackPresses {
    suspend fun until(
        tries: Int,
        maxPresses: Int,
        keyboardUp: suspend () -> Boolean,
        press: suspend () -> Unit,
        left: suspend () -> Boolean,
    ): Boolean {
        var counted = 0
        var presses = 0
        while (counted < tries && presses < maxPresses) {
            val keyboard = keyboardUp()
            press()
            presses++
            if (left()) return true
            if (!keyboard) counted++
        }
        return false
    }
}
