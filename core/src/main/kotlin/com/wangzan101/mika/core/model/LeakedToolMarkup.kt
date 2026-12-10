// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Some models dump tool call markup that should go through the `tool_calls` channel straight into the body text:
 * DSML from DeepSeek V3.2 / V4 (`<｜DSML｜invoke name="…">…`), and `<tool_call>{…}</tool_call>` from Qwen-like models.
 * Passed through as is, the UI shows a pile of `<｜｜DSML｜｜ calls>` garbage, and it gets recorded in the history as body text.
 *
 * This does two things, restoring first and then stripping:
 * 1. What can be restored into tool calls is restored (parameters become strings or JSON values per the `string` flag) and handed to the tool engine to run as usual;
 * 2. DSML that can't be restored only has its markup stripped, leaving the body text outside the markup; `<tool_call>` blocks that can't be restored are left as is,
 *    and AgentLoop's leaked-call check (LeakedToolCall) sends it back once instead of delivering it as an answer.
 *
 * It only acts when markup really appears in the body; a normal answer isn't changed by a single character (see the changed check in [repair]).
 * A `<tool_call>` block written in pairs in an answer with valid call JSON inside is treated as a call; this is a deliberate trade-off:
 * showing garbage to the user costs more; when a nonexistent tool is called, the tool engine reports an error as usual.
 */
object LeakedToolMarkup {
    data class Invocation(val name: String, val argsJson: String)

    /** [text] is the body left after stripping the markup; [calls] are the tool calls restored from the markup (may be empty). */
    data class Scan(val text: String, val calls: List<Invocation>)

    /** The vertical bar comes in two forms: full-width `｜` and half-width `|`, and when leaked it is written as one or two of them. */
    private const val B = "[｜|]"

    private fun bars(prefix: String) = prefix + B + "{1,2}\\s*DSML\\s*" + B + "{1,2}"

    private val INVOKE = Regex(
        bars("<") + "\\s*invoke\\s+name\\s*=\\s*\"([^\"]*)\"\\s*>(.*?)</" + B + "{1,2}\\s*DSML\\s*" + B + "{1,2}\\s*invoke\\s*>",
        RegexOption.DOT_MATCHES_ALL,
    )
    private val PARAM = Regex(
        bars("<") + "\\s*parameter\\s+name\\s*=\\s*\"([^\"]*)\"(?:\\s+string\\s*=\\s*\"(true|false)\")?\\s*>(.*?)</" +
            B + "{1,2}\\s*DSML\\s*" + B + "{1,2}\\s*parameter\\s*>",
        RegexOption.DOT_MATCHES_ALL,
    )

    /** Remaining paired/lone tags (the outer `calls`, `function_calls` and the like) are always removed. */
    private val TAG = Regex("</?" + B + "{1,2}\\s*DSML\\s*" + B + "{1,2}[^>]*>")

    /** Qwen-like: `<tool_call>{"name":…,"arguments":…}</tool_call>`. */
    private val TOOL_CALL_BLOCK = Regex(
        "<tool_call>\\s*(.*?)\\s*</tool_call>",
        RegexOption.DOT_MATCHES_ALL,
    )
    private val PIPE_TOOL_CALL_BLOCK = Regex(
        "<" + B + "{1,2}tool_call" + B + "{1,2}\\s*>(.*?)</" + B + "{1,2}tool_call" + B + "{1,2}\\s*>",
        RegexOption.DOT_MATCHES_ALL,
    )

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Common in streaming: a tag that has only just started (`<｜`, `<｜｜DSML`, `<｜｜DSML｜｜ invoke name="pho`).
     * Only matches half a tag that starts with a bar followed by the first few letters of DSML, not normal text (`a<b 这段讲 DSML` doesn't count).
     */
    private val PARTIAL_TAIL = Regex("^/?" + B + "{1,2}\\s*(?:D(?:S(?:M(?:L.*)?)?)?)?$", RegexOption.DOT_MATCHES_ALL)

    /** For streaming preview: on every frame, strip the part of the markup received so far, so the user doesn't see garbage flash by. */
    fun stripMarkup(text: String): String = scan(text).text

    /** Scans body text: strips markup and restores calls. Without markup it is returned as is, with no calls. */
    fun scan(text: String): Scan {
        if (text.isEmpty()) return Scan(text, emptyList())
        var rest = text
        val calls = mutableListOf<Invocation>()

        // 1. DSML: first extract whole invoke blocks, then parameters by parameter
        if (rest.contains("DSML", ignoreCase = true)) {
            for (m in INVOKE.findAll(rest)) {
                val name = m.groupValues[1].trim()
                if (name.isEmpty()) continue
                calls += Invocation(name, paramsJson(m.groupValues[2]))
            }
            if (calls.isNotEmpty()) rest = rest.replace(INVOKE, " ")
            rest = TAG.replace(rest, " ")
        }

        // 2. <tool_call>{…}</tool_call> (JSON inside, possibly one object or an array)
        rest = extractJsonBlocks(rest, TOOL_CALL_BLOCK, calls)
        rest = extractJsonBlocks(rest, PIPE_TOOL_CALL_BLOCK, calls)

        // Streaming preview: don't show half a tag at the end that hasn't fully arrived (`<｜｜DSML｜`, `<｜…`) either
        val lt = rest.lastIndexOf('<')
        if (lt >= 0) {
            val tail = rest.substring(lt + 1)
            if (!tail.contains('>') && PARTIAL_TAIL.matches(tail)) {
                rest = rest.substring(0, lt)
            }
        }
        if (calls.isEmpty() && rest == text) return Scan(text, emptyList())
        // Tidy up blank lines left after stripping the markup; newlines inside the body text are left alone
        rest = rest.lines().joinToString("\n") { it.trimEnd() }.replace(Regex("\n{3,}"), "\n\n").trim()
        return Scan(rest, calls)
    }

    /** Cleans the body text in a reply; when calls are restored, adds [Part.ToolCall] and marks the finish as ToolUse. */
    fun repair(reply: ModelReply): ModelReply {
        if (reply.parts.none { it is Part.Text || it is Part.Thinking }) return reply
        val out = mutableListOf<Part>()
        val calls = mutableListOf<Part.ToolCall>()
        var changed = false
        for (p in reply.parts) {
            if (p is Part.Thinking) {
                // Markup leaked into thinking content is only stripped, not treated as a call: calls are only recognized from the body text
                val cleaned = stripMarkup(p.text)
                if (cleaned != p.text) changed = true
                if (cleaned.isNotEmpty()) out += Part.Thinking(cleaned)
                continue
            }
            if (p !is Part.Text) {
                out += p
                continue
            }
            val scan = scan(p.text)
            if (scan.text != p.text || scan.calls.isNotEmpty()) changed = true
            if (scan.text.isNotEmpty()) out += Part.Text(scan.text)
            scan.calls.forEach { c -> calls += Part.ToolCall(callId(c, calls.size), c.name, c.argsJson) }
        }
        if (!changed) return reply
        out += calls
        return ModelReply(out, if (calls.isEmpty()) reply.stopReason else StopReason.ToolUse, reply.usage)
    }

    /** Parameter block -> tool argument JSON. Ones with `string="false"` are taken as JSON values, the rest as strings. */
    private fun paramsJson(block: String): String {
        if (PARAM.find(block) == null) return "{}"
        return buildJsonObject {
            for (m in PARAM.findAll(block)) {
                val name = m.groupValues[1].trim()
                if (name.isEmpty()) continue
                val raw = m.groupValues[3]
                val isString = m.groupValues[2] != "false"
                put(name, if (isString) JsonPrimitive(raw) else jsonValue(raw))
            }
        }.toString()
    }

    private fun jsonValue(raw: String) = try {
        json.parseToJsonElement(raw)
    } catch (e: Exception) {
        JsonPrimitive(raw)
    }

    /** Build a stable call ID from name + arguments (within one message, further told apart by sequence number), with no random numbers, to keep unit tests easy. */
    private fun callId(c: Invocation, index: Int): String =
        "leaked_" + Integer.toHexString((c.name + "\u0000" + c.argsJson).hashCode()) + "_" + index

    private fun extractJsonBlocks(text: String, block: Regex, calls: MutableList<Invocation>): String {
        // Only strip blocks a call can be reconstructed from; leave the ones that can't as is, for AgentLoop's leaked-call check (LeakedToolCall) to send back for a retry,
        // so that stripping them doesn't leave only a leading "let me check" that gets handed over as the final answer
        return block.replace(text) { m ->
            val found = invocationsOf(m.groupValues[1])
            if (found.isEmpty()) m.value else " ".also { calls += found }
        }
    }

    private fun invocationsOf(body: String): List<Invocation> {
        val element = try {
            json.parseToJsonElement(body)
        } catch (e: Exception) {
            return emptyList()
        }
        val items = when (element) {
            is JsonArray -> element.toList()
            is JsonObject -> listOf(element)
            else -> return emptyList()
        }
        return items.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val name = (obj["name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (name.isEmpty()) return@mapNotNull null
            val args = obj["arguments"] ?: obj["parameters"]
            Invocation(name, when (args) {
                null -> "{}"
                is JsonPrimitive -> (args as JsonPrimitive).contentOrNull ?: "{}"
                else -> args.toString()
            })
        }
    }
}
