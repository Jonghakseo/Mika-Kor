// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voicecall

import com.wangzan101.mika.core.agent.Turn as ChatTurn
import com.wangzan101.mika.core.frontdesk.DeskTaskPhase

/** Which run's "How it went" to open when a task card on the call page is tapped; when none can be given, fall back to opening that task's conversation. */
object VoiceCallTaskLink {
    /**
     * [liveRun] is the run of this task that is running right now, [savedTurns] are the turns saved in its conversation.
     * A queued task has not started yet, and what its conversation holds is the previous run, which must not stand in for it; a task in progress only accepts the running one;
     * a wrapped-up task accepts the running one (just finished and not removed yet), otherwise the most recent run recorded in the conversation.
     */
    fun runFor(phase: DeskTaskPhase, liveRun: String?, savedTurns: () -> List<ChatTurn>): String? = when (phase) {
        DeskTaskPhase.Queued -> null
        DeskTaskPhase.Running, DeskTaskPhase.NeedsYou -> liveRun
        DeskTaskPhase.Done, DeskTaskPhase.Failed, DeskTaskPhase.Cancelled ->
            liveRun ?: savedTurns().lastOrNull { it.runId != null }?.runId
    }
}
