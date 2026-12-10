// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.selfcheck

import com.wangzan101.mika.core.selfcheck.Advice
import com.wangzan101.mika.core.selfcheck.CheckOutcome

/**
 * Verdict for "main screen undisturbed". When the virtual display has no focus of its own (below Android 14, or the system didn't grant this flag),
 * keys and input may land on the main screen, and the main screen's top task changing with them is a known system limitation: state the changed checkpoints plainly,
 * but report partial support, with the same advice as the virtual display item; it only fails if it was disturbed despite having its own focus.
 */
internal object MainScreenOutcome {
    fun of(changed: List<String>, focusShared: Boolean, who: String): CheckOutcome {
        if (changed.isEmpty()) return CheckOutcome.pass("top task unchanged ($who stayed on top)")
        val detail = "top task changed during: ${changed.joinToString()}"
        return if (focusShared) CheckOutcome.partial("$detail (virtual display has no own focus)", Advice.FocusShared)
        else CheckOutcome.fail(detail, Advice.MainScreenChanged)
    }
}
