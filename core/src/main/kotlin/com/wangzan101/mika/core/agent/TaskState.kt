// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.safety.gate.ConfirmationRequest
import com.wangzan101.mika.core.safety.verify.AnswerSource

/** Numbered in the order of the first-turn checklist (starting from 1); contains only the goals the model has confirmed with evidence. */
data class GoalChecklist(val items: List<String>, val confirmed: Set<Int>, val stale: Boolean)

/** Progress while several steps are done at once without the model; the task card and notification use it to say what is going on. */
sealed interface RunProgress {
    /** Following a remembered route, now doing step [step]/[total]. */
    data class Replay(val step: Int, val total: Int) : RunProgress
    /** Executing the [steps] steps the model gave in one go (do_steps). */
    data class Batch(val steps: Int) : RunProgress
    /** Task count/boundary progress the main model reports along with its work; [name] and [boundary] are already written in the user's language. */
    data class Task(val name: String, val done: Int?, val total: Int?, val boundary: String?, val goals: GoalChecklist? = null) : RunProgress {
        val display: String get() = listOfNotNull(
            name.ifBlank { null },
            done?.let { d -> total?.let { "$d/$it" } ?: d.toString() },
            boundary?.ifBlank { null },
        ).joinToString(" · ")
    }
    /**
     * Another task is using [app] (the name shown in the UI); this step pauses to wait for it to be released (the model asked to wait when opening the app).
     * It is only waiting for another task and needs nothing from the user: the UI still counts it as working, not as "needs you".
     */
    data class WaitingForApp(val app: String) : RunProgress
}

sealed interface TaskState {
    /** The finished kinds: answered, failed, cancelled. */
    sealed interface Terminal : TaskState
    /** Not started running yet. */
    data object Idle : TaskState
    /**
     * [note] is the model's latest sentence, or the name of the most recently called tool when there is none.
     * [tool] is the tool this step is going to call; empty means this step is still waiting for the model's reply ([note] is then still the previous step's).
     * When [progress] is non-null, this step runs several steps in a row without the model (route replay, batch execution).
     * [reason] is the intent the model wrote for this call (reason in the call arguments); null when not written.
     * [narration] is what the model wrote along with this call (a progress note, not the answer); the UI's "what it's doing" uses it first, then [reason].
     * [preview] is the visible text streamed so far from the current model request, not yet known to be the final reply or tool progress.
     * [mcpConnector] is the external MCP connector being called right now (the name in the config); non-null only while the call is in progress.
     */
    data class Running(
        val step: Int, val note: String, val tool: String? = null, val progress: RunProgress? = null, val reason: String? = null,
        val narration: String? = null,
        val preview: String? = null,
        val mcpConnector: String? = null,
    ) : TaskState
    /** A capability's precondition is not met right now, so it stops here and waits (see [GateReason]); it goes back to Running once the condition is met or the user taps continue. */
    data class Held(val reason: GateReason) : TaskState
    /** For a payment, [item]/[amount]/[address] are listed separately on the takeover card; hand the outcome back with [AgentLoop.resumeAfterTakeover]. */
    data class WaitingTakeover(
        val reason: String, val message: String,
        val item: String? = null, val amount: String? = null, val address: String? = null,
    ) : TaskState
    data class WaitingInput(val prompt: String, val options: List<String>? = null) : TaskState
    /**
     * Waiting for the user to approve an operation that costs money or that a tool declares must be asked; answered with [AgentLoop.answerConfirmation], it waits for an answer, cancellation or timeout (a timeout counts as not approved).
     * With [taskWide] the card also offers "allow all of this kind within this task" (see [com.wangzan101.mika.core.action.Risk.taskWide]); otherwise only this one time can be approved.
     */
    data class WaitingConfirmation(val request: ConfirmationRequest, val taskWide: Boolean = false) : TaskState
    /**
     * A model reply without tool calls is the [answer] (shown to the user as is). Checking has three results:
     * [reviewed] false means nothing was checked (chat, no checkable values in the answer, and no check model asked), in which case [verified] is also false and the UI adds no mark;
     * checked and all matched gives [verified] true; checked but could not be verified gives [verified] false, with [note] as the reason.
     * [unconfirmed] are the spots that still didn't match after one send back (the answer is handed over anyway, with these spots marked unconfirmed).
     * [sources] are the reads the code found in the evidence ledger that support the answer (the model does not write its grounds).
     * Learning (learned routes, personal skills, app knowledge) looks at the judged outcome, not at this check; see [LearnGate].
     */
    data class Succeeded(
        val answer: String, val verified: Boolean = true, val note: String? = null,
        val sources: List<AnswerSource> = emptyList(), val unconfirmed: List<String> = emptyList(),
        val reviewed: Boolean = true,
    ) : Terminal {
        /** Checked but could not be verified (marked in the UI, recorded as unverified in evaluations). */
        val doubtful: Boolean get() = reviewed && !verified
    }
    /** [kind] is given by the code that produced the failure itself, not guessed from the [reason] text. */
    data class Failed(val reason: String, val kind: FailKind, val code: FailureCode? = null) : Terminal
    data object Cancelled : Terminal
}

/**
 * Why it stops and waits: decided by the capability that set this precondition (the core does not know what it actually is). [code] is the name of the state event in the run record,
 * [why] is the explanation shown to the user (may be empty); when [resumable] is true the user can tap "Continue", otherwise it continues automatically once the condition is met.
 * When [needsYou] is true the user has to do something on the phone before it can go on (the UI counts it as "needs you", not just waiting on a condition).
 * [ref] is the conversation to jump to when this reason is tapped (currently used only for waiting on a seat: which conversation is using the phone); no jump when absent.
 */
data class GateReason(val code: String, val why: String = "", val resumable: Boolean = false, val needsYou: Boolean = false, val ref: String? = null) {
    /** Not started yet, waiting in the start queue (parallel slots are full, or the same conversation already has a task): starts automatically when its turn comes, and tapping "Continue" cannot make it jump the queue. */
    val queued: Boolean get() = code == QUEUED

    /** Already started, waiting for another task to finish with the phone (phone seats are full): still counts as working, not as queued and not as needs you; continues automatically when its turn comes. */
    val waitingSeat: Boolean get() = code == WAITING_SEAT

    companion object {
        const val QUEUED = "queued"
        const val WAITING_SEAT = "waiting_seat"

        /** Queued waiting to start; [why] is the sentence shown to the user (for example how many tasks are still ahead). */
        fun queued(why: String) = GateReason(QUEUED, why)

        /** Waiting for a phone seat; [why] says who it is waiting for, [ref] is that conversation. */
        fun waitingSeat(why: String, ref: String?) = GateReason(WAITING_SEAT, why, ref = ref)
    }
}

/** Where a task failure comes from. */
enum class FailKind {
    /** The agent called end_not_done, truthfully saying it can't be done. */
    GaveUp,
    /** The model call errored or returned something abnormal, or it stopped operating without giving a result. */
    Model,
    /** An action safeguard was triggered and it stopped safely. */
    Guard,
    StepLimit,
    /** The per-task or per-provider token budget is used up; no wrap-up request is sent. */
    TokenLimit,
    /** A scheduled task ran past the maximum run time in settings and stopped; like a used-up budget, it says nothing about whether the approach works. */
    TimeLimit,
    /** The runtime environment is not ready or errored (phone control helper, accessibility service, no model configured, virtual display disconnected, etc.). */
    Environment,
    /**
     * Accepted, but the task service or process running it went away midway (stopped by the system, process killed).
     * Like a runtime environment error, scoring does not count it as the agent's fault; learning and skill trials do not treat it as can't be done either (only [GaveUp] and [StepLimit] count).
     */
    Interrupted,
}

