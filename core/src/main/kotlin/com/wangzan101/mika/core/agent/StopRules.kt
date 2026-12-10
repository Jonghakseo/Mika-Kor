// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.safety.guard.GuardVerdict
import com.wangzan101.mika.core.model.ModelError
import com.wangzan101.mika.core.tool.Outcome
import kotlinx.serialization.json.JsonPrimitive

/**
 * Stop rules: when and with what outcome a task ends (giving up, a guard stop, a model error, no answer given, steps used up). Finishing the job is not here:
 * a reply without tool calls is the answer, which the loop checks and hands over. Pure function; the explanation for the user in the outcome is not sent to the model.
 */
internal object StopRules {
    /** After an action has run: if it gave up, end by that; otherwise if a guard ([stop], the screen guard or the guard of a tool that does not touch the screen) stopped it, stop. Null when neither, and carry on. */
    fun afterAction(outcome: Outcome?, stop: GuardVerdict?): TaskState? = when (outcome) {
        is Outcome.Failure -> TaskState.Failed(outcome.message, FailKind.GaveUp)
        else -> stop?.let(::guard)
    }

    /** The final turn after the steps were used up called a tool (only end_not_done was offered): if it gave up, end by that; otherwise it counts as steps used up. */
    fun afterFinalTurn(outcome: Outcome?, maxSteps: Int): TaskState = when (outcome) {
        is Outcome.Failure -> TaskState.Failed(outcome.message, FailKind.GaveUp)
        else -> stepLimit(maxSteps)
    }

    fun stepLimit(maxSteps: Int) = FailureTexts.failed(FailureCode.StepLimit(maxSteps), FailKind.StepLimit)

    /** When the wrap-up request itself fails or still hands over no result, set the outcome by the reason that triggered the wrap-up, rather than falsely reporting steps used up. */
    fun closeoutFailed(reason: Closeout, maxSteps: Int): TaskState.Failed = when (reason) {
        Closeout.StepLimit -> stepLimit(maxSteps)
        Closeout.Completed -> FailureTexts.failed(FailureCode.CloseoutNoResult, FailKind.Model)
        Closeout.NoNewData -> FailureTexts.failed(FailureCode.NoNewData(NewDataTracker.LIMIT), FailKind.Guard)
    }

    /** Reminded once, and the model still replied with nothing (or was cut off by the output limit again). */
    fun noAnswer() = FailureTexts.failed(FailureCode.NoAnswer, FailKind.Model)

    /** Sent back once, and the model's tool call came back as text again (see [LeakedToolCall]): do not hand over the raw markup as the answer. */
    fun toolCallAsText() = FailureTexts.failed(FailureCode.ToolCallAsText, FailKind.Model)

    /** The model call failed (still failing after retries, or retrying would not help). */
    fun modelFailed(e: Throwable): TaskState.Failed = when (e) {
        is ModelError.TaskBudgetExceeded, is ModelError.DailyBudgetExceeded, is ModelError.ProactiveBudgetExceeded ->
            FailureTexts.failed(FailureCode.of(e), FailKind.TokenLimit)
        is ModelError -> FailureTexts.failed(FailureCode.of(e), FailKind.Model)
        else -> FailureTexts.failed(FailureCode.ModelException(e.message ?: e::class.simpleName.orEmpty()), FailKind.Model)
    }

    fun guard(v: GuardVerdict): TaskState.Failed {
        val treeBlind = v.evidence["treeBlind"] == JsonPrimitive(true)
        val why = when (v.code) {
            "repeating_action" -> GuardWhy.RepeatingAction
            "no_progress" -> if (treeBlind) GuardWhy.NoProgressUnresponsive else GuardWhy.NoProgress
            "read_loop" -> GuardWhy.ReadLoop
            "too_many_failures" -> GuardWhy.TooManyFailures
            "sandbox_loop" -> GuardWhy.SandboxLoop
            else -> GuardWhy.Other
        }
        return FailureTexts.failed(FailureCode.GuardStop(v.code, why), FailKind.Guard)
    }
}

/** The explanation of a model error shown to the user (in the UI language, see [FailureTexts]). */
internal fun userReason(e: ModelError): String = FailureTexts.text(FailureCode.of(e))
