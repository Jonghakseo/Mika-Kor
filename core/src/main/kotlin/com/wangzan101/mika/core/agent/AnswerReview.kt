// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.run.record.Redactor
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.tool.ToolDispatcher
import com.wangzan101.mika.core.safety.verify.AnswerSource
import com.wangzan101.mika.core.safety.verify.AnswerSources
import com.wangzan101.mika.core.safety.verify.Criteria
import com.wangzan101.mika.core.safety.verify.Grounding
import com.wangzan101.mika.core.safety.verify.Verdict
import com.wangzan101.mika.core.safety.verify.Verification
import com.wangzan101.mika.core.safety.verify.Verifier
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The task situation the check looks at before the answer is handed over. */
internal data class ReviewFacts(
    /** This task called tools (if not, it is chat or common knowledge with no material to check). */
    val acted: Boolean,
    /** Did something outward or irreversible (let such an action through, or handed payment to the user). */
    val outward: Boolean,
    /** Nothing was read again after the most recent state-changing action: nobody has seen the result the answer states. */
    val unreadChange: Boolean,
)

/**
 * The check before the final answer is handed over. Driven by risk, no back-and-forth sending back:
 * - No tool at all called in this task (chat, common knowledge, answerable from the conversation): not checked, counts as not checked.
 * - Literal check ([Grounding.check]): numbers, IDs, dates, quotes and written-out arithmetic (a operator b = c) in the answer must appear verbatim in material read in this task.
 *   If the answer contains such facts and all match, it counts as verified; if it contains no such facts, there is nothing literal to check, and it counts as not checked.
 * - Did something outward or irreversible, nothing read again after the most recent state-changing action, or the literal check has mismatches: the check model ([Verifier]) is called; only its pass counts as verified.
 * When the conclusion has mismatches ([Review.gaps], [Review.objections]), the loop sends it back to the model once; if still not fixed, these parts are marked unconfirmed and handed over (see AgentLoop).
 * Sources ([Review.sources]) are also found here by code ([AnswerSources]).
 */
internal class AnswerReview(
    private val tools: ToolDispatcher,
    private val verifier: Verifier?,
    private val emit: (RunEvent) -> Unit,
    private val now: () -> Long,
) {
    /** The product path only sorts out the provenance and no longer starts another check round for the final reply. */
    suspend fun sourcesOnly(goal: String, answer: String, media: Map<Int, List<Int>>): List<AnswerSource> =
        AnswerSources.of(tools.evidence(fresh = false).ledger, goal, answer, media)

    /**
     * [gaps] are the parts of the answer not found in the material read, [objections] are the check model's reasons for judging it not done; together they make [unconfirmed].
     * [reviewed] false means nothing was checked (nothing checkable, and the check model was not called); [verified] is true only when checked and everything matched.
     * [note] is why the checker could not verify; [verdict] is the check model's conclusion (null when it was not called).
     */
    class Review(
        val gaps: List<String> = emptyList(), val objections: List<String> = emptyList(), val sources: List<AnswerSource> = emptyList(),
        val reviewed: Boolean = true, val verified: Boolean = true, val note: String? = null, val verdict: Verdict? = null,
    ) {
        val unconfirmed: List<String> get() = (gaps + objections).distinct()
    }

    /** Checks the answer [answer] given at step [step]. [media]: frame IDs saved at each step; [verifying]: called first when the check model is to be called (the UI shows "Checking the result"). */
    suspend fun review(
        goal: String, answer: String, step: Int, facts: ReviewFacts, earlierGoals: List<String>, media: Map<Int, List<Int>>, verifying: () -> Unit,
    ): Review {
        if (!facts.acted) return Review(reviewed = false, verified = false)
        val v = verifier
        // The literal check only looks at the ledger (the latest read is already in it) and does not read again; the current screen is read again only when the check model is called
        val read = tools.evidence(fresh = false)
        val sources = AnswerSources.of(read.ledger, goal, answer, media)
        val g = Grounding.check(goal, answer, read.sources(read.ledger.forAnswer(goal, answer)), read.today)
        val gaps = g.unmatched.map { it.text }.distinct()
        val risky = facts.outward || facts.unreadChange
        emit(RunEvent.AnswerCheck(now(), step, g.claims.size, gaps.map(::detail), risky))
        val literalOk = gaps.isEmpty() && g.claims.isNotEmpty()
        if (!risky && gaps.isEmpty()) return Review(sources = sources, reviewed = literalOk, verified = literalOk)
        if (v == null) return Review(gaps = gaps, sources = sources, reviewed = literalOk || gaps.isNotEmpty(), verified = literalOk)
        verifying()
        val ev = tools.evidence(withImage = v.wantsImage)
        val r = v.verify(goal, Criteria.of(goal, facts.outward), answer, ev, earlierGoals)
        emit(RunEvent.Verifier(now(), r.verdict.wire, RunEvent.clip(Redactor.text(detailOf(r).toString())), step))
        return when (r.verdict) {
            Verdict.Pass -> Review(sources = sources, verdict = r.verdict)
            // The criteria are just the user's own words, so the unmet "criterion" is the words themselves: what explains it is the reason the checker gives
            Verdict.Fail -> Review(gaps = gaps, objections = listOf(r.reason).filter(String::isNotBlank), sources = sources, verified = false, verdict = r.verdict)
            Verdict.CannotVerify -> (gaps + r.notFound).distinct().let { missing ->
                Review(gaps = missing, sources = sources, verified = false, note = r.reason, verdict = r.verdict)
            }
        }
    }

    private fun detail(s: String) = RunEvent.clip(Redactor.text(s))

    private fun detailOf(v: Verification) = buildJsonObject {
        put("reason", v.reason)
        v.groundedBy?.let { put("groundedBy", it) }
        if (v.notFound.isNotEmpty()) put("notFound", JsonArray(v.notFound.map(::JsonPrimitive)))
        put("checks", JsonArray(v.checks.map { c ->
            buildJsonObject { put("criterion", c.criterion); put("status", c.status); c.quote?.let { put("quote", it) } }
        }))
    }
}
