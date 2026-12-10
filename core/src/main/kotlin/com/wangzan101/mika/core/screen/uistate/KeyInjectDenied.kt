// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.uistate

import com.wangzan101.mika.core.prompt.Feedback

/**
 * The result rewritten for the model when a key press in an action was refused by the system for lack of injection permission (see [com.wangzan101.mika.core.device.shell.KeyInjection]):
 * a failure gets the error code [REASON] and says clearly that the system refused it and retrying won't help; a success (done another way) gets a one-line reminder attached.
 * [fix] is the fix for the user (naming the specific switch for the vendor, localized text), attached as is for the model to pass on to the user.
 */
object KeyInjectDenied {
    const val REASON = "key_inject_denied"

    fun annotate(r: ActionResult, fix: String?): ActionResult = when (r) {
        is ActionResult.Failed ->
            if (r.reason == "ref_expired") r
            else ActionResult.Failed(REASON, listOfNotNull(fix, r.hint).joinToString(" ").ifEmpty { null })
        is ActionResult.Ok -> r.copy(hint = listOfNotNull(r.hint, Feedback["key_inject_denied"], fix).joinToString(" "))
    }
}
