// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings

import com.wangzan101.mika.core.action.ApprovalSettings
import com.wangzan101.mika.core.safety.gate.ConfirmationGate

/**
 * A task's own approval settings: whether it's autonomous is taken from the global setting at start, and afterwards follows "Autonomous mode" in Developer options ([set]).
 * In Ask mode only payment asks first; in Autonomous mode not even payment asks.
 */
class RunApproval(startAutonomous: Boolean) : ApprovalSettings {
    /** Autonomous from the start: this task has no confirmation gate and isn't given request_confirmation; turning autonomy off midway takes effect for the next task. */
    val startedAutonomous: Boolean = startAutonomous
    @Volatile private var auto = startAutonomous

    override fun autonomous(): Boolean = auto

    fun set(autonomous: Boolean) {
        auto = autonomous
    }

    /** The payment confirmation gate used by this task (and its subtasks): only exists if it started in Ask mode, a new one each time. */
    fun gate(): ConfirmationGate? = if (startedAutonomous) null else ConfirmationGate()
}

/**
 * Ask / Autonomous is one global switch, stored in [ApprovalStore.autonomous], defaulting to Ask. Each task takes its own copy at start ([start]);
 * changing the switch ([setAutonomous]) stores it for later tasks, and running tasks switch too (from Ask to Autonomous: from the next step on, payment no longer asks either).
 */
class ApprovalControl(private val store: ApprovalStore) {
    private val runs = mutableSetOf<RunApproval>()

    /**
     * Tasks with [alwaysAsk] true ignore the switch: they always start in Ask mode and don't follow the switch. Two kinds:
     * - Tasks handed in by a computer over MCP: payment is never done in these tasks (approval always rejects what wasn't started on the phone), and the remote side has no way to let it through.
     * - Tasks whose conversation has a notification notice (see [com.wangzan101.mika.core.agent.NoticeTurn]): the conversation carries text written by others, so payment still asks the user first.
     */
    @Synchronized fun start(alwaysAsk: Boolean = false): RunApproval =
        if (alwaysAsk) RunApproval(false) else RunApproval(store.autonomous.value).also { runs += it }

    @Synchronized fun end(run: RunApproval) {
        runs -= run
    }

    @Synchronized fun setAutonomous(on: Boolean) {
        store.setAutonomous(on)
        runs.forEach { it.set(on) }
    }
}
