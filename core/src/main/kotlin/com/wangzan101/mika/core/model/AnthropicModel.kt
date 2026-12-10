// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap

/**
 * Anthropic Messages API.
 * - System messages in the history are merged into the system text (Anthropic has no system-role messages).
 * - When a thinking effort is chosen, adaptive thinking is turned on (`thinking.type = adaptive`) with the level put in `output_config.effort`; choosing `none` turns it off.
 *   When the list states which thinking types a model accepts ([thinkingTypes]), the type it doesn't accept is not sent (nothing is sent, leaving the server default).
 *   The `signature` of a thinking block is stored together with the address it came from in [Part.Thinking.opaque] ([SignedThinking]),
 *   and turns with tool calls send it back verbatim to the same address (the server rejects them otherwise), keeping the blocks in the order received.
 *   The signature is also tied to the system prompt, tools and earlier messages when it was produced; once those change (opening a tool group, compacting history and so on), models from Claude 5.1 on may
 *   reject the returned thinking blocks ([STALE_THINKING]); then, following the documented recovery, the thinking blocks are removed and it is sent again (on these models Mika only ever turns on adaptive thinking, and the docs say
 *   adaptive thinking doesn't require an assistant turn to start with a thinking block; here all blocks sent this time are removed, see [dropStaleThinking]), and later requests no longer carry them
 *   ([staleThinking]).
 * - Adjacent messages with the same role are merged (Anthropic requires user/assistant to alternate).
 * - When the caller runs only one tool call per turn ([SingleToolCall]), requests with tools send `tool_choice: {type: auto, disable_parallel_tool_use: true}`;
 *   when a compatible service answers 400 naming it, it's removed and sent again, and this model never carries it afterwards ([parallelRejected]).
 */
class AnthropicModel(
    baseUrl: String = "https://api.anthropic.com",
    private val apiKey: String,
    private val model: String,
    override val capabilities: Capabilities,
    private val http: OkHttpClient,
    /**
     * Reply limit (`max_tokens`, required); null uses [OutputLimit.of]: the limit stated in the model facts or the default, the same number as the context reserve.
     * With thinking on, thinking also uses this allowance, so no smaller number is given depending on whether thinking is on.
     */
    maxTokens: Int? = null,
    /** Headers sent with every request (see [ClientHeaders]); the adapter adds the key header itself. */
    private val headers: Map<String, String> = emptyMap(),
    /** The thinking effort the user chose; null sends nothing, `none` turns thinking off, anything else is sent as `output_config.effort`. */
    private val reasoningEffort: String? = null,
    /**
     * The thinking types the list states this model accepts (see [ListedModel.thinkingTypes]); without `adaptive` no level is sent, without `disabled` no `none` is sent.
     * null means the list doesn't say (the level comes from another list format), and the level is sent as is.
     */
    private val thinkingTypes: List<String>? = null,
    private val keySupplier: (() -> String?)? = null,
    /** Callback with the HTTP status code when the upstream rejects the key (429/401/403); the wiring decides by status between a cooldown (429) and marking it exhausted (401/403). */
    private val onKeyRejected: ((key: String, retryAfterMs: Long?, status: Int) -> Unit)? = null,
) : StreamingChatModel {
    override val name: String get() = model
    // Remove a trailing /v1 from the address (many compatible services document it that way), so it doesn't become /v1/v1/messages
    private val endpoint = baseUrl.trim().trimEnd('/').removeSuffix("/v1") + "/v1/messages"
    /** The `thinking.type` actually sent: `adaptive`, `disabled`, or null (not sent). */
    private val thinkingType: String? = when (reasoningEffort) {
        null -> null
        "none" -> "disabled"
        else -> "adaptive"
    }?.takeIf { thinkingTypes == null || it in thinkingTypes }
    private val maxTokens = maxTokens ?: OutputLimit.of(capabilities)
    private val json = Json { ignoreUnknownKeys = true }
    private val ephemeral = buildJsonObject { put("type", "ephemeral") }
    /**
     * Thinking blocks ([Part.Thinking.opaque]) carried by the rejected request; they stay in the history, but later requests don't carry them.
     * One model is built per task and its subtasks share it, so several coroutines may use it at once.
     */
    private val staleThinking: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** The server has rejected `tool_choice.disable_parallel_tool_use` (a compatible service that doesn't support it): it is not sent again. */
    @Volatile private var parallelRejected = false

    override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
        val single = SingleToolCall.active() && tools.isNotEmpty()
        val (status, retryAfter, text) = requestWithKeyRotation(::resolveKey, onKeyRejected, ::mapError) { key ->
            withoutRejectedParallel(single) { serial ->
                dropStaleThinking(messages) { HttpSupport.execute(http, request(system, messages, tools, stream = false, serial = serial, key = key.orEmpty())) }
            }
        }
        if (status !in 200..299) throw mapError(status, retryAfter, text)
        return parse(text)
    }

    override suspend fun completeStreaming(
        system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit,
    ): ModelReply {
        var stream = AnthropicStream(endpoint, onText, ::parseUsage)
        val single = SingleToolCall.active() && tools.isNotEmpty()
        // The rejected attempt had no events (HttpSupport.stream doesn't call accept on a non-2xx), so the resend keeps using this stream
        val (status, retryAfter, text) = requestWithKeyRotation(::resolveKey, onKeyRejected, ::mapError) { key ->
            stream = AnthropicStream(endpoint, onText, ::parseUsage)
            withoutRejectedParallel(single) { serial ->
                dropStaleThinking(messages) {
                    HttpSupport.stream(http, request(system, messages, tools, stream = true, serial = serial, key = key.orEmpty()), stream::accept)
                }
            }
        }
        if (status !in 200..299) throw mapError(status, retryAfter, text)
        if (text.isNotEmpty()) return parse(text).also { reply ->
            reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }.takeIf(String::isNotEmpty)?.let(onText)
        }
        return stream.finish()
    }

    private fun resolveKey(): String = keySupplier?.invoke()?.takeIf { it.isNotBlank() } ?: apiKey

    /**
     * Sends once; when the server says the prefix of the returned thinking blocks doesn't match ([STALE_THINKING]), records all thinking blocks sent this time in [staleThinking] and sends again (only once).
     * The documented approach is to remove the block named in the error and those after it; here all are removed so there's no need to locate `messages.N`, at the cost of not carrying earlier valid thinking either.
     * If this attempt carried no thinking blocks it isn't resent, and the error is reported as usual.
     */
    private suspend fun dropStaleThinking(messages: List<Message>, send: suspend () -> RawResponse): RawResponse {
        val sent = messages.filter { it.role == Role.Assistant }.flatMap { it.parts }.filterIsInstance<Part.Thinking>()
            .filter(::replays).mapNotNull { it.opaque }
        val first = send()
        if (first.status != 400 || STALE_THINKING !in first.body || !staleThinking.addAll(sent)) return first
        return send()
    }

    /**
     * Sends once; when this attempt carried `disable_parallel_tool_use` and the server answers 400 naming it (or `tool_choice`), removes it and sends again, and never carries it afterwards.
     * [send] receives whether to send it this time.
     */
    private suspend fun withoutRejectedParallel(single: Boolean, send: suspend (serial: Boolean) -> RawResponse): RawResponse {
        val serial = single && !parallelRejected
        val first = send(serial)
        if (!serial || first.status != 400 || !(first.body.contains(DISABLE_PARALLEL) || first.body.contains("tool_choice"))) return first
        parallelRejected = true
        return send(false)
    }

    /** Whether this block is sent back: not when thinking is turned off; not when it came from another address (only the service that issued a signature accepts it); not when the rejected request carried it ([staleThinking]). */
    private fun replays(p: Part.Thinking): Boolean {
        val opaque = p.opaque ?: return false
        return thinkingType != "disabled" && opaque !in staleThinking && SignedThinking.block(p, endpoint) != null
    }

    private suspend fun request(
        system: String, messages: List<Message>, tools: List<ToolSpec>, stream: Boolean, serial: Boolean = false, key: String = resolveKey(),
    ): Request {
        val systemText = (listOf(system) + messages.filter { it.role == Role.System }
            .map { m -> m.parts.filterIsInstance<Part.Text>().joinToString("\n") { it.text } })
            .filter { it.isNotEmpty() }.joinToString("\n\n")
        val payload = buildJsonObject {
            put("model", model)
            put("max_tokens", maxTokens)
            if (stream) put("stream", true)
            // Anthropic rejects empty text blocks, so the whole field is omitted when system is empty
            if (systemText.isNotBlank()) put("system", buildJsonArray {
                add(buildJsonObject {
                    put("type", "text"); put("text", systemText); put("cache_control", ephemeral)
                })
            })
            if (tools.isNotEmpty()) put("tools", buildJsonArray {
                tools.forEachIndexed { i, t -> add(toolJson(t, last = i == tools.lastIndex)) }
            })
            // Only auto is sent: with thinking on, tool_choice can only be auto or none
            if (serial && tools.isNotEmpty()) putJsonObject("tool_choice") { put("type", "auto"); put(DISABLE_PARALLEL, true) }
            put("messages", buildMessages(messages))
            when (thinkingType) {
                "disabled" -> putJsonObject("thinking") { put("type", "disabled") }
                "adaptive" -> {
                    putJsonObject("thinking") {
                        put("type", "adaptive")
                        put("display", "summarized")
                    }
                    putJsonObject("output_config") { put("effort", reasoningEffort) }
                }
            }
        }
        return Request.Builder().url(endpoint)
            .withHeaders(headers)
            .headerOrReject("x-api-key", key)
            .header("anthropic-version", "2023-06-01")
            .postInference(InferenceProtocol.Anthropic, payload)
            .build()
    }

    private fun mapError(status: Int, retryAfter: String?, body: String): ModelError = ModelAccessErrors.of(status, body, model) ?: when {
        status == 401 || status == 403 -> ModelError.Auth()
        status == 402 || body.contains("credit balance is too low") -> ModelError.QuotaExceeded()
        status == 429 -> ModelError.RateLimited(HttpSupport.retryAfterMs(retryAfter))
        status == 413 || body.contains("prompt is too long") || ModelHttp.contextTooLong(status, body) -> ModelError.ContextTooLong()
        status == 404 -> ModelError.ModelNotFound(model, ModelAccessErrors.jsonDetail(body))
        status == 529 || body.contains("overloaded_error") -> ModelError.Server(529)
        else -> ModelHttp.fallback(status, body)
    }

    private fun toolJson(t: ToolSpec, last: Boolean): JsonObject = buildJsonObject {
        put("name", t.name)
        put("description", t.description)
        put("input_schema", try { json.parseToJsonElement(t.parametersJsonSchema) } catch (e: Exception) {
            throw IllegalArgumentException("工具 ${t.name} 的参数 schema 不是合法 JSON", e)
        })
        if (last) put("cache_control", ephemeral)
    }

    private fun buildMessages(messages: List<Message>): JsonArray {
        // (role, blocks): first merge adjacent same-role messages, then output
        val merged = mutableListOf<Pair<String, MutableList<JsonObject>>>()
        // The conversation is cached up to the last block of the last user message, and the next step reads from the cache when its beginning is the same; assistant messages may end with a thinking block, so they aren't marked.
        // uncached messages at the end, which change every time, don't count: the mark goes before them, and their blocks are merged in as usual, after the mark.
        val stable = messages.size - messages.takeLastWhile { it.uncached }.size
        var mark: Pair<Int, Int>? = null
        messages.forEachIndexed { index, m ->
            if (m.role == Role.System) return@forEachIndexed
            val role = if (m.role == Role.Assistant) "assistant" else "user"
            val blocks = if (role == "assistant") assistantBlocks(m) else userBlocks(m)
            if (blocks.isEmpty()) return@forEachIndexed
            if (merged.lastOrNull()?.first == role) merged.last().second += blocks else merged += role to blocks.toMutableList()
            if (role == "user" && index < stable) mark = merged.lastIndex to merged.last().second.lastIndex
        }
        return buildJsonArray {
            merged.forEachIndexed { i, (role, blocks) ->
                val content = mark?.takeIf { it.first == i }?.let { (_, at) ->
                    blocks.mapIndexed { j, b -> if (j == at) JsonObject(b + ("cache_control" to ephemeral)) else b }
                } ?: blocks
                add(buildJsonObject { put("role", role); put("content", JsonArray(content)) })
            }
        }
    }

    // tool_result must come before the other blocks of the same user message
    private fun userBlocks(m: Message): List<JsonObject> {
        val results = m.parts.filterIsInstance<Part.ToolResult>().map { r ->
            buildJsonObject {
                put("type", "tool_result"); put("tool_use_id", r.callId)
                put("content", r.content); put("is_error", r.isError)
            }
        }
        val rest = m.parts.mapNotNull { p ->
            when {
                p is Part.Text -> buildJsonObject { put("type", "text"); put("text", p.text) }
                p is Part.Image && capabilities.vision -> buildJsonObject {
                    put("type", "image")
                    putJsonObject("source") {
                        put("type", "base64"); put("media_type", p.mime); put("data", p.pngBase64)
                    }
                }
                p is Part.Image -> buildJsonObject {
                    put("type", "text"); put("text", "[screenshot omitted: the current model cannot see images]")
                }
                else -> null
            }
        }
        return results + rest
    }

    // With thinking on, a turn with tool calls must carry back the previous assistant message's thinking blocks verbatim with their signatures, in the order received:
    // newer models write the progress note before a tool call as a separate thinking block placed after the text; moving it forward makes the server treat the earlier content as changed.
    // When thinking is explicitly turned off they aren't carried, so they don't conflict with the current request's thinking settings; neither are those from another address or carried by the rejected request ([replays]).
    private fun assistantBlocks(m: Message): List<JsonObject> = m.parts.mapNotNull { p ->
        when (p) {
            is Part.Thinking -> if (replays(p)) SignedThinking.block(p, endpoint) else null
            is Part.Text -> if (p.text.isEmpty()) null else buildJsonObject { put("type", "text"); put("text", p.text) }
            is Part.ToolCall -> buildJsonObject {
                put("type", "tool_use"); put("id", p.id); put("name", p.name)
                put("input", ToolArgs.obj(p.argsJson))
            }
            else -> null
        }
    }

    private fun parse(text: String): ModelReply {
        try {
            val root = json.parseToJsonElement(text).jsonObject
            val content = root["content"]?.jsonArray ?: throw ModelError.BadResponse("缺少 content")
            val parts = mutableListOf<Part>()
            content.forEach { el ->
                val b = el.jsonObject
                when (b["type"]?.jsonPrimitive?.contentOrNull) {
                    "text" -> b["text"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() }?.let { parts += Part.Text(it) }
                    "thinking" -> {
                        val text = (b["thinking"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                        val signature = (b["signature"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }
                        if (text.isNotEmpty() || signature != null) parts += Part.Thinking(text, signature?.let { SignedThinking.signed(endpoint, it) })
                    }
                    "redacted_thinking" -> (b["data"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }
                        ?.let { parts += Part.Thinking("", SignedThinking.redacted(endpoint, it)) }
                    "tool_use" -> parts += Part.ToolCall(
                        b["id"]!!.jsonPrimitive.content,
                        b["name"]!!.jsonPrimitive.content,
                        (b["input"] ?: JsonObject(emptyMap())).toString(),
                    )
                }
            }
            val reason = (root["stop_reason"] as? JsonPrimitive)?.contentOrNull
            Refusal.check(reason == Refusal.ANTHROPIC_STOP)
            val stop = when (reason) {
                "end_turn", "stop_sequence" -> StopReason.EndTurn
                "tool_use" -> StopReason.ToolUse
                "max_tokens" -> StopReason.MaxTokens
                else -> StopReason.Other
            }
            return ModelReply(parts, stop, parseUsage(root["usage"]))
        } catch (e: ModelError) {
            throw e
        } catch (e: Exception) {
            throw ModelError.BadResponse(e.message.orEmpty().take(200), e)
        }
    }

    private fun parseUsage(el: JsonElement?): Usage? {
        val u = el as? JsonObject ?: return null
        fun n(k: String) = (u[k] as? JsonPrimitive)?.intOrNull
        val inT = n("input_tokens") ?: return null
        val cached = n("cache_read_input_tokens")
        // Anthropic's input_tokens excludes the cached part; normalized to total input. output_tokens includes thinking but doesn't report it separately, so reasoningTokens is recorded as 0
        return Usage(inT + (cached ?: 0) + (n("cache_creation_input_tokens") ?: 0), n("output_tokens") ?: 0, cached ?: 0, cacheReported = cached != null)
    }
}

private class AnthropicStream(
    private val endpoint: String,
    private val onText: (String) -> Unit,
    private val usageOf: (JsonElement?) -> Usage?,
) {
    private data class Block(
        val type: String, val id: String = "", val name: String = "",
        val text: StringBuilder = StringBuilder(), val input: StringBuilder = StringBuilder(), val initialInput: String = "{}",
        val signature: StringBuilder = StringBuilder(), val data: String = "",
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val blocks = sortedMapOf<Int, Block>()
    private val visible = StringBuilder()
    private var usage: JsonObject? = null
    private var reason: String? = null
    private var stopped = false

    fun accept(data: String): Boolean {
        val root = try { json.parseToJsonElement(data).jsonObject }
        catch (e: Exception) { throw ModelError.BadResponse("流式响应不是合法 JSON", e, inStream = true) }
        when ((root["type"] as? JsonPrimitive)?.contentOrNull) {
            "message_start" -> usage = (root["message"] as? JsonObject)?.get("usage") as? JsonObject
            "content_block_start" -> {
                val index = (root["index"] as? JsonPrimitive)?.intOrNull ?: return false
                val b = root["content_block"] as? JsonObject ?: return false
                val type = (b["type"] as? JsonPrimitive)?.contentOrNull ?: return false
                blocks[index] = Block(type,
                    id = (b["id"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                    name = (b["name"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                    initialInput = b["input"]?.toString() ?: "{}",
                    data = (b["data"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                ).also { block ->
                    (b["signature"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotEmpty)?.let(block.signature::append)
                    (b["text"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotEmpty)?.let {
                        block.text.append(it); visible.append(it); onText(visible.toString())
                    }
                }
            }
            "content_block_delta" -> {
                val index = (root["index"] as? JsonPrimitive)?.intOrNull ?: return false
                val block = blocks[index] ?: return false
                val delta = root["delta"] as? JsonObject ?: return false
                when ((delta["type"] as? JsonPrimitive)?.contentOrNull) {
                    "text_delta" -> (delta["text"] as? JsonPrimitive)?.contentOrNull?.let {
                        block.text.append(it); visible.append(it); onText(visible.toString())
                    }
                    "thinking_delta" -> (delta["thinking"] as? JsonPrimitive)?.contentOrNull?.let { block.text.append(it) }
                    "signature_delta" -> (delta["signature"] as? JsonPrimitive)?.contentOrNull?.let { block.signature.append(it) }
                    "input_json_delta" -> (delta["partial_json"] as? JsonPrimitive)?.contentOrNull?.let { block.input.append(it) }
                }
            }
            "message_delta" -> {
                reason = ((root["delta"] as? JsonObject)?.get("stop_reason") as? JsonPrimitive)?.contentOrNull ?: reason
                // Usage is cumulative: fields carrying an integer (output, possibly also input and cache) override those from message_start, missing or null ones are kept; parsed at the end
                (root["usage"] as? JsonObject)?.let { delta ->
                    usage = JsonObject(usage.orEmpty() + delta.filterValues { (it as? JsonPrimitive)?.intOrNull != null })
                }
            }
            "message_stop" -> stopped = true
            "error" -> throw ModelHttp.streamError(root) ?: ModelError.BadResponse(root["error"].toString().take(200))
        }
        return stopped
    }

    fun finish(): ModelReply {
        // When message_delta brings stop_reason all content blocks have arrived, so it counts as complete even without message_stop; having neither means the connection was cut midway
        if (!stopped && reason == null) throw ModelError.StreamCut()
        Refusal.check(reason == Refusal.ANTHROPIC_STOP)
        val parts = blocks.values.mapNotNull { block ->
            when (block.type) {
                "text" -> block.text.toString().takeIf(String::isNotEmpty)?.let(Part::Text)
                "thinking" -> {
                    val text = block.text.toString()
                    val signature = block.signature.toString().takeIf(String::isNotEmpty)
                    if (text.isNotEmpty() || signature != null) Part.Thinking(text, signature?.let { SignedThinking.signed(endpoint, it) }) else null
                }
                "redacted_thinking" -> block.data.takeIf(String::isNotEmpty)?.let { Part.Thinking("", SignedThinking.redacted(endpoint, it)) }
                "tool_use" -> {
                    if (block.id.isEmpty() || block.name.isEmpty()) throw ModelError.BadResponse("工具调用流缺少名称或编号", inStream = true)
                    Part.ToolCall(block.id, block.name, block.input.toString().ifEmpty { block.initialInput })
                }
                else -> null
            }
        }
        val stop = when (reason) {
            "end_turn", "stop_sequence" -> StopReason.EndTurn
            "tool_use" -> StopReason.ToolUse
            "max_tokens" -> StopReason.MaxTokens
            else -> StopReason.Other
        }
        return ModelReply(parts, stop, usageOf(usage))
    }
}

/**
 * A sentence in the error when the prefix of returned thinking blocks doesn't match (the exact text from the Preserved thinking section of the Anthropic docs).
 * An error with only the first half, "Invalid `signature` in `thinking` block", and without this sentence means the signature itself is broken: it isn't resent, and the error is reported as usual.
 */
private const val STALE_THINKING = "bound to a different conversation"

private const val DISABLE_PARALLEL = "disable_parallel_tool_use"

/**
 * Anthropic thinking blocks as recorded in [Part.Thinking.opaque]: a signed thinking block is `{"endpoint":…,"signature":…}`,
 * redacted_thinking is `{"endpoint":…,"redacted":…}`. Only the service that issued a signature accepts it, so replay only accepts blocks received from the same address;
 * those from another address (another Anthropic-compatible service) or stored by another provider's adapter are not sent back.
 */
internal object SignedThinking {
    fun signed(endpoint: String, signature: String): String =
        buildJsonObject { put("endpoint", endpoint); put("signature", signature) }.toString()

    fun redacted(endpoint: String, data: String): String =
        buildJsonObject { put("endpoint", endpoint); put("redacted", data) }.toString()

    /** When [p] is a thinking block received from [endpoint], the block to replay; null for ones from elsewhere or unrecognized. */
    fun block(p: Part.Thinking, endpoint: String): JsonObject? {
        val o = p.opaque?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() } ?: return null
        if ((o["endpoint"] as? JsonPrimitive)?.contentOrNull != endpoint) return null
        (o["redacted"] as? JsonPrimitive)?.contentOrNull?.let { data ->
            return buildJsonObject { put("type", "redacted_thinking"); put("data", data) }
        }
        val signature = (o["signature"] as? JsonPrimitive)?.contentOrNull ?: return null
        return buildJsonObject { put("type", "thinking"); put("thinking", p.text); put("signature", signature) }
    }
}
