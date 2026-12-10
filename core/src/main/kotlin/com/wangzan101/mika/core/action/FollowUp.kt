// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.action

import com.wangzan101.mika.core.safety.gate.ConfirmationRequest
import com.wangzan101.mika.core.safety.guard.GuardVerdict
import com.wangzan101.mika.core.tool.ToolExecution
import kotlinx.serialization.json.JsonObject

/** The points the caller hooks into the execution entry point (only for single model steps): an outcome that waits for the user, and the final processing before handing to the model. */
interface FollowUp {
    /** After execution, before the guard check: an outcome that waits for the user (confirmation, follow-up question, takeover) is replaced by the final result; returning null means the task is cancelled here. */
    suspend fun resolve(exec: ToolExecution): ToolExecution? = exec

    /** After the guard check, before recording: returns the final result and the content handed to the model (also written to the run record). */
    suspend fun present(exec: ToolExecution, verdicts: List<GuardVerdict>): Presented = Presented(exec, exec.content)

    /** Blocked by the confirmation gate: after the explanation is handed to the model, before it is written to the run record. */
    fun refused(content: JsonObject) {}

    /**
     * An off-screen step the tool declares to ask about ([request] is the declaration shown to the user): asks the user right then and returns the user's decision (ok is true when approved,
     * and the approval is already recorded in the confirmation gate); null when nobody can be asked (the step is then not done). With [taskWide] the card also offers "allow all of the same kind for this task" (see [Risk.taskWide]).
     */
    suspend fun approve(request: ConfirmationRequest, taskWide: Boolean = false): ToolExecution? = null

    companion object {
        val NONE = object : FollowUp {}
    }
}

data class Presented(val exec: ToolExecution, val content: JsonObject)
