// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.tool

import com.wangzan101.mika.core.model.Part

/**
 * Hand one action inside a tool that doesn't touch the UI itself (page scripts) back to the loop to execute: guards, the lock-screen gate, the irreversibility judgment and run records are the same as when the model calls this tool on its own.
 * When it is stopped and not executed, the result's error is confirmation_required / guard_stopped / target_unresolved, and executed is false.
 */
fun interface SubActions {
    suspend fun run(call: Part.ToolCall): ToolExecution
}
