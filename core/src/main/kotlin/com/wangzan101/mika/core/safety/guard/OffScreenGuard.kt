// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.safety.guard

import com.wangzan101.mika.core.model.Part
import kotlinx.serialization.json.JsonObject

/** The guard for tools that don't touch the screen (the sandbox and the like), one per task; the screen guard doesn't look at these tools. */
interface OffScreenGuard {
    /** The stop verdict; null if not stopped. */
    val stop: GuardVerdict?

    /** The result used instead of executing when this kind of tool's allowance is used up; null if not used up. */
    fun exhausted(tool: String): JsonObject?

    /** Adjusts the call by the remaining allowance before execution; returned unchanged when no adjustment is needed. */
    fun capTimeout(call: Part.ToolCall, args: JsonObject): Part.ToolCall

    /** Verdicts after execution. */
    fun result(tool: String, args: JsonObject, content: JsonObject): List<GuardVerdict>
}
