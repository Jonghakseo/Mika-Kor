// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import com.wangzan101.mika.DeviceTaskState
import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.StopReason
import com.wangzan101.mika.core.model.ToolSpec
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger

/** Scripted model for on-device tests: each complete first reports in (which call it is, the history received), then waits for the test to feed the next tool call. */
class ScriptedModel : ChatModel {
    class Call(val number: Int, val messages: List<Message>)

    // A generous window: this tests the task flow, not compaction; at 64K the tool descriptions plus a full-screen read cross the compaction trigger, and even the latest screen read gets trimmed
    override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 128_000, reasoning = false)
    private val calls = Channel<Call>(Channel.UNLIMITED)
    private val replies = Channel<List<Part>>(Channel.UNLIMITED)
    private val n = AtomicInteger()
    /** Number of pre-completion check requests received. */
    val verifierRequests = AtomicInteger()
    /** Number of requests to write the wrap-up note after a stop; replies with [stopSummary] (blank by default, so the note is assembled from the record), takes no script step and isn't counted as a call. */
    val summaryRequests = AtomicInteger()
    @Volatile var stopSummary: String = ""
    /** Fixed answer for checks; passes by default. */
    @Volatile var verdict: String = PASS
    /**
     * When a task started from the UI proposes its first tool call, the model is asked separately "is the user discussing, wanting to read, or wanting to act"; without a light model configured, this model is the one asked.
     * Answers ACT by default (the test scripts are all action tasks), takes no script step and isn't counted as a call; set it to READ / DISCUSS to test other judgments,
     * and set it to null to make this question need feeding by the test like any other call.
     */
    @Volatile var intent: String? = "ACT"

    override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
        // A separate background request (titling, writing the wrap-up note, judging intent, checking, scoring, task stages...) takes no script step, see [SideCalls]
        if (!SideCalls.isMain(system)) {
            fun text(t: String) = ModelReply(listOf(Part.Text(t)), StopReason.EndTurn, null)
            when {
                SideCalls.isRole(system, "verifier") -> { verifierRequests.incrementAndGet(); return text(verdict) }
                SideCalls.isRole(system, "stop_summary") -> { summaryRequests.incrementAndGet(); return text(stopSummary) }
                // With intent set to null, the intent question is left for the test to feed
                SideCalls.isRole(system, "intent_gate") -> intent?.let { return text(it) }
                else -> return text(SideCalls.reply(system))
            }
        }
        calls.send(Call(n.incrementAndGet(), messages))
        val parts = replies.receive()
        return ModelReply(parts, if (parts.any { it is Part.ToolCall }) StopReason.ToolUse else StopReason.EndTurn, null)
    }

    /** [say] is what the model says along the way in this step (shown under the step in the UI). */
    fun feed(name: String, args: String = "{}", say: String? = null) =
        replies.trySend(listOfNotNull(say?.let { Part.Text(it) }, Part.ToolCall("c${n.get()}", name, args)))

    /** A reply without calls: the final answer handed to the user, which ends the task (it is sent back once if the check doesn't match). */
    fun answer(text: String) = replies.trySend(listOf(Part.Text(text)))

    companion object {
        const val PASS = """{"checks": [{"criterion": "屏幕上显示了要的结果", "status": "met", "quote": null}], "verdict": "pass", "reason": "脚本"}"""
        const val CANNOT_VERIFY = """{"checks": [{"criterion": "屏幕上显示了要的结果", "status": "unknown", "quote": null}], "verdict": "cannot_verify", "reason": "脚本:看不到结果"}"""
    }

    fun awaitCall(): Call = runBlocking {
        withTimeoutOrNull(30_000) { calls.receive() } ?: error("model not called; task state ${DeviceTaskState.state.value}")
    }
}
