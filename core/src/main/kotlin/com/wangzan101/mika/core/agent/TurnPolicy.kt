// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.model.ToolSpec
import com.wangzan101.mika.core.prompt.Feedback
import com.wangzan101.mika.core.tool.Verb

/** A reminder the loop sends to the model: the source label and body (wrapped into context by [ContextBuilder.notice]). */
internal data class Notice(val source: String, val text: String)

/** The snapshot the turn policy looks at: which step, and the step limit. */
internal data class TurnSnapshot(val step: Int, val maxSteps: Int)

/** The same rule as in the base prompt: if the requested result lacks the needed feature, item or value, it can't be done; only when asking "is there any" is an app search that clearly says none the answer. */
internal val ANSWER_OR_FAILURE: String get() = Feedback["answer_or_failure"]

/** Why further operation is forbidden and only one last chance to wrap up is given. */
internal enum class Closeout { StepLimit, Completed, NoNewData }

/**
 * Turn policy: whether to add a reminder at the start of each step (midway self-check), whether to remind or end when the reply is empty (or cut off by the output limit), how to remind when the check doesn't match,
 * and what to say and which tools to give in the final turn after the steps are used up. Pure function; looks only at what is passed in.
 * A reply without calls is itself the answer and is not handled here; only an empty reply gets a reminder, and only once.
 */
internal object TurnPolicy {
    /** Midway self-check: remind once when the steps used reach these fractions, to give up truthfully once everything has been searched. Tasks with too few steps get no reminder. */
    private val PROGRESS_CHECKS = listOf(0.5, 0.75)
    private const val PROGRESS_CHECK_MIN_STEPS = 10
    /** The final turn after the steps are used up offers only the give-up tool; the answer is written as text. */
    val FINAL_VERBS = setOf(Verb.EndNotDone)

    /** The reminder added before this step is sent to the model; null when none. */
    fun beforeStep(s: TurnSnapshot): Notice? {
        if (s.maxSteps < PROGRESS_CHECK_MIN_STEPS) return null
        val used = s.step - 1
        if (PROGRESS_CHECKS.none { (s.maxSteps * it).toInt() == used }) return null
        return Notice(Feedback["progress_source"],
            Feedback.format("progress_check", "used" to used, "max" to s.maxSteps, "answer_or_failure" to ANSWER_OR_FAILURE))
    }

    /**
     * The reply has neither calls nor text ([truncated]: the text was cut off by the output limit and is not a complete answer). [already] true means such a reply was just reminded once:
     * no reminder this time, return null, and the task ends here.
     */
    fun afterEmpty(already: Boolean, truncated: Boolean): Notice? =
        if (already) null else Notice(Feedback["nudge_source"], Feedback[if (truncated) "truncated_reply" else "empty_reply"])

    /**
     * The reminder when the answer check didn't match and it is sent back once: [gaps] are the spots not found in the material read, [objections] are the check model's reasons for judging it not done; they are stated separately.
     */
    fun unconfirmed(gaps: List<String>, objections: List<String> = emptyList()): Notice {
        val findings = listOfNotNull(
            gaps.takeIf { it.isNotEmpty() }?.let { Feedback.format("unconfirmed_gaps", "items" to it.joinToString("\n") { g -> "- $g" }) },
            objections.takeIf { it.isNotEmpty() }?.let { Feedback.format("unconfirmed_objection", "reasons" to it.joinToString("\n") { o -> "- $o" }) },
        ).joinToString("\n")
        return Notice(Feedback["unconfirmed_source"], Feedback.format("unconfirmed_nudge", "findings" to findings))
    }

    /** The answer body is not in the language of the user's message ([m] holds both families, see [ReplyLanguage]): send back once to rewrite the whole thing in the user's language. */
    fun language(m: ReplyLanguage.Mismatch): Notice =
        Notice(Feedback["language_source"], Feedback.format("language_nudge", "answer" to m.answer.display, "user" to m.user.display))

    /** A call to [tool] leaked into the reply body (see [LeakedToolCall]): send back once to call it again through the tool interface, or answer in text. */
    fun leakedToolCall(tool: String): Notice =
        Notice(Feedback["leaked_call_source"], Feedback.format("leaked_call_nudge", "tool" to tool))

    /** The user approved or answered ([what]), but then nothing was done before handing over the answer: remind once to do it, or to explain why not. */
    fun followUp(what: String): Notice = Notice(Feedback["followup_source"], Feedback.format("followup_nudge", "what" to what))

    /** The reminder before the final turn after the steps are used up. */
    fun finalTurn(): Notice = Notice(Feedback["final_source"], Feedback["final_turn"])

    /** The wrap-up after completion or after consecutive steps without new data: no more operation tools, but it can still hand over the result or truthfully report partial completion. */
    fun closeout(reason: Closeout, progress: RunProgress.Task? = null): Notice {
        val confirmed = progress?.display?.takeIf { it.isNotBlank() }?.let { "\nLatest confirmed progress: $it" }.orEmpty()
        return when (reason) {
            Closeout.StepLimit -> finalTurn()
            Closeout.Completed -> Notice(Feedback["closeout_source"], Feedback.format("completed_closeout", "progress" to confirmed))
            Closeout.NoNewData -> Notice(Feedback["closeout_source"],
                Feedback.format("no_new_data_closeout", "count" to NewDataTracker.LIMIT, "progress" to confirmed))
        }
    }

    /** Tools given to the model in the final turn: only giving up; if done, answer directly in text. */
    fun finalTools(specs: List<ToolSpec>, verbOf: (String) -> Verb?): List<ToolSpec> = specs.filter { verbOf(it.name) in FINAL_VERBS }
}
