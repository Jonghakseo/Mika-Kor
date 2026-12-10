// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.action

import com.wangzan101.mika.core.safety.gate.ConfirmationGate
import com.wangzan101.mika.core.safety.gate.ConfirmationRequest
import com.wangzan101.mika.core.safety.gate.IrrevAction
import com.wangzan101.mika.core.safety.gate.Irreversible
import com.wangzan101.mika.core.safety.gate.IrreversibleDetector
import com.wangzan101.mika.core.safety.gate.Permit
import com.wangzan101.mika.core.screen.uistate.ScreenSnapshot
import com.wangzan101.mika.core.screen.uistate.interfaces
import com.wangzan101.mika.core.tool.ToolDispatcher
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import com.wangzan101.mika.core.tool.Verb
import com.wangzan101.mika.core.run.RunProvenance

/** The approval conclusion before an action runs. */
sealed interface Decision {
    /** No need to judge, or judged and let through (including when the user's approval for a payment matched). */
    data object Clear : Decision
    /** Let through, but which element is tapped cannot be found: leave a trace in the run record. */
    data class Traced(val detail: String) : Decision
    /** Which element is tapped cannot be found, and this origin does not tap blindly. */
    data object Unresolved : Decision
    /**
     * This step needs the user's approval for this one time (spending money, or when [ask] is not empty, an off-screen step the tool declares to ask about), and none is available.
     * With [ask], a caller that can ask someone asks right then (see [FollowUp.approve]).
     */
    data class Required(val hit: Irreversible, val ask: ConfirmationRequest? = null) : Decision
    /** There is an approval, but it does not match this step; that approval has been voided. */
    data class Mismatch(val hit: Irreversible, val reason: String) : Decision
    /** Spends money, but this run cannot reach the user by the phone, so it is refused outright. */
    data class Denied(val hit: Irreversible) : Decision
    /** Acts on Mika itself; not done. */
    data object OwnApp : Decision
}

/**
 * Irreversibility judgment, approval and approval checking. In the whole codebase only this place calls the [IrreversibleDetector] judgment and [ConfirmationGate.permits]
 * (guarded by a test); each origin only states in [OriginPolicy] where it differs; whether to ask is decided by [ApprovalPolicy.decide] (payments and steps the tool declares to ask about are asked).
 */
class ConfirmDecision(
    private val tools: ToolDispatcher,
    private val confirmations: ConfirmationGate?,
    private val approvals: ApprovalSettings = ApprovalSettings.ASK,
    private val risks: RiskJudge = ClassifiedRisk,
    private val recorder: ActionRecorder? = null,
    private val provenance: RunProvenance = RunProvenance(),
    /** Autonomous from the start (no confirmation gate): payments are not asked either, and guesses about the screen target do not block actions; switching to Autonomous midway follows [ApprovalSettings.autonomous]. */
    private val autonomous: Boolean = false,
    /** Mika's own package name: write actions on it are never done (it does not approve for itself or change its own settings). */
    private val selfPackage: String? = null,
) {
    /**
     * When the step just judged is an outward action (send, submit: hit by the judgment, to be done once let through), the website or App it is on (see [OutwardPacing.siteOf]);
     * the execution entry point uses it to space it from the previous outward action; null otherwise. Also set in Autonomous mode (judged from the screen the model has, without reading the screen again), so pacing still applies.
     */
    var outwardSite: String? = null
        private set

    /** The judgment comes after waiting on the lock screen: it judges from the screen read again at this moment. */
    suspend fun judge(tool: String, args: JsonObject, origin: Origin): Decision {
        outwardSite = null
        if (autonomous || approvals.autonomous()) {
            val target = tools.gateTarget(tool)
            if (IrreversibleDetector.needsCheck(target, args)) {
                val aim = tools.interfaces.actionTarget(tools.declared(tool), args)
                outwardSite = outward(IrreversibleDetector.classify(target, aim.args, aim.aimed), aim.aimed)
            }
            return Decision.Clear
        }
        val policy = origin.policy
        val target = tools.gateTarget(tool)
        // Where this step lands is given by the screen side; for a tap on an @vN found by vision, the arguments have already been replaced by its registered coordinates and the text searched for
        val aim = tools.interfaces.actionTarget(tools.declared(tool), args)
        val checked = aim.args
        if (ownApp(tool, args, aim.aimed)) return Decision.OwnApp
        tools.approvalRisk(tool, checked)?.let { declared ->
            return approve(tool, checked, origin, null, declared, null, null, null) ?: Decision.Clear
        }
        if (confirmations == null && !policy.judgeWithoutGate) return Decision.Clear
        val verb = tools.verb(tool)
        val typing = if (verb == Verb.TypeText) (args["text"] as? JsonPrimitive)?.contentOrNull else null
        // Actions with no irreversible wording to judge (ordinary changes, moving between screens) spend no money and need no asking
        if (!IrreversibleDetector.needsCheck(target, args)) return Decision.Clear
        val snap = aim.aimed
        val fresh = aim.now()
        if (ownApp(tool, args, fresh)) return Decision.OwnApp
        // The visible text confirmed by the second look (only @vN has it): when the screen reading has no text (custom-drawn UI), the payment approval is checked against it
        val seen = aim.seen
        val hit = IrreversibleDetector.classify(target, checked, snap, fresh)
        val risk = risks.assess(verb, hit) { fresh ?: snap }
        outwardSite = outward(hit, fresh ?: snap)
        approve(tool, checked, origin, hit, risk, fresh ?: snap, typing, seen)?.let { return it }
        if (hit != null || !IrreversibleDetector.unresolved(target, checked, snap, fresh)) return Decision.Clear
        return if (policy.refuseUnresolved) Decision.Unresolved else Decision.Traced(unresolvedDetail(args, aim.readAgeMs, fresh != null))
    }

    /** The website or App of this screen when the hit is a send or submit. */
    private fun outward(hit: Irreversible?, screen: ScreenSnapshot?): String? =
        if (hit?.action == IrrevAction.send || hit?.action == IrrevAction.submit) OutwardPacing.siteOf(screen?.packageName, screen?.web != null) else null

    /** The write action acts on Mika itself: Mika is on screen, or it would open Mika (including its app details page). */
    private fun ownApp(tool: String, args: JsonObject, screen: ScreenSnapshot?): Boolean {
        val self = selfPackage ?: return false
        if (!tools.writesScreen(tool)) return false
        if (screen?.packageName == self) return true
        return listOf("package", "uri").any { k -> (args[k] as? JsonPrimitive)?.contentOrNull?.let { self in it } == true }
    }

    /** Judges by origin; when money is spent, checks the user's one-time approval. null when let through. */
    private fun approve(
        tool: String, checked: JsonObject, origin: Origin, hit: Irreversible?, risk: Risk, screen: ScreenSnapshot?,
        typing: String?, seen: String?,
    ): Decision? {
        val policy = origin.policy
        // Not hit by the irreversibility judgment (a risk the tool declares itself): record it from the declaration if there is one, otherwise record the element the action lands on as "other"
        val asked = hit ?: risk.ask?.let { Irreversible(it.action, it.content) } ?: Irreversible(IrrevAction.other,
            screen?.let { ClassifiedRisk.target(tools.verb(tool), checked, it) }?.name?.trim()?.takeIf { it.isNotEmpty() } ?: tool)
        // Record outward ones, ones that spend money and ones not let through; on-screen changes are not recorded
        fun audit(decision: String) {
            if (decision != "allowed" || risk.level.outward || risk.payment) recorder?.approval(origin, tool, asked, risk, decision)
        }
        when (ApprovalPolicy.decide(risk, provenance)) {
            Approval.Allow -> return null.also { audit("allowed") }
            Approval.Deny -> return Decision.Denied(asked).also { audit("denied") }
            Approval.Ask -> Unit
        }
        val required = Decision.Required(asked, risk.ask)
        val gate = confirmations?.takeIf { policy.usesGrant } ?: return required.also { audit("required") }
        // The kind for which the user chose "allow all of the same kind" in this task (only possible for Risk.taskWide): no more asking
        if (risk.taskWide && risk.ask?.let(gate::allowsForTask) == true) return null.also { audit("allowed") }
        val permit = risk.ask?.let { gate.permitsExactly(it, origin.step) } ?: gate.permits(asked, screen, origin.step, typing, listOfNotNull(seen))
        return when (val p = permit) {
            Permit.Allowed -> null.also { audit("allowed") }
            Permit.NoGrant -> required.also { audit("required") }
            is Permit.Mismatch -> Decision.Mismatch(asked, p.reason).also { audit("mismatch") }
        }
    }

    /** A write action was executed: approvals are voided or kept according to its rules. */
    fun noteWrite(tool: String) {
        confirmations?.noteWrite(tools.verb(tool))
    }

    /** Trace: which ref was tapped and how long ago that screen read was, or the tapped coordinates. */
    private fun unresolvedDetail(args: JsonObject, readAgeMs: Long?, freshRead: Boolean): String {
        fun arg(k: String) = args[k]?.let { (it as? JsonPrimitive)?.contentOrNull ?: it.toString() }
        val ref = arg("ref")
        return if (ref != null) {
            val sid = arg("snapshotId")
            "ref=$ref snapshotId=$sid age=${readAgeMs?.let { "${it}ms" } ?: "unknown"}"
        } else "x=${arg("x")},y=${arg("y")} freshRead=$freshRead"
    }

    companion object {
        /**
         * Prediction without reading the screen (for splitting work between large and small models): by the last screen read, this step may be irreversible, or what it taps is unknown (found by vision, element not found);
         * such a step goes to the main model.
         */
        fun mayBeIrreversible(tools: ToolDispatcher, tool: String, args: JsonObject): Boolean {
            val target = tools.gateTarget(tool)
            if (!IrreversibleDetector.needsCheck(target, args)) return false
            val aim = tools.interfaces.actionTarget(tools.declared(tool), args)
            val checked = aim.args
            val snap = aim.aimed
            return aim.bySight || IrreversibleDetector.classify(target, checked, snap) != null ||
                IrreversibleDetector.unresolved(target, checked, snap)
        }
    }
}
