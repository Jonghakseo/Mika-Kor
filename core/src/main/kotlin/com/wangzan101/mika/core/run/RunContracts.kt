// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.run

import com.wangzan101.mika.core.action.ConfirmChoice
import com.wangzan101.mika.core.agent.Turn
import com.wangzan101.mika.core.tool.Verb

@JvmInline value class RunId(val value: String) {
    init { require(value.isNotBlank()) }
    override fun toString(): String = value
}

/** Immutable start-of-run information for one run. Later steps will add capabilities, resource budgets and an approval snapshot. */
data class RunSpec(
    val id: RunId,
    val goal: String,
    val threadId: String,
    val priorTurns: List<Turn> = emptyList(),
    val provenance: RunProvenance = RunProvenance(),
    /** null means default capabilities; a child Run may get a strict subset. */
    val capabilities: Set<String>? = null,
    /** A condition-check Run may only read; web navigation is an exception as the preparatory action to get what is read. */
    val readOnly: Boolean = false,
    val parent: RunId? = null,
    val stepBudget: Int? = null,
    /** Reported token budget shared by the main loop, side calls and subtasks; null means no limit. */
    val tokenBudget: Long? = null,
    /** A subtask dispatched in parallel in the same batch; the host allocates stateful resources for it separately. */
    val parallelChild: Boolean = false,
    val preauthorizedCallNumber: String? = null,
    /** A data source Run only handles this one mini app: the miniapp tools only accept this id, and miniapp_save is not given; null means no restriction. */
    val miniappScope: String? = null,
    /** Which data source in [miniappScope] the data source Run is running for: the source of rows it writes is recorded as `feed:<id>` (design doc §6), the same as notification data sources writing directly. */
    val miniappFeed: String? = null,
    /**
     * The speaker is not the owner (someone else @-mentioned Mika in a group, and the owner hasn't let others use the phone): this turn is chat only. No capabilities are installed (phone, browser, sandbox,
     * external services ...), and of the general tools only those in [GUEST_VERBS] remain; anything touching the owner's data (memory, profile cards, skills, knowledge, earlier records,
     * notifications, settings, scheduling) is not given at all. The host also doesn't put the owner's memory and profile into the prompt, and learns nothing from this turn.
     */
    val guest: Boolean = false,
) {
    init {
        require(goal.isNotBlank() && threadId.isNotBlank())
        require(tokenBudget == null || tokenBudget > 0)
    }
}

/** General tools still given in a [RunSpec.guest] turn: wait, end as not done, web search, read a web page. None of them touch the owner's data. */
val GUEST_VERBS: Set<Verb> = setOf(
    Verb.Wait, Verb.EndNotDone,
    Verb.WebSearch, Verb.WebFetch,
)

/** Input sent to a run from this conversation. Cancellation goes through the control channel and doesn't wait in the steer queue. */
sealed interface RunInput {
    /**
     * A steer message is an addition: withdraw the model request still being waited on and ask again on top of the existing history (everything done is kept); a tool being executed finishes as usual and its result is recorded,
     * and waits that lose nothing when withdrawn end early (see [waitOrSteer]).
     */
    data class Steer(val messageId: String, val text: String) : RunInput
    /** Takes the same path as [Steer] (the name of the old entry point). */
    data class Redirect(val messageId: String, val text: String) : RunInput
    data class Answer(val text: String, val askId: String? = null) : RunInput
    data class Confirm(val choice: ConfirmChoice, val askId: String? = null) : RunInput
    data class HandBack(val result: com.wangzan101.mika.core.tool.HandBack, val askId: String? = null) : RunInput
    data object Cancel : RunInput
}

enum class InputReceipt { Accepted, NoPendingInteraction, NextTask, Closed }

sealed interface RunPhase {
    data object Queued : RunPhase
    data object Preparing : RunPhase
    data object Running : RunPhase
    data class WaitingUser(val askId: String? = null) : RunPhase
    data class Parked(val askId: String) : RunPhase
    data class Paused(val reason: String) : RunPhase
    data object Finishing : RunPhase
    data object Aftercare : RunPhase
    data object Ended : RunPhase
    data object Interrupted : RunPhase
}
