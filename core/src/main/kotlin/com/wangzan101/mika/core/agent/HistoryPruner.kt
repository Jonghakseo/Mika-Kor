// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.model.TokenEstimate
import com.wangzan101.mika.core.model.Author
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import com.wangzan101.mika.core.screen.observation.ObsForm
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import com.wangzan101.mika.core.tool.ToolIndex
import com.wangzan101.mika.core.tool.Verb

/**
 * Cuts outdated content during compaction: old UI is long out of date, and old large results can be reread by position; keeping them only bloats the context.
 * Called only in the one call where [ContextCompressor] compacts (messages already sent are normally resent as is); only returns copies, the full history the caller keeps is unchanged;
 * call/result id pairs and other messages are kept as is.
 *
 * Uses one cut line ([Cut]): round trips after the line stay as is; those before it are shortened according to what kind of thing the observation read in the result is ([ObsForm], see [BY_FORM]):
 * UI state (screen reads, screens brought back by actions, element text looked back at) is always replaced with [OMITTED]; page content, command output, files and replies only when the result is large
 * (over [BIG_RESULT_TOKENS] tokens), replacing long fields with [OMITTED_READ]; what the user said (memory) and reference material are not cut. Results without an observation are judged by action.
 * Shortened results keep the outcome (ok, error and reason). The most recent full screen before the line is not cut: later actions and diffs only make sense with it.
 * Images before the line are replaced with placeholders (screen frames that can be looked at again get [olderImage], image files read get [OMITTED_IMAGE]); the user's words and their photos are not cut.
 *
 * When the provider has an explicit image limit ([limitImages]), only the excess is replaced with placeholders, starting from the earliest assistant images.
 */
object HistoryPruner {
    const val OMITTED = "(screen read earlier, omitted; read it again if needed)"
    const val OMITTED_IMAGE = "(old image omitted)"

    /** Placeholder for an earlier screen frame. */
    fun olderImage(imageId: Int) = "(earlier screen image omitted; to see it again use view_past_screens with ids [$imageId])"
    const val OMITTED_READ = "(content read earlier, omitted; read it again with nextOffset, path and so on if needed)"
    /**
     * A tool result over this many tokens counts as a "large result". Tool results are mostly English and JSON (about 4 characters per token),
     * so this is the token count for the old 4000-character line, leaving how English results are cut unchanged; Chinese results are counted by their real usage and count as large earlier than before.
     */
    const val BIG_RESULT_TOKENS = 1_000

    /** How each kind of observation before the line is shortened. */
    private enum class Shrink { Interface, IfBig, Never }

    /** Shortening is set by the form of the observation: UI state is always shortened, pages, command output, files, replies and facts only when large, what the user said never. */
    private val BY_FORM = mapOf(
        ObsForm.Interface to Shrink.Interface,
        ObsForm.Page to Shrink.IfBig, ObsForm.Command to Shrink.IfBig, ObsForm.File to Shrink.IfBig,
        ObsForm.Reply to Shrink.IfBig, ObsForm.Fact to Shrink.IfBig, ObsForm.Image to Shrink.IfBig,
        ObsForm.UserSaid to Shrink.Never,
    )

    /** Reference material the model follows: not cut by size. */
    private val REFERENCE_VERBS = setOf(Verb.KnowledgeSearch, Verb.KnowledgeRead, Verb.SkillSearch, Verb.SkillRead, Verb.MemorySearch)
    /** Results without an observation: actions that read the screen are still shortened as UI state. */
    private val INTERFACE_VERBS = setOf(Verb.Observe, Verb.ListElements, Verb.Diagnose)
    private const val LONG_TEXT = 300
    /** Full screen reads (element text in look-back results goes stale too; looking back does not count as a read itself). */
    private val FULL_VERBS = setOf(Verb.Observe, Verb.ListElements)
    private const val SCREEN = "screen"
    /** Outcome fields always kept when shortening. */
    private val OUTCOME = setOf("ok", "error", "message", "recoverable", "exitCode")

    /** Cut line: the most recent [window] tool round trips stay as is, earlier ones are shortened. */
    data class Cut(val window: Int) {
        init { require(window >= 1) { "need window >= 1" } }

        /** How many round trips lie before the line when there are [rounds] in total. */
        fun before(rounds: Int): Int = (rounds - window).coerceAtLeast(0)
    }

    /** Still over after compaction: keep only the most recent round trip as is. */
    val LAST = Cut(1)

    /** [tools]: looks up the action a call does by its tool name. */
    fun prune(input: List<Message>, tools: ToolIndex, cut: Cut): List<Message> {
        val starts = input.indices.filter { i -> input[i].role == Role.Assistant && input[i].parts.any { it is Part.ToolCall } }
        val k = cut.before(starts.size)
        if (k == 0) return input
        val line = starts[k]
        val names = callVerbs(input, tools)
        val screens = screenResults(input)
        // The most recent full screen before the line
        val anchor = (0 until line).lastOrNull { i ->
            input[i].parts.any { it is Part.ToolResult && (names[it.callId] in FULL_VERBS || screens[it.callId] == true) }
        }
        // The user's words (with photos) are not cut
        return input.mapIndexed { i, m -> if (i >= line || i == anchor || m.author == Author.User) m else shrinkMessage(m, names, screens) }
    }

    /**
     * Catch-all when even the heaviest compaction does not fit: starting from the newest, replace the long fields of tool results (of any kind) over [BIG_RESULT_TOKENS] tokens with [OMITTED_READ],
     * keeping outcome fields, until [fits]. The user's words are not touched.
     */
    fun shrinkOversized(messages: List<Message>, fits: (List<Message>) -> Boolean): List<Message> {
        val out = messages.toMutableList()
        for (i in out.indices.reversed()) {
            if (fits(out)) break
            val m = out[i]
            if (m.author == Author.User || m.parts.none { it is Part.ToolResult && TokenEstimate.of(it.content) > BIG_RESULT_TOKENS }) continue
            out[i] = m.copy(parts = m.parts.map { p ->
                if (p is Part.ToolResult && TokenEstimate.of(p.content) > BIG_RESULT_TOKENS) p.copy(content = shrinkRead(p.content)) else p
            })
        }
        return out
    }

    /** [maxImages]: the provider's known per-request image limit; beyond it, assistant frames are replaced with placeholders starting from the earliest; the user's own words and attachments stay as is. */
    fun limitImages(messages: List<Message>, maxImages: Int): List<Message> {
        require(maxImages >= 0)
        var excess = messages.sumOf { m -> m.parts.count { it is Part.Image } } - maxImages
        if (excess <= 0) return messages
        return messages.map { m ->
            if (m.author == Author.User || excess <= 0) m else {
                val parts = m.parts.map { p ->
                    if (p is Part.Image && excess > 0) {
                        excess--
                        Part.Text(p.screenshotId?.let(::olderImage) ?: OMITTED_IMAGE)
                    } else p
                }
                if (parts == m.parts) m else m.copy(parts = parts)
            }
        }
    }

    private fun shrinkMessage(m: Message, names: Map<String, Verb?>, screens: Map<String, Boolean>): Message {
        val parts = m.parts.map { p ->
            when (p) {
                is Part.Image -> Part.Text(p.screenshotId?.let(::olderImage) ?: OMITTED_IMAGE)
                is Part.ToolResult -> shrinkResult(p, names[p.callId], screens)
                else -> p
            }
        }
        return if (parts == m.parts) m else m.copy(parts = parts)
    }

    private fun shrinkResult(p: Part.ToolResult, verb: Verb?, screens: Map<String, Boolean>): Part.ToolResult {
        val ways = p.reads.mapNotNull { BY_FORM[it.form] }.toSet()
        val content = when {
            Shrink.Never in ways || verb in REFERENCE_VERBS -> p.content
            p.callId in screens -> shrinkScreen(p.content)
            Shrink.Interface in ways || verb in INTERFACE_VERBS -> shrinkInterface(p.content)
            verb == Verb.ViewPastScreens -> shrinkRecall(p.content)
            TokenEstimate.of(p.content) > BIG_RESULT_TOKENS -> shrinkRead(p.content)
            else -> p.content
        }
        return if (content == p.content) p else p.copy(content = content)
    }

    /** Long fields (long strings, large arrays/objects) are replaced with [OMITTED_READ], outcome fields kept; non-JSON is replaced whole. */
    private fun shrinkRead(content: String): String {
        val obj = parse(content) ?: return OMITTED_READ
        return JsonObject(obj.mapValues { (k, v) ->
            val long = if (v is JsonPrimitive) v.isString && v.content.length > LONG_TEXT else v.toString().length > LONG_TEXT
            if (long && k !in OUTCOME) JsonPrimitive(OMITTED_READ) else v
        }).toString()
    }

    private fun callVerbs(messages: List<Message>, tools: ToolIndex): Map<String, Verb?> {
        val verbs = HashMap<String, Verb?>()
        messages.forEach { m -> m.parts.filterIsInstance<Part.ToolCall>().forEach { verbs[it.id] = tools.verb(it.name) } }
        return verbs
    }

    /** Tool results with a screen object: callId → whether the screen is full. */
    private fun screenResults(messages: List<Message>): Map<String, Boolean> {
        val out = HashMap<String, Boolean>()
        messages.forEach { m ->
            m.parts.filterIsInstance<Part.ToolResult>().filter { "\"$SCREEN\":{" in it.content }.forEach { r ->
                (parse(r.content)?.get(SCREEN) as? JsonObject)?.let { out[r.callId] = it["full"] == JsonPrimitive(true) }
            }
        }
        return out
    }

    private fun shrinkRecall(content: String): String {
        val obj = parse(content) ?: return content
        val shots = obj["screenshots"] as? JsonArray ?: return content
        val small = JsonArray(shots.map { e ->
            val o = e as? JsonObject
            if (o == null || "elementsText" !in o) e else JsonObject(o + ("elementsText" to JsonPrimitive(OMITTED)))
        })
        return JsonObject(obj + ("screenshots" to small)).toString()
    }

    private fun shrinkScreen(content: String): String {
        val obj = parse(content) ?: return content
        return JsonObject(obj + (SCREEN to JsonPrimitive(OMITTED))).toString()
    }

    private fun parse(content: String): JsonObject? = try {
        Json.parseToJsonElement(content) as? JsonObject
    } catch (e: SerializationException) {
        null
    }

    /** UI state: element tables, window trees and long fields are replaced with [OMITTED], outcome fields kept. */
    private fun shrinkInterface(content: String): String {
        val obj = parse(content) ?: return content
        val small = obj.mapValues { (k, v) ->
            val long = if (v is JsonPrimitive) v.isString && v.content.length > LONG_TEXT else v.toString().length > LONG_TEXT
            if (k == "elements" || k == ScreenElementTable.KEY || k == "tree" || (long && k !in OUTCOME)) JsonPrimitive(OMITTED) else v
        }
        return JsonObject(small).toString()
    }
}
