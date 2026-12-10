// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.uistate

import com.wangzan101.mika.core.prompt.Feedback

/**
 * Typing into an input field not visible in the tree (the app draws its own UI, so the tree has no input field, but it may hold focus):
 * the text is pasted in through the clipboard; the text in the field cannot be read back, so all that can be done is compare the on-screen text read (OCR) before and after typing.
 * No input method needs to be showing: select-all and paste keys go to the focused window on this screen, and a focused field pastes even without the input method.
 */
object UnseenField {
    private const val NO_FOCUS = "no_focus"
    /** Typing at a point, and nothing at all changed after pasting: there is no field that accepts typing at that point. */
    const val POINT_NOT_TYPED = "point_not_typed"

    /**
     * What to report after pasting. [keyboardUp]: an input method was showing on this screen before pasting (focus really is on some field).
     * No input method showing and the on-screen text did not change at all (MISMATCH): most likely focus is not on a field; report no_focus, ask the model to tap the field first, and do not blindly paste again;
     * with an input method showing, hand back the check result as usual (if the text did not go in, the input tool reports it).
     * [atPoint]: the model's point was tapped first and then pasted; nothing changed at all means that point did not take the text (whether or not an input method was showing); report [POINT_NOT_TYPED], ask the model to find the field again, no automatic retry.
     */
    fun typed(
        text: String, before: List<VisibleTextLine>?, after: List<VisibleTextLine>?, changed: Boolean, keyboardUp: Boolean, atPoint: Boolean = false,
    ): ActionResult {
        val v = verify(text, before, after, changed)
        if (v == Verification.MISMATCH && atPoint) return ActionResult.Failed(POINT_NOT_TYPED, Feedback["type.point_not_typed"])
        if (v == Verification.MISMATCH && !keyboardUp) return ActionResult.Failed(NO_FOCUS, Feedback["type.unseen_not_focused"])
        return ActionResult.Ok(changed = changed, verification = v, hint = Feedback["type.unseen_pasted"])
    }

    /** What to report after select-all plus the delete key: with no input method showing and no change at all in the UI, same as [typed], ask the model to tap the field first; otherwise hand it back as is, with how to clear attached. [atPoint] as in [typed]. */
    fun cleared(r: ActionResult, keyboardUp: Boolean, atPoint: Boolean = false): ActionResult = when {
        r !is ActionResult.Ok -> r
        r.changed == false && atPoint -> ActionResult.Failed(POINT_NOT_TYPED, Feedback["clear.point_not_cleared"])
        r.changed == false && !keyboardUp -> ActionResult.Failed(NO_FOCUS, Feedback["clear.unseen_not_focused"])
        else -> r.copy(hint = Feedback["clear.unseen_cleared"])
    }

    /** Tapping that point switched to [pkg] (it hit a link or button): nothing was typed; ask the model to go back and find the field again. */
    fun tapSwitched(pkg: String): ActionResult = ActionResult.Failed(POINT_NOT_TYPED, Feedback.format("type.point_switched", "pkg" to pkg))

    /** When the text to check (after removing whitespace and punctuation) is longer than this, only [PROBE] characters at the start and at the end are checked: OCR often misreads a few characters in the middle of long sentences. */
    private const val LONG = 16
    private const val PROBE = 6

    /**
     * Check result: [Verification.MATCH] when this text appears on screen one more time after typing than before; MISMATCH when text was read both before and after, the text is the same, and neither the UI nor the frame moved (it did not go in);
     * everything else (one of the reads got no text, or something changed but the text cannot be found) is UNKNOWN, no guessing. [changed]: the UI or the frame changed between before and after typing.
     */
    fun verify(typed: String, before: List<VisibleTextLine>?, after: List<VisibleTextLine>?, changed: Boolean): Verification {
        val want = key(typed)
        if (after != null && before != null && want.isNotEmpty()) {
            val probes = if (want.length <= LONG) listOf(want) else listOf(want.take(PROBE), want.takeLast(PROBE))
            val a = joined(after); val b = joined(before)
            if (probes.all { count(a, it) > count(b, it) }) return Verification.MATCH
        }
        if (!changed && after != null && before != null && joined(after) == joined(before)) return Verification.MISMATCH
        return Verification.UNKNOWN
    }

    /** Removes lines whose center falls inside [box] ([l,t,r,b] in 0–999, such as the input method window): text on the keyboard and candidate words do not count as text in the field. */
    fun outside(lines: List<VisibleTextLine>, box: List<Int>?): List<VisibleTextLine> {
        if (box == null || box.size != 4) return lines
        return lines.filterNot { l ->
            l.bounds.size == 4 && (l.bounds[0] + l.bounds[2]) / 2 in box[0]..box[2] && (l.bounds[1] + l.bounds[3]) / 2 in box[1]..box[3]
        }
    }

    /** Joined top to bottom, left to right; OCR splits a sentence into several lines and also misreads punctuation and spaces, so only letters, digits and Chinese characters are compared. */
    private fun joined(lines: List<VisibleTextLine>): String =
        lines.sortedWith(compareBy({ it.bounds.getOrElse(1) { 0 } }, { it.bounds.getOrElse(0) { 0 } })).joinToString("") { key(it.text) }

    private fun key(s: String) = s.lowercase().filter(Char::isLetterOrDigit)

    private fun count(hay: String, needle: String): Int {
        var n = 0; var i = hay.indexOf(needle)
        while (i >= 0) { n++; i = hay.indexOf(needle, i + needle.length) }
        return n
    }
}
