// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.testing

import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelError
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.StopReason
import com.wangzan101.mika.core.model.ToolSpec
import com.wangzan101.mika.core.model.Usage
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One request the fake model received (the message list is a copy from that moment). */
data class FakeRequest(val system: String, val messages: List<Message>, val tools: List<ToolSpec>) {
    val toolNames: List<String> get() = tools.map { it.name }
}

/**
 * A model that replies from a script: each request takes the next item in the script and returns a reply or throws [ModelError]; every request received is recorded in [requests].
 * Being called after the script runs out raises an assertion error (meaning the loop asked once more than the script). Write scripts with [fakeModel].
 */
class FakeChatModel(
    override val name: String,
    override val capabilities: Capabilities,
    script: List<(FakeRequest) -> ModelReply>,
) : ChatModel {
    private val queue = ArrayDeque(script)
    val requests = mutableListOf<FakeRequest>()
    /** Number of script items not yet used; should be 0 at the end of a scenario. */
    val remaining: Int get() = queue.size

    override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
        val req = FakeRequest(system, messages.toList(), tools.toList())
        requests += req
        val next = queue.removeFirstOrNull() ?: throw AssertionError("$name 的剧本用完了:第 ${requests.size} 次请求没有准备回复")
        return next(req)
    }
}

fun fakeModel(
    name: String = "fake",
    contextTokens: Int = 128_000,
    vision: Boolean = false,
    toolCalls: Boolean = true,
    script: FakeScript.() -> Unit,
): FakeChatModel = FakeChatModel(
    name, Capabilities(toolCalls = toolCalls, vision = vision, contextTokens = contextTokens, reasoning = false),
    FakeScript(name).apply(script).items.toList(),
)

/** Script: one item per request. */
class FakeScript internal constructor(private val prefix: String) {
    internal val items = mutableListOf<(FakeRequest) -> ModelReply>()
    private var seq = 0
    private fun nextId() = "${prefix}_${++seq}"

    /** One reply; without [stop], it is ToolUse when there are tool calls, otherwise EndTurn. */
    fun reply(stop: StopReason? = null, build: ReplyBuilder.() -> Unit) {
        items += { ReplyBuilder(::nextId).apply(build).build(stop) }
    }

    /** Computes the reply from the received request (e.g. to use the snapshotId from the previous result). */
    fun replyTo(stop: StopReason? = null, build: ReplyBuilder.(FakeRequest) -> Unit) {
        items += { req -> ReplyBuilder(::nextId).apply { build(req) }.build(stop) }
    }

    fun call(name: String, vararg args: Pair<String, Any?>) = reply { call(name, *args) }
    fun text(vararg chunks: String) = reply { text(*chunks) }
    /** A reply without calls: the final answer handed to the user. */
    fun answer(text: String) = text(text)
    fun reportFailure(message: String) = call("end_not_done", "message" to message)

    /** Output truncated at the limit: only partial text, stop reason MaxTokens. */
    fun truncated(partial: String) = reply(StopReason.MaxTokens) { text(partial) }

    /** A tool call whose arguments are not valid JSON. */
    fun malformedCall(name: String, rawArgs: String = "{\"ref\":") = reply { callJson(name, rawArgs) }

    fun error(e: ModelError) { items += { throw e } }
    fun serverError(status: Int = 503) = error(ModelError.Server(status))
    fun rateLimited(retryAfterMs: Long? = 0) = error(ModelError.RateLimited(retryAfterMs))
    fun networkError() = error(ModelError.Network())
    fun contextOverflow() = error(ModelError.ContextTooLong())

    /** Auxiliary role: verification verdict; [met] is each criterion with its on-screen quote. */
    fun verdict(verdict: String, reason: String, vararg met: Pair<String, String?>) = text(buildJsonObject {
        put("checks", buildJsonArray {
            met.forEach { (c, q) -> add(buildJsonObject { put("criterion", c); put("status", if (verdict == "fail") "unmet" else "met"); put("quote", q) }) }
        })
        put("verdict", verdict); put("reason", reason)
    }.toString())

    fun repeat(times: Int, block: FakeScript.() -> Unit) { kotlin.repeat(times) { block() } }
}

class ReplyBuilder internal constructor(private val nextId: () -> String) {
    private val parts = mutableListOf<Part>()
    private var usage: Usage? = null

    /** One text fragment per chunk, simulating text arriving in chunks (the loop concatenates them in order). */
    fun text(vararg chunks: String) { chunks.forEach { parts += Part.Text(it) } }
    fun thinking(text: String) { parts += Part.Thinking(text) }
    fun call(name: String, vararg args: Pair<String, Any?>) { callJson(name, JsonObject(args.associate { (k, v) -> k to json(v) }).toString()) }
    fun callJson(name: String, argsJson: String, opaque: String? = null) { parts += Part.ToolCall(nextId(), name, argsJson, opaque) }
    fun usage(input: Int, output: Int, cached: Int = 0) { usage = Usage(input, output, cached) }

    internal fun build(stop: StopReason?) =
        ModelReply(parts.toList(), stop ?: if (parts.any { it is Part.ToolCall }) StopReason.ToolUse else StopReason.EndTurn, usage)
}

private fun json(v: Any?): JsonElement = when (v) {
    null -> JsonNull
    is JsonElement -> v
    is String -> JsonPrimitive(v)
    is Number -> JsonPrimitive(v)
    is Boolean -> JsonPrimitive(v)
    is List<*> -> JsonArray(v.map(::json))
    is Map<*, *> -> JsonObject(v.entries.associate { (k, x) -> k.toString() to json(x) })
    else -> error("不支持的参数类型:${v::class}")
}
