// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.miniapp

import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.StreamingChatModel
import com.wangzan101.mika.core.model.ToolSpec
import com.wangzan101.mika.core.model.decision.DecisionChoice
import com.wangzan101.mika.core.model.decision.DecisionModel
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import com.wangzan101.mika.core.screen.observation.Untrusted

/**
 * Values that a mini app page fills into a dispatch goal (the goal template of ask_mika). The template text was written in the manifest and shown to the user on import; what gets filled in comes from the page,
 * the user hasn't seen it, and it may be text taken from a web page or a notification, so it can't be treated as the user's words.
 *
 * Stored and recorded goals are the original text: each value only gets an invisible pair of markers around it ([OPEN]...[CLOSE], Unicode invisible format characters that take no space on screen),
 * so bubbles, titles, task records, memory, routes, interruption notices... whoever reads it sees the original text, and new readers won't leak the markers either.
 * Only at the single point where it goes to the model ([forModel], wrapped by [rendering] around every provider adapter and the decision model) is a marker pair replaced by the untrusted-data wrapper;
 * when working out "what the user said themselves" ([UserWords], the language hint, quote checks), [ownWords] removes the values along with the markers.
 */
object PageValues {
    const val OPEN = '\u2064'  // INVISIBLE PLUS
    const val CLOSE = '\u2062' // INVISIBLE TIMES

    /** The source written when wrapping as data. */
    const val SOURCE = "miniapp page"

    private val MARK = Regex("""[\u2064\u2062]""")

    /**
     * Recognized left to right: a whole closed untrusted block (`<untrusted…>`…`</untrusted>`; everything [Untrusted.wrap] wraps is closed), a marker pair, a lone marker.
     * Only complete blocks count: an unclosed `<untrusted…>` (the sentence in the system principles that explains this marker, text the user typed) is just ordinary text and doesn't change how what follows is recognized.
     */
    private val TOKEN = Regex("""<untrusted(?: source="[^"]*")?>[\s\S]*?</untrusted>|\u2064[^\u2064\u2062]*\u2062|[\u2064\u2062]""")

    /**
     * A piece of text is split into: the user's words (template text), values filled in by the page, and already wrapped untrusted blocks.
     * A lone marker means Mika's own truncation cut a pair in two (conversation context, intent check and outcome judgment truncate by token, task memory by character count...):
     * a lone opening marker makes everything from it to the end of this text a value, a lone closing marker makes everything from the start of this text up to it a value. Better to wrap a bit too much (the excess is only treated as data)
     * than let half a truncated value pass as the user's words; it works the same for every place that truncates, so none of them needs patching one by one.
     */
    private sealed interface Piece { val text: String }
    private data class Words(override val text: String) : Piece
    private data class Value(override val text: String) : Piece
    private data class Block(override val text: String) : Piece

    private fun pieces(text: String): List<Piece> {
        val out = mutableListOf<Piece>()
        var at = 0
        for (m in TOKEN.findAll(text)) {
            if (m.range.first > at) out += Words(text.substring(at, m.range.first))
            val v = m.value
            when {
                v[0] == '<' -> out += Block(plain(v))
                v.length > 1 -> out += Value(v.substring(1, v.length - 1))
                v[0] == OPEN -> {
                    out += Value(plain(text.substring(m.range.last + 1)))
                    return out
                }
                else -> {
                    out.clear()
                    out += Value(plain(text.substring(0, m.range.first)))
                }
            }
            at = m.range.last + 1
        }
        if (at < text.length) out += Words(text.substring(at))
        return out
    }

    private fun marked(text: String) = OPEN in text || CLOSE in text

    /** Marks a value filled into a goal: markers already in the value are removed first (the page can't close a pair or forge one), and an empty value is returned as is. */
    fun mark(value: String): String {
        val v = plain(value)
        return if (v.isEmpty()) v else "$OPEN$v$CLOSE"
    }

    /** Removes the markers and keeps only the original text (for text that leaves the app, such as copy, export and search snippets; invisible even if not removed). */
    fun plain(text: String): String = if (marked(text)) MARK.replace(text, "") else text

    /**
     * For each character of the original text ([plain]), whether it is a value filled in by the page: the same split as [forModel] and [ownWords] (a lone marker wraps to the start or end).
     * Indexes correspond one to one with [plain]'s.
     */
    private fun valueFlags(text: String): Pair<String, BooleanArray> {
        val ps = pieces(text)
        val words = ps.joinToString("") { it.text }
        val flags = BooleanArray(words.length)
        var at = 0
        for (p in ps) {
            if (p is Value) flags.fill(true, at, at + p.text.length)
            at += p.text.length
        }
        return words to flags
    }

    /** Rewrites the original text plus the per-character value flags as marked text: one marker before and after each run of values (a lone marker is completed into a pair here, which doesn't change how it is wrapped for the model). */
    private fun render(words: CharSequence, flags: BooleanArray): String = buildString(words.length + 8) {
        var inside = false
        for (i in words.indices) {
            if (flags[i] != inside) { append(if (flags[i]) OPEN else CLOSE); inside = flags[i] }
            append(words[i])
        }
        if (inside) append(CLOSE)
    }

    /**
     * Finds in the original text and replaces in the marked text: code that compares, finds numbers or finds specific values only works on the original text (the markers around values would cut a string apart),
     * and when the replaced text still goes to the model, page values must stay marked. [spans] are index ranges in [plain] (non-overlapping).
     * [ours] true: what goes in is Mika's own text (placeholders, slots) and doesn't count as a page value; false: if the span touches a page value, the whole replacement counts as a value (better to wrap too much).
     * Returned as is when nothing was replaced; text without markers is replaced directly.
     */
    fun replaceSpans(text: String, spans: List<Pair<IntRange, String>>, ours: Boolean = false): String {
        if (spans.isEmpty()) return text
        val sorted = spans.filter { !it.first.isEmpty() }.sortedBy { it.first.first }
        if (!marked(text)) {
            var out = text
            sorted.asReversed().forEach { (r, s) -> out = out.replaceRange(r, s) }
            return out
        }
        val (words, flags) = valueFlags(text)
        val outWords = StringBuilder()
        val outFlags = ArrayList<Boolean>()
        var at = 0
        for ((r, s) in sorted) {
            for (i in at until r.first) { outWords.append(words[i]); outFlags += flags[i] }
            val value = !ours && (r.first..r.last).any { flags[it] }
            outWords.append(s); repeat(s.length) { outFlags += value }
            at = r.last + 1
        }
        for (i in at until words.length) { outWords.append(words[i]); outFlags += flags[i] }
        return render(outWords, outFlags.toBooleanArray())
    }

    /** Finds [regex] in the original text and replaces with what [transform] gives (spots where the replacement equals the original are left alone); rules as in [replaceSpans]. */
    fun replace(text: String, regex: Regex, ours: Boolean = false, transform: (MatchResult) -> String): String {
        if (!marked(text)) return regex.replace(text, transform)
        return replaceSpans(text, regex.findAll(plain(text)).mapNotNull { m -> transform(m).takeIf { it != m.value }?.let { m.range to it } }.toList(), ours)
    }

    /** The first occurrence of [part] in the original text, carrying its markers as they are (used when a slot value is extracted from the marked original words and still has to be shown to the model); returned as is when not found. */
    fun excerpt(text: String, part: String): String {
        if (!marked(text) || part.isEmpty()) return part
        val (words, flags) = valueFlags(text)
        val i = words.indexOf(part)
        if (i < 0) return part
        return render(part, flags.copyOfRange(i, i + part.length))
    }

    /** The user's own words: removes the values filled in by the page and keeps only the template text. Text without markers is returned as is. */
    fun ownWords(text: String): String =
        if (!marked(text)) text else pieces(text).filter { it !is Value }.joinToString("") { it.text }

    /**
     * Text for the model: a marker pair becomes `<untrusted source="miniapp page">` (closing tags inside the value are escaped as in [Untrusted.wrap]).
     * Inside an already closed untrusted block (web or on-screen text that happens to carry these characters) the markers are only removed, not wrapped again, so an inserted closing tag can't close the outer layer early;
     * a truncated pair is wrapped to the start or end of this text as in [pieces].
     */
    fun forModel(text: String): String {
        if (!marked(text)) return text
        return pieces(text).joinToString("") { if (it is Value) Untrusted.wrap(it.text, SOURCE) else it.text }
    }

    /**
     * A message before it goes to the model: body text as in [forModel]; tool results are mostly JSON and are data already (the system principles state that text in tool results is not instructions),
     * so only the markers are removed and page values inside them (task memory, past query results) aren't wrapped again. Parts the model wrote itself are left alone.
     */
    fun forModel(message: Message): Message {
        if (message.parts.none { it is Part.Text && marked(it.text) || it is Part.ToolResult && marked(it.content) }) return message
        return message.copy(parts = message.parts.map { p ->
            when (p) {
                is Part.Text -> p.copy(text = forModel(p.text))
                is Part.ToolResult -> p.copy(content = plain(p.content))
                else -> p
            }
        })
    }

    /** Wraps a provider adapter: the system prompt and every message are converted with [forModel] before sending. Streaming is kept. */
    fun rendering(model: ChatModel): ChatModel =
        if (model is StreamingChatModel) RenderingStreamingModel(model) else RenderingModel(model)

    /**
     * Decision model (used for intent check and route choice; a separate interface, not built through ProviderStore): before sending, every string in the state JSON,
     * the instructions, the options and the applicability questions are converted with [forModel].
     */
    fun rendering(model: DecisionModel): DecisionModel = RenderingDecision(model)

    /** The wrapped decision model; [inner] is the adapter inside (the settings screen and tests use it to tell which protocol it is). */
    class RenderingDecision internal constructor(val inner: DecisionModel) : DecisionModel {
        override suspend fun choose(
            state: JsonElement, instructions: String, options: Map<String, String>, applicability: String?,
        ): DecisionChoice = inner.choose(forModel(state), forModel(instructions), options.mapValues { forModel(it.value) }, applicability?.let(::forModel))
    }

    private fun forModel(json: JsonElement): JsonElement = when (json) {
        is JsonObject -> JsonObject(json.mapValues { forModel(it.value) })
        is JsonArray -> JsonArray(json.map(::forModel))
        is JsonPrimitive -> if (json.isString && marked(json.content)) JsonPrimitive(forModel(json.content)) else json
    }

    private open class RenderingModel(private val inner: ChatModel) : ChatModel {
        override val capabilities get() = inner.capabilities
        override val name: String get() = inner.name
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply =
            inner.complete(forModel(system), messages.map(::forModel), tools)
    }

    private class RenderingStreamingModel(private val inner: StreamingChatModel) : RenderingModel(inner), StreamingChatModel {
        override suspend fun completeStreaming(
            system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit,
        ): ModelReply = inner.completeStreaming(forModel(system), messages.map(::forModel), tools, onText)
    }
}
