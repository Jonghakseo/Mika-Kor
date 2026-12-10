// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.action

import com.wangzan101.mika.core.safety.gate.ConfirmationRequest
import com.wangzan101.mika.core.run.Attendance
import com.wangzan101.mika.core.run.RunOrigin
import com.wangzan101.mika.core.run.RunProvenance

/**
 * The risk level of an action (written into the approval record, so the check knows the task did something outward). [Read] only looks or moves between screens; [Change] changes something on screen (tap, typing);
 * [External] hands something to others (send, submit); [Irreversible] cannot be taken back (payment, order, delete); [Unknown] cannot tell what is being tapped.
 */
enum class ActionRisk { Read, Change, External, Irreversible, Unknown;

    /** Affects the world outside the screen (or it is unclear whether it does). */
    val outward: Boolean get() = this == External || this == Irreversible || this == Unknown
}

/**
 * When [payment] is true this step spends money (payment, order, or an outward action while the screen shows an amount due): in Ask mode the user is asked first.
 * When [ask] is not empty this is an off-screen step that cannot be undone (declared by the tool for these arguments); in Ask mode the user is also asked first,
 * and this is what the user is shown; the approval lets through only this exact step.
 */
data class Risk(val level: ActionRisk, val payment: Boolean = false, val ask: ConfirmationRequest? = null) {
    /**
     * Whether this kind of confirmation can offer "allow all of the same kind for this task": steps the tool declares to ask about ([ask]) and steps that spend no money can (including irreversible ones such as calling, sending an SMS, deleting);
     * only steps that spend money (payment, and the kind declared on screen: asked only for payment) are still asked every time. Permission is grouped by kind (action, App, object); a different object is still asked.
     */
    val taskWide: Boolean get() = ask != null && !payment
}

/**
 * The user's choice on the confirmation card: approve this once, approve all of the same kind for this task ([Task], not offered for confirmations that spend money, see [Risk.taskWide];
 * same kind: see [com.wangzan101.mika.core.safety.gate.ConfirmationGate.sameKind]), or deny.
 */
enum class ConfirmChoice { Once, Task, Deny;

    val approved: Boolean get() = this != Deny
}

/** Ask / Autonomous: whether Autonomous mode is on right now (when switched to Autonomous midway, a running task follows it from the next step). Provided by settings, replaced by a fixed value in tests. */
fun interface ApprovalSettings {
    /** Autonomous mode: does not ask first, not even for payments. */
    fun autonomous(): Boolean

    companion object {
        /** Ask (default): asks first for payments and for the steps a tool declares to ask about (see [Risk.ask]). */
        val ASK = ApprovalSettings { false }
    }
}

sealed interface Approval {
    /** No need to ask. */
    data object Allow : Approval
    /** Needs the user's approval for this one time (if there is a one-time approval, check it and use it up). */
    data object Ask : Approval
    /** This run cannot ask the user for approval; the action must stop. */
    data object Deny : Approval
}

/**
 * Approval decision: a pure function. Payments and the steps a tool declares to ask about (see [Risk.ask]) are asked; when nobody can be asked (unattended, subtask) or the run is not on the phone
 * (started by a channel, a schedule, MCP), none of these are done.
 */
object ApprovalPolicy {
    fun decide(risk: Risk, run: RunProvenance = RunProvenance()): Approval = when {
        // Unattended / not on the phone: payments, steps the tool declares to ask about and irreversible steps are not done; read-only, on-screen changes and outward but undoable steps go ahead
        (run.attendance == Attendance.Unattended || run.origin != RunOrigin.Ui) &&
            (risk.payment || risk.ask != null || risk.level == ActionRisk.Irreversible) -> Approval.Deny
        !risk.payment && risk.ask == null -> Approval.Allow
        else -> Approval.Ask
    }
}
