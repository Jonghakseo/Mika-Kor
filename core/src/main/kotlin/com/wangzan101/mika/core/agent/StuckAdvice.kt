// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.safety.guard.GuardVerdict
import com.wangzan101.mika.core.safety.guard.Severity
import com.wangzan101.mika.core.prompt.Feedback
import com.wangzan101.mika.core.tool.Verb
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Bookkeeping for stuck advice: how many times the guard reported a "stuck" kind of notice; how many times each piece of text was typed successfully in each place (app or website). */
internal data class StuckState(val warnings: Int = 0, val typed: Map<String, Int> = emptyMap())

/**
 * The facts an action (a single step, or a substep in a batch) hands to stuck advice: the guard's verdicts (action + target repeated, screen unchanged after acting, repeated reads while the page is unchanged),
 * the plain text typed successfully this time ([StuckAdvice.typedText]; null when it is not typing or it is a password field), and where it happened.
 */
internal data class StuckInput(val verdicts: List<GuardVerdict>, val typed: String?, val place: String?, val progressed: Boolean = false)

/**
 * Advice to the model when stuck (put into the advice field of the tool result): from the second stuck notice on, suggest giving up truthfully once everything has been searched;
 * when the same text is typed again in the same place (repeatedly searching the same few things with different words, which the guard's window can't see), say how many times it has already been typed.
 * Single steps and substeps in a batch go through the same logic. Pure function.
 */
internal object StuckAdvice {
    private val STUCK_CODES = setOf("no_progress", "no_new_state", "read_loop")

    /** Returns the bookkeeping afterwards and the advice to give (null when none). */
    fun next(s: StuckState, input: StuckInput): Pair<StuckState, String?> {
        val warnings = (if (input.progressed) 0 else s.warnings) + input.verdicts.count { it.severity == Severity.Warn && it.code in STUCK_CODES }
        var typed = if (input.progressed) emptyMap() else s.typed
        // Count by "current place + text": searching the same word in another app is not a repeat
        val again = input.typed?.let { t ->
            val key = "${input.place}\u0000$t"
            val n = (typed[key] ?: 0) + 1
            typed = typed + (key to n)
            if (n >= 2 && input.verdicts.any { it.code in STUCK_CODES })
                Feedback.format("repeated_input_advice", "text" to t, "times" to n, "answer_or_failure" to ANSWER_OR_FAILURE) else null
        }
        val advice = if (warnings >= 2 && input.verdicts.any { it.code in STUCK_CODES })
            Feedback.format("give_up_advice", "answer_or_failure" to ANSWER_OR_FAILURE) else again
        return StuckState(warnings, typed) to advice
    }

    /**
     * The text typed successfully this time (leading and trailing whitespace trimmed, empty does not count); null when it is not typing, did not succeed, or the port did not explicitly say "not a password field":
     * the hint would carry the original text, and tool results go into the run record.
     */
    fun typedText(verb: Verb?, args: JsonObject, content: JsonObject?): String? {
        if (verb != Verb.TypeText || content?.get("ok") != JsonPrimitive(true) || content["secret"] != JsonPrimitive(false)) return null
        return (args["text"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    }
}
