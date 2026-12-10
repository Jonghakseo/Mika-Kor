// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * OpenAI Chat Completions-compatible endpoints (DeepSeek/Qwen/Kimi/GLM/OpenRouter/local services etc.). Differences live only in [capabilities].
 *
 * Providers put thinking in different places: `reasoning_content`, `reasoning`, or `content` is an array of blocks with the thinking in a `thinking` block.
 * Received thinking records which address and which position it came from ([ReasoningVia], stored in [Part.Thinking.opaque]), and requests with tools put it back in the same place as is:
 * some providers require the thinking around tool calls to be passed back and reject the request otherwise. Only thinking received from this address is passed back; thinking from other providers is not sent
 * (providers that don't recognize this field won't receive it). [reasoningField] is the thinking field stated in the model list (`reasoning_content` or
 * `reasoning`): when it is stated, thinking of unknown origin (history saved by older versions) is also passed back in it.
 * When a thinking effort is chosen, `reasoning_effort` is sent as well; for a provider that doesn't list levels in its model list, no value arrives here.
 *
 * The reply limit `max_tokens` is only sent when the model data states a limit ([OutputLimit.known]); otherwise the server default applies. Providers treat it differently
 * (the o series only accepts `max_completion_tokens`, some providers have their own limits). When the caller executes only one tool call per turn ([SingleToolCall]),
 * requests with tools send `parallel_tool_calls: false`, which many unofficial providers don't accept. When the server returns a 400 naming one of these optional fields ([OPTIONAL_FIELDS]),
 * it is dropped and the request sent again, and this model never sends it afterwards (see [withoutRejectedFields]), so they never make a request fail.
 */
class OpenAiCompatModel(
    baseUrl: String,
    private val apiKey: String?,
    private val model: String,
    override val capabilities: Capabilities,
    private val http: OkHttpClient,
    reasoningField: String? = null,
    /** Headers sent with every request (client identification, the session ID a provider needs, etc.; see [ClientHeaders]); the adapter adds the key's header itself. */
    private val headers: Map<String, String> = emptyMap(),
    /** Thinking effort chosen by the user (`reasoning_effort`); null means not sent. */
    private val reasoningEffort: String? = null,
    private val keySupplier: (() -> String?)? = null,
    /** Callback with the HTTP status code when the upstream rejects the key (429/401/403); the wiring decides by status between a cooldown (429) and marking it exhausted (401/403). */
    private val onKeyRejected: ((key: String, retryAfterMs: Long?, status: Int) -> Unit)? = null,
) : StreamingChatModel {
    override val name: String get() = model
    private val endpoint = baseUrl.trimEnd('/') + "/chat/completions"
    private val declaredVia = ReasoningVia.ofField(reasoningField)
    private val json = Json { ignoreUnknownKeys = true }
    private val maxTokens = OutputLimit.known(capabilities)
    /** Optional fields ([OPTIONAL_FIELDS]) the server has rejected; never sent again. One model is built per task, and several coroutines may use it at once. */
    private val rejectedFields: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /**
     * This endpoint's non-streaming reply said "wants to call tools" (`finishReason: tool_calls`) but gave no `tool_calls`
     * (compatible endpoints such as AgentScope Platform have a defective conversion on the non-streaming path). Once set, all requests go streaming; the streaming path is complete.
     */
    private val streamForToolCalls = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun resolveKey(): String? = keySupplier?.invoke()?.takeIf { it.isNotBlank() } ?: apiKey

    private companion object {
        val MARKABLE_ROLES = setOf("system", "user", "tool")
        val EPHEMERAL = buildJsonObject { put("type", "ephemeral") }
        /** The last item of the SSE: the reply is only finished once it arrives. */
        const val STREAM_DONE = "[DONE]"
        const val MAX_TOKENS = "max_tokens"
        const val PARALLEL_TOOL_CALLS = "parallel_tool_calls"
        /** Fields that can be left out and still work, and that can be dropped when the server doesn't accept them. */
        val OPTIONAL_FIELDS = listOf(MAX_TOKENS, PARALLEL_TOOL_CALLS)
    }

    override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
        // This endpoint said "wants to call tools" but gave no tool_calls (see [streamForToolCalls]): the streaming path is complete,
        // so resend once with streaming, and switch this endpoint's requests to streaming, so this non-streaming request isn't wasted again.
        if (streamForToolCalls.get()) return completeStreaming(system, messages, tools) {}
        val reply = completeOnce(system, messages, tools)
        if (reply.stopReason == StopReason.ToolUse && reply.parts.none { it is Part.ToolCall }) {
            streamForToolCalls.set(true)
            return completeStreaming(system, messages, tools) {}
        }
        return reply
    }

    /** One non-streaming request; when the reply is actually SSE, read the stream to the end and assemble it. */
    private suspend fun completeOnce(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
        val single = SingleToolCall.active()
        val response = requestWithKeyRotation(::resolveKey, onKeyRejected, ::mapError) { key ->
            withoutRejectedFields(tools, single) { omit -> HttpSupport.execute(http, request(system, messages, tools, stream = false, omit = omit, single = single, key = key)) }
        }
        val (status, retryAfter, text) = response
        if (status !in 200..299) throw mapError(status, retryAfter, text)
        // Some compatible endpoints don't follow OpenAI's defaults: they reply with SSE even when streaming wasn't requested (common with self-hosted services on this phone or the local network). Read the stream to the end and assemble it; don't take `data:` for bad JSON.
        if (!looksLikeEvents(text)) return parse(text)
        val stream = OpenAiStream({}, ::parseUsage, ::thinking)
        response.replay(eventsOf(text), stream::accept)
        return stream.finish()
    }

    override suspend fun completeStreaming(
        system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit,
    ): ModelReply {
        var stream = OpenAiStream(onText, ::parseUsage, ::thinking)
        val single = SingleToolCall.active()
        val response = requestWithKeyRotation(::resolveKey, onKeyRejected, ::mapError) { key ->
            withoutRejectedFields(tools, single) { omit ->
                stream = OpenAiStream(onText, ::parseUsage, ::thinking)
                var raw = HttpSupport.stream(http, request(system, messages, tools, stream = true, omit = omit, single = single, key = key), stream::accept)
                if (raw.status == 400 && raw.body.contains("stream_options")) {
                    // Some compatible endpoints can stream but have no usage option.
                    stream = OpenAiStream(onText, ::parseUsage, ::thinking)
                    raw = HttpSupport.stream(http, request(system, messages, tools, stream = true, includeUsage = false, omit = omit, single = single, key = key), stream::accept)
                }
                raw
            }
        }
        val (status, retryAfter, text) = response
        if (status !in 200..299) {
            // Compatible endpoints that don't support streaming can still finish the task through the original API; but an endpoint that already switched to streaming because non-streaming lacks tool_calls
            // has neither path working, so report the error directly instead of resending back and forth between the two
            if (status == 400 && text.contains("stream", ignoreCase = true) && !streamForToolCalls.get()) {
                return complete(system, messages, tools).also {
                    it.parts.filterIsInstance<Part.Text>().joinToString("") { part -> part.text }.takeIf(String::isNotEmpty)?.let(onText)
                }
            }
            throw mapError(status, retryAfter, text)
        }
        if (text.isNotEmpty()) return parse(text).also { reply ->
            reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }.takeIf(String::isNotEmpty)?.let(onText)
        }
        return stream.finish()
    }

    /**
     * Send once; when an optional field ([OPTIONAL_FIELDS]) included this time is named by the server in a 400 (it doesn't accept the field, or the number exceeds this model's limit),
     * drop it and send again; later requests never include it and use the server default. Each field is dropped at most once. [send] receives the fields not sent this time.
     */
    private suspend fun withoutRejectedFields(
        tools: List<ToolSpec>, single: Boolean, send: suspend (omit: Set<String>) -> RawResponse,
    ): RawResponse {
        val sent = OPTIONAL_FIELDS.filter { field ->
            when (field) {
                MAX_TOKENS -> maxTokens != null
                PARALLEL_TOOL_CALLS -> single && tools.isNotEmpty()
                else -> false
            }
        }
        while (true) {
            val omit = rejectedFields.toSet()
            val response = send(omit)
            if (response.status != 400) return response
            val named = sent.firstOrNull { it !in omit && response.body.contains(it) } ?: return response
            rejectedFields += named
        }
    }

    private suspend fun request(
        system: String, messages: List<Message>, tools: List<ToolSpec>, stream: Boolean, includeUsage: Boolean = true,
        omit: Set<String>, single: Boolean, key: String? = resolveKey(),
    ): Request {
        val payload = buildJsonObject {
            put("model", model)
            if (MAX_TOKENS !in omit) maxTokens?.let { put(MAX_TOKENS, it) }
            reasoningEffort?.let { put("reasoning_effort", it) }
            // Thinking is only passed back in requests with tools (when tool calls follow one another, the thinking has to continue); side calls without tools don't need it
            val replayReasoning = tools.isNotEmpty()
            // Trailing uncached messages that change every time don't take part in marking: the moving cache mark lands before them
            val stable = messages.size - messages.takeLastWhile { it.uncached }.size
            val wire = listOf(buildJsonObject { put("role", "system"); put("content", system) }) +
                messages.take(stable).flatMap { serialize(it, replayReasoning) }
            val tail = messages.drop(stable).flatMap { serialize(it, replayReasoning) }
            put("messages", JsonArray((if (capabilities.promptCaching == PromptCaching.Explicit) withCacheMarks(wire) else wire) + tail))
            if (tools.isNotEmpty()) putJsonArray("tools") { tools.forEach { add(toolJson(it)) } }
            if (single && tools.isNotEmpty() && PARALLEL_TOOL_CALLS !in omit) put(PARALLEL_TOOL_CALLS, false)
            if (stream) {
                put("stream", true)
                if (includeUsage) putJsonObject("stream_options") { put("include_usage", true) }
            } else {
                // Say explicitly not to stream: when this item is omitted, some compatible endpoints reply with SSE by default
                put("stream", false)
            }
        }
        return Request.Builder().url(endpoint)
            .withHeaders(headers)
            .header("Accept", if (stream) "text/event-stream" else "application/json")
            .apply { if (!key.isNullOrEmpty()) headerOrReject("Authorization", "Bearer $key") }
            .postInference(InferenceProtocol.Chat, payload)
            .build()
    }

    /**
     * Explicit caching: mark the system prompt (always the same), then the last markable message (caching the whole conversation up to this request,
     * so a next request that begins the same way is served from the cache). The server looks back from the mark for an identical beginning, so earlier messages must not be rewritten.
     * String content is turned into one text block and then marked; assistant messages (which may contain only tool calls) are not marked.
     */
    private fun withCacheMarks(wire: List<JsonObject>): List<JsonObject> {
        val last = wire.indexOfLast { (it["role"] as? JsonPrimitive)?.contentOrNull in MARKABLE_ROLES && it["content"] !is JsonNull }
        return wire.mapIndexed { i, m -> if (i == 0 || i == last) marked(m) else m }
    }

    private fun marked(m: JsonObject): JsonObject {
        val blocks = when (val c = m["content"]) {
            is JsonPrimitive -> listOf(buildJsonObject { put("type", "text"); put("text", c.content) })
            is JsonArray -> c.map { it.jsonObject }
            else -> return m
        }
        if (blocks.isEmpty()) return m
        val withMark = blocks.dropLast(1) + JsonObject(blocks.last() + ("cache_control" to EPHEMERAL))
        return JsonObject(m + ("content" to JsonArray(withMark)))
    }

    private fun mapError(status: Int, retryAfter: String?, body: String): ModelError = ModelHttp.openAiError(status, retryAfter, body, model)

    private fun toolJson(t: ToolSpec): JsonObject = buildJsonObject {
        put("type", "function")
        putJsonObject("function") {
            put("name", t.name)
            put("description", t.description)
            put("parameters", try { json.parseToJsonElement(t.parametersJsonSchema) } catch (e: Exception) {
                throw IllegalArgumentException("工具 ${t.name} 的参数 schema 不是合法 JSON", e)
            })
        }
    }

    /** One internal message may expand into several wire messages (each tool result takes one; images can only go in user messages). */
    private fun serialize(m: Message, replayReasoning: Boolean): List<JsonObject> {
        if (m.role == Role.Assistant) return listOf(assistantJson(m, replayReasoning))
        val out = mutableListOf<JsonObject>()
        m.parts.filterIsInstance<Part.ToolResult>().forEach { r ->
            out += buildJsonObject {
                put("role", "tool"); put("tool_call_id", r.callId); put("content", r.content)
            }
        }
        val rest = m.parts.filter { it is Part.Text || it is Part.Image }
        if (rest.isNotEmpty()) {
            val role = if (m.role == Role.System) "system" else "user"
            val hasImage = rest.any { it is Part.Image } && capabilities.vision
            out += buildJsonObject {
                put("role", role)
                if (!hasImage) {
                    put("content", rest.joinToString("\n") { textOf(it) })
                } else {
                    putJsonArray("content") {
                        rest.forEach { p ->
                            add(buildJsonObject {
                                if (p is Part.Image) {
                                    put("type", "image_url")
                                    putJsonObject("image_url") { put("url", "data:${p.mime};base64,${p.pngBase64}") }
                                } else {
                                    put("type", "text"); put("text", textOf(p))
                                }
                            })
                        }
                    }
                }
            }
        }
        return out
    }

    private fun textOf(p: Part): String = when (p) {
        is Part.Text -> p.text
        is Part.Image -> "[screenshot omitted: the current model cannot see images]"
        else -> ""
    }

    /** A piece of received thinking: record this address and the position it was received at, so replay recognizes it. */
    private fun thinking(text: String, via: ReasoningVia) = Part.Thinking(text, via.tag(endpoint))

    /** The thinking in this assistant message that can be passed back to this address, and where to put it back: thinking received here goes in its received position; thinking of unknown origin goes in the field stated in the list; null when neither. */
    private fun replayable(m: Message): Pair<String, ReasoningVia>? {
        val parts = m.parts.filterIsInstance<Part.Thinking>()
        val own = parts.mapNotNull { p -> ReasoningVia.of(p.opaque, endpoint)?.let { p.text to it } }
        if (own.isNotEmpty()) return own.joinToString("") { it.first } to own.first().second
        val declared = declaredVia ?: return null
        val untagged = parts.filter { it.opaque == null }.joinToString("") { it.text }
        return if (untagged.isEmpty()) null else untagged to declared
    }

    private fun assistantJson(m: Message, replayReasoning: Boolean): JsonObject {
        val text = m.parts.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
        val calls = m.parts.filterIsInstance<Part.ToolCall>()
        val replay = if (replayReasoning) replayable(m) else null
        return buildJsonObject {
            put("role", "assistant")
            when {
                // The provider that uses blocks wants the whole thing put back as is: thinking blocks first, text blocks after
                replay?.second == ReasoningVia.ThinkingChunks -> putJsonArray("content") {
                    addJsonObject {
                        put("type", "thinking")
                        putJsonArray("thinking") { addJsonObject { put("type", "text"); put("text", replay.first) } }
                    }
                    if (text.isNotEmpty()) addJsonObject { put("type", "text"); put("text", text) }
                }
                text.isEmpty() && calls.isNotEmpty() -> put("content", JsonNull)
                else -> put("content", text)
            }
            replay?.second?.field?.let { put(it, replay.first) }
            if (calls.isNotEmpty()) putJsonArray("tool_calls") {
                calls.forEach { c ->
                    add(buildJsonObject {
                        put("id", c.id); put("type", "function")
                        putJsonObject("function") { put("name", c.name); put("arguments", ToolArgs.wire(c.argsJson)) }
                    })
                }
            }
        }
    }

    /** Whether the whole reply is SSE (`data: …` one item at a time) or a single JSON. */
    private fun looksLikeEvents(body: String): Boolean {
        val head = body.trimStart()
        return head.startsWith("data:") || head.startsWith("event:")
    }

    /** Split a whole SSE reply into individual events; the content has all arrived, so when the end marker is missing, add one and treat it as a normal finish. */
    private fun eventsOf(body: String): List<String> {
        val out = mutableListOf<String>()
        val framer = SseFramer()
        body.lineSequence().forEach { line -> framer.feed(line)?.let { out += it } }
        framer.flush()?.let { out += it }
        if (out.lastOrNull() != STREAM_DONE) out += STREAM_DONE
        return out
    }

    private fun parse(text: String): ModelReply {
        try {
            val root = json.parseToJsonElement(text).jsonObject
            val choice = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject
                ?: throw ModelError.BadResponse("缺少 choices")
            val msg = choice["message"]?.jsonObject ?: throw ModelError.BadResponse("缺少 message")
            val parts = mutableListOf<Part>()
            ReasoningVia.fields.firstNotNullOfOrNull { via ->
                (msg[via.field!!] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }?.let { it to via }
            }?.let { (t, via) -> parts += thinking(t, via) }
            // Some compatible endpoints (AgentScope Platform) use camelCase fields in non-streaming replies: the body text is in `stringContent`,
            // and `content` is an empty string (not null), so take them on an "if empty, use the next one" basis
            val content = when (val c = msg["content"]) {
                is JsonPrimitive -> c.takeIf { !it.contentOrNull.isNullOrEmpty() } ?: msg["stringContent"]
                else -> c ?: msg["stringContent"]
            }
            when (content) {
                is JsonArray -> {
                    val chunks = ContentChunks.of(content)
                    if (chunks.thinking.isNotEmpty() && parts.isEmpty()) parts += thinking(chunks.thinking, ReasoningVia.ThinkingChunks)
                    if (chunks.text.isNotEmpty()) parts += Part.Text(chunks.text)
                }
                is JsonPrimitive -> content.contentOrNull?.takeIf { it.isNotEmpty() }?.let { parts += Part.Text(it) }
                else -> {}
            }
            ((msg["tool_calls"] ?: msg["toolCalls"]) as? JsonArray)?.forEach { el ->
                val c = el.jsonObject
                val fn = c["function"]!!.jsonObject
                parts += Part.ToolCall(
                    c["id"]!!.jsonPrimitive.content,
                    fn["name"]!!.jsonPrimitive.content,
                    // Some adapters give an empty string for tools without arguments: treat it as `{}`, otherwise the caller's JSON parsing fails
                    fn["arguments"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "{}",
                )
            }
            // Same as above: accept `finish_reason`, and also the camelCase `finishReason`
            val finish = ((choice["finish_reason"] ?: choice["finishReason"]) as? JsonPrimitive)?.contentOrNull
            Refusal.check(finish == Refusal.CHAT_FINISH || !(msg["refusal"] as? JsonPrimitive)?.contentOrNull.isNullOrEmpty())
            val stop = when (finish) {
                "stop" -> StopReason.EndTurn
                "tool_calls", "function_call" -> StopReason.ToolUse
                "length" -> StopReason.MaxTokens
                else -> if (parts.any { it is Part.ToolCall }) StopReason.ToolUse else StopReason.Other
            }
            // Some models emit tool-call markup straight into the body text: first turn it back into calls, strip it when that fails, and don't hand garbage to the UI (see LeakedToolMarkup)
            return LeakedToolMarkup.repair(ModelReply(parts, stop, parseUsage(root["usage"])))
        } catch (e: ModelError) {
            throw e
        } catch (e: Exception) {
            throw ModelError.BadResponse(e.message.orEmpty().take(200), e)
        }
    }

    private fun parseUsage(el: JsonElement?): Usage? {
        val u = el as? JsonObject ?: return null
        // snake_case is OpenAI's spelling; camelCase (non-streaming replies of AgentScope Platform and the like) is accepted as well
        fun int(o: JsonObject?, vararg keys: String): Int? =
            keys.firstNotNullOfOrNull { k -> (o?.get(k) as? JsonPrimitive)?.intOrNull }
        // Compatible APIs use two field names for cache hits; take the value by which field is present
        val hit = int(u, "prompt_cache_hit_tokens")
        val miss = int(u, "prompt_cache_miss_tokens")
        val inT = int(u, "prompt_tokens", "promptTokens") ?: if (hit != null && miss != null) hit + miss else return null
        val outT = int(u, "completion_tokens", "completionTokens") ?: 0
        val detail = int(u["prompt_tokens_details"] as? JsonObject ?: u["promptTokensDetails"] as? JsonObject, "cached_tokens", "cachedTokens")
        val cached = maxOf(detail ?: 0, hit ?: 0).coerceAtMost(inT)
        // completion_tokens includes thinking; some providers report it separately in completion_tokens_details.reasoning_tokens
        val reasoning = (int(u["completion_tokens_details"] as? JsonObject ?: u["completionTokensDetails"] as? JsonObject, "reasoning_tokens", "reasoningTokens") ?: 0).coerceIn(0, outT)
        return Usage(inT, outT, cached, reasoning, cacheReported = detail != null || hit != null)
    }
}

/** A Chat Completions delta can split the name and arguments of the same tool across several frames. */
private class OpenAiStream(
    private val onText: (String) -> Unit,
    private val usageOf: (JsonElement?) -> Usage?,
    private val thinkingOf: (String, ReasoningVia) -> Part.Thinking,
) {
    private data class Call(val id: StringBuilder = StringBuilder(), val name: StringBuilder = StringBuilder(),
        val args: StringBuilder = StringBuilder())

    private val json = Json { ignoreUnknownKeys = true }
    private val visible = StringBuilder()
    private val thinking = StringBuilder()
    private var thinkingVia: ReasoningVia? = null
    private val calls = sortedMapOf<Int, Call>()
    private var usage: Usage? = null
    private var reason: String? = null
    private var done = false
    private var chunks = 0
    private var refused = false

    fun accept(data: String): Boolean {
        if (data == "[DONE]") { done = true; return true }
        val root = try { json.parseToJsonElement(data).jsonObject }
        catch (e: Exception) { throw ModelError.BadResponse("流式响应不是合法 JSON", e, inStream = true) }
        // Some services return 200 when a streaming request fails right at the start; it still has to go into retry and fallback by error type
        ModelHttp.streamError(root)?.let { throw it }
        chunks++
        usageOf(root["usage"])?.let { usage = it }
        val choice = (root["choices"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return false
        (choice["finish_reason"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotEmpty)?.let { reason = it }
        val delta = choice["delta"] as? JsonObject ?: return false
        if (!(delta["refusal"] as? JsonPrimitive)?.contentOrNull.isNullOrEmpty()) refused = true
        ReasoningVia.fields.forEach { via ->
            (delta[via.field!!] as? JsonPrimitive)?.contentOrNull?.let { appendThinking(it, via) }
        }
        when (val content = delta["content"]) {
            is JsonArray -> {
                val chunks = ContentChunks.of(content)
                if (chunks.thinking.isNotEmpty()) appendThinking(chunks.thinking, ReasoningVia.ThinkingChunks)
                appendVisible(chunks.text)
            }
            is JsonPrimitive -> content.contentOrNull?.let(::appendVisible)
            else -> {}
        }
        (delta["tool_calls"] as? JsonArray)?.forEach { item ->
            val obj = item as? JsonObject ?: return@forEach
            val index = (obj["index"] as? JsonPrimitive)?.intOrNull ?: return@forEach
            val call = calls.getOrPut(index, ::Call)
            (obj["id"] as? JsonPrimitive)?.contentOrNull?.let { call.id.append(it) }
            val fn = obj["function"] as? JsonObject
            (fn?.get("name") as? JsonPrimitive)?.contentOrNull?.let { call.name.append(it) }
            (fn?.get("arguments") as? JsonPrimitive)?.contentOrNull?.let { call.args.append(it) }
        }
        return done
    }

    /** Within one reply, thinking is recorded only by the position it was first received at (a provider doesn't switch positions; when both fields are given, only one copy is recorded). */
    private fun appendThinking(t: String, via: ReasoningVia) {
        if (t.isEmpty()) return
        if (thinkingVia == null) thinkingVia = via
        if (via == thinkingVia) thinking.append(t)
    }

    private fun appendVisible(t: String) {
        if (t.isEmpty()) return
        visible.append(t)
        // Strip the preview too first: when the model emits tool-call markup into the body text, don't let the user watch garbage stream past
        onText(LeakedToolMarkup.stripMarkup(visible.toString()))
    }

    fun finish(): ModelReply {
        // A received finish_reason counts as a complete reply: some compatible endpoints don't send [DONE]. Having neither means the connection was cut midway
        if (!done && reason == null) throw ModelError.StreamCut()
        if (chunks == 0) throw ModelError.BadResponse("流式响应没有内容", inStream = true)
        Refusal.check(refused || reason == Refusal.CHAT_FINISH)
        val parts = buildList<Part> {
            thinkingVia?.takeIf { thinking.isNotEmpty() }?.let { add(thinkingOf(thinking.toString(), it)) }
            if (visible.isNotEmpty()) add(Part.Text(visible.toString()))
            calls.values.forEach { c ->
                if (c.name.isEmpty() || c.id.isEmpty()) throw ModelError.BadResponse("工具调用流缺少名称或编号", inStream = true)
                add(Part.ToolCall(c.id.toString(), c.name.toString(), c.args.toString().ifEmpty { "{}" }))
            }
        }
        val stop = when (reason) {
            "stop" -> StopReason.EndTurn
            "tool_calls", "function_call" -> StopReason.ToolUse
            "length" -> StopReason.MaxTokens
            else -> if (calls.isNotEmpty()) StopReason.ToolUse else StopReason.Other
        }
        return LeakedToolMarkup.repair(ModelReply(parts, stop, usage))
    }
}

/**
 * Where a compatible API puts the thinking: [field] is the field name on the assistant message; [ThinkingChunks] means `content` is an array of blocks with the thinking in a `thinking` block.
 * What is recorded in [Part.Thinking.opaque] is `{"endpoint":…,"via":…}`.
 */
internal enum class ReasoningVia(val wire: String, val field: String?) {
    ReasoningContent("reasoning_content", "reasoning_content"),
    Reasoning("reasoning", "reasoning"),
    ThinkingChunks("thinking_chunks", null);

    fun tag(endpoint: String): String = buildJsonObject { put("endpoint", endpoint); put("via", wire) }.toString()

    companion object {
        /** The kinds placed on message fields, recognized in this order (when both are given, `reasoning_content` is taken). */
        val fields = listOf(ReasoningContent, Reasoning)

        fun ofField(name: String?): ReasoningVia? = fields.firstOrNull { it.field == name }

        /** When [opaque] is thinking received from [endpoint], gives its position; null when it came from elsewhere or can't be recognized. */
        fun of(opaque: String?, endpoint: String): ReasoningVia? {
            val o = opaque?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() } ?: return null
            if ((o["endpoint"] as? JsonPrimitive)?.contentOrNull != endpoint) return null
            val via = (o["via"] as? JsonPrimitive)?.contentOrNull
            return entries.firstOrNull { it.wire == via }
        }
    }
}

/** When `content` is an array of blocks: `text` blocks join into the answer, `thinking` blocks (which in turn contain `text` blocks) join into the thinking. Other blocks are ignored. */
private class ContentChunks(val text: String, val thinking: String) {
    companion object {
        fun of(content: JsonArray): ContentChunks {
            val text = StringBuilder()
            val thinking = StringBuilder()
            content.forEach { el ->
                val c = el as? JsonObject ?: return@forEach
                when ((c["type"] as? JsonPrimitive)?.contentOrNull) {
                    "text" -> (c["text"] as? JsonPrimitive)?.contentOrNull?.let(text::append)
                    "thinking" -> when (val t = c["thinking"]) {
                        is JsonArray -> t.forEach { inner ->
                            ((inner as? JsonObject)?.get("text") as? JsonPrimitive)?.contentOrNull?.let(thinking::append)
                        }
                        is JsonPrimitive -> t.contentOrNull?.let(thinking::append)
                        else -> {}
                    }
                }
            }
            return ContentChunks(text.toString(), thinking.toString())
        }
    }
}
