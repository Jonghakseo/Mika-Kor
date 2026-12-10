// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.model

import kotlinx.coroutines.currentCoroutineContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * The caller executes only the first tool call per turn (the task main loop; the rest get `parallel_tool_call_skipped`): put this in the coroutine context,
 * and adapters ask to turn off parallel tool calls on the protocols that support it, so the model doesn't waste effort writing calls that won't run.
 * Chat Completions and Responses send `parallel_tool_calls: false`, Anthropic sends `tool_choice.disable_parallel_tool_use`;
 * Gemini has no such switch. Only sent on requests with tools.
 * Callers that execute all the calls in a turn, such as the front desk and the Personal Assistant, don't set it and still allow parallel calls.
 */
internal class SingleToolCall : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<SingleToolCall> {
        suspend fun active(): Boolean = currentCoroutineContext()[Key] != null
    }
}
