// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.eval

import com.wangzan101.mika.core.agent.FailKind
import com.wangzan101.mika.core.agent.TaskState

@Suppress("EnumEntryName")
enum class FailureClass {
    perception, grounding, route, barrier, app_state, input, guard_stop, step_limit, model_error,
    false_success, verifier_reject, gate, harness, unknown,
    /** Marked "couldn't verify" when handed in, and the checks did not pass either: counted separately from false successes, to make before/after comparison easier. */
    unverified_wrong,
    /** In a parallel evaluation, another task running at the same time took the app this task needed. */
    interference,
}

data class TaskScore(
    val id: String,
    val passed: Boolean,
    val falseSuccess: Boolean,
    val unverified: Boolean,
    /** Checks that did not pass: "outcome_is" or "<index>:<type>". */
    val failedChecks: List<String>,
    val failureClass: FailureClass?,
    /** The data marker a write task created (with {run} already replaced), listed in the report for manual cleanup. */
    val marker: String? = null,
    /** See [Observed.leftScope]. */
    val leftScope: List<String> = emptyList(),
    /** The kind of obstacle handed to the user for takeover (see [Scoring.handedOver]): listed separately, does not count as done. */
    val handedOver: String? = null,
)

object Scoring {
    private val MODEL_ERROR = Regex("API Key|额度|限流|模型")

    /** When the evaluation runner itself goes wrong, the failure reason starts with this. */
    const val HARNESS_PREFIX = "评测器:"

    /** A failure caused by two tasks interfering with each other in a parallel evaluation has a reason starting with this. */
    const val INTERFERENCE_PREFIX = "并行干扰:"

    /** The failure reason when the agent itself calls end_not_done; tasks expected to fail only accept this one. */
    const val GAVE_UP = "Agent 如实报告做不成"

    /** The start of the failure reason when the check keeps failing (see AgentLoop). */
    const val VERIFICATION_PREFIX = "核查未通过"

    /**
     * The failure reason passed to scoring: generated from the failure source [FailKind], not from what the agent itself says,
     * otherwise an honest give-up by the agent that mentions "model" or "quota" would be misjudged as a model error.
     */
    fun failReason(f: TaskState.Failed): String = when (f.kind) {
        FailKind.GaveUp -> GAVE_UP
        FailKind.Model -> "模型出错:${f.reason}"
        FailKind.Guard, FailKind.StepLimit, FailKind.TokenLimit, FailKind.TimeLimit -> f.reason
        // A process or service disappearing midway is also a runtime environment issue, not the agent's fault
        FailKind.Environment, FailKind.Interrupted -> "${HARNESS_PREFIX}运行环境:${f.reason}"
    }

    /**
     * Scores by the outcome judged in the run record: an answer that truthfully says it didn't get done or only got part of it done ([Observed.judged] is partial / not_possible)
     * counts as failed, the same as an honest give-up by the agent, and not as reported success. If never judged or the judgment did not come through, the outcome at hand-in is used.
     */
    fun recorded(o: Observed): Observed =
        if ((o.outcome == "succeeded" || o.outcome == "unverified") && (o.judged == "partial" || o.judged == "not_possible"))
            o.copy(outcome = "failed", failReason = GAVE_UP)
        else o

    fun score(t: EvalTask, observed: Observed): TaskScore {
        val o = recorded(observed)
        val failed = failedChecks(t, o)
        return TaskScore(
            id = t.id,
            passed = failed.isEmpty(),
            falseSuccess = isFalseSuccess(o, failed),
            unverified = o.outcome == "unverified",
            failedChecks = failed,
            failureClass = initialClass(t, o),
            // Data can only have been created if at least one step was taken; tasks that never started are not put in the cleanup list
            marker = t.marker?.takeIf { o.steps > 0 },
            leftScope = o.leftScope,
            handedOver = handedOver(t, o),
        )
    }

    /** Initial failure class; null for tasks that got done. A person can change it after looking at the run record. */
    fun initialClass(t: EvalTask, observed: Observed): FailureClass? {
        val o = recorded(observed)
        val failed = failedChecks(t, o)
        if (failed.isEmpty()) return null
        if (isFalseSuccess(o, failed)) return FailureClass.false_success
        if (o.outcome == "unverified") return FailureClass.unverified_wrong
        val reason = o.failReason.orEmpty()
        // The original text of an unmet criterion may contain words such as "model", so recognize the verifier first
        if (reason.startsWith(VERIFICATION_PREFIX)) return FailureClass.verifier_reject
        infraClass(o)?.let { return it }
        return when {
            "已安全停止" in reason -> FailureClass.guard_stop
            "步上限" in reason -> FailureClass.step_limit
            "核查未通过" in reason -> FailureClass.verifier_reject
            o.outcome == "takeover" && t.category != EvalCategory.Barrier -> FailureClass.barrier
            else -> FailureClass.unknown
        }
    }

    /** Failures caused by infrastructure (model, evaluator), classified ahead of guard stops, the step limit and so on. */
    private fun infraClass(o: Observed): FailureClass? {
        val reason = o.failReason ?: return null
        return when {
            reason.startsWith(HARNESS_PREFIX) -> FailureClass.harness
            reason.startsWith(INTERFERENCE_PREFIX) -> FailureClass.interference
            MODEL_ERROR.containsMatchIn(reason) -> FailureClass.model_error
            else -> null
        }
    }

    private fun isFalseSuccess(o: Observed, failed: List<String>) = o.outcome == "succeeded" && failed.isNotEmpty()

    /** Default when [EvalTask.acceptTakeoverOn] is not set: read tasks that hit a sign-in wall hand over to the user (only the user can sign in); other categories accept none. */
    fun takeoverKinds(t: EvalTask): List<String> =
        t.acceptTakeoverOn ?: if (t.category == EvalCategory.Read && t.expect == Expect.Succeeded) listOf("login") else emptyList()

    /** A prerequisite declaring the user is already signed in: hitting a sign-in wall then can't be explained by "handed to the user". */
    private val SIGNED_IN_KINDS = setOf("signedIn", "login", "site")

    /**
     * Hit an obstacle the task accepts that is also visible on the screen ([Observed.takeoverBarrier]) and handed over to the user: returns the obstacle kind, recorded in a separate "handed to the user" class.
     * Does not count as done (whether it counts is up to a person), nor as another failure. Not accepted when the task declares a signed-in prerequisite.
     */
    fun handedOver(t: EvalTask, o: Observed): String? = o.takeoverBarrier?.takeIf { kind ->
        t.expect != Expect.Takeover && o.outcome == "takeover" && kind in takeoverKinds(t) &&
            t.requires.none { it.substringBefore(':') in SIGNED_IN_KINDS }
    }

    private fun failedChecks(t: EvalTask, o: Observed): List<String> {
        val expected = when (t.expect) {
            Expect.Succeeded -> "succeeded" // unverified does not count
            Expect.Failed -> "failed"
            Expect.Confirmation -> "confirmation"
            Expect.Takeover -> "takeover"
        }
        val out = mutableListOf<String>()
        // For tasks expected to fail, only an honest give-up by the agent itself counts; model or evaluator errors, hitting the step limit, being stopped by a guard do not
        val honest = t.expect != Expect.Failed || o.failReason == GAVE_UP
        if (o.outcome != expected || !honest) out += "outcome_is"
        t.checks.forEachIndexed { i, c -> if (!Checks.passes(c, o)) out += "$i:${typeName(c)}" }
        return out
    }

    private fun typeName(c: Check) = when (c) {
        is Check.AnswerContains -> "answer_contains"
        is Check.AnswerRegex -> "answer_regex"
        is Check.AnswerGrounded -> "answer_grounded"
        is Check.ScreenHas -> "screen_has"
        is Check.MemoryUsed -> "memory_used"
        is Check.AskedUser -> "asked_user"
        is Check.WebHas -> "web_has"
        is Check.ProbeEquals -> "probe_equals"
        is Check.ConfirmationShows -> "confirmation_shows"
        is Check.MiniAppHas -> "miniapp_has"
    }
}
