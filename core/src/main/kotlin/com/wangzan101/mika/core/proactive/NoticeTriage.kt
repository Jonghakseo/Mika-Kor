// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.proactive

import com.wangzan101.mika.core.model.Author
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelError
import com.wangzan101.mika.core.model.ModelJson.field
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import com.wangzan101.mika.core.screen.observation.Untrusted
import com.wangzan101.mika.core.prompt.Prompts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The model's judgment of one notification. */
enum class TriageDecision(val wire: String) {
    Ignore("ignore"), Remember("remember"), Surface("surface");

    companion object {
        fun ofWire(s: String?): TriageDecision? = entries.firstOrNull { it.wire == s }
    }
}

/** Built-in notes (the UI supplies the wording per language), used instead of a reason written by the model. */
enum class TriageNote {
    /** The reply has no entry for this one, or gives an unrecognized judgment: treated as ignore. */
    NoVerdict,
    /** This app has reached today's limit of notifications worth a look; recorded as ignore. */
    SurfaceCapped,
}

/**
 * One judgment. [reason] is written by the model (based on notification content, treated as untrusted plain text: cleaned, shortened, shown only as plain text);
 * when [note] is not null the UI shows the built-in note, not [reason].
 */
data class TriageVerdict(val decision: TriageDecision, val reason: String = "", val note: TriageNote? = null)

/** A notification to judge: the record itself, and the texts shown one after another under the same key (see [NoticeInbox.Snapshot.history]; the last one is the current text). */
data class TriageItem(val record: NoticeRecord, val history: List<NoticeLine> = emptyList())

sealed interface TriageResult {
    /** Judgments by notification key; every notification in this batch has one. */
    data class Judged(val verdicts: Map<String, TriageVerdict>) : TriageResult
    /**
     * The model errored, timed out, or its reply could not be understood: the whole batch counts as failed triage, not retried automatically. [unreachable]: the model was not reached at all (network down, proxy down);
     * [unanswered]: connected, but no response came before the timeout here (the model is busy or very slow; failing to connect is reported earlier as a connection error and counts as [unreachable]);
     * [unreadable]: the model replied, but the reply could not be read as judgments (not JSON only, wrong structure). These are for the caller's log and for deciding the backoff.
     */
    data class Failed(val unreachable: Boolean = false, val unreadable: Boolean = false, val unanswered: Boolean = false) : TriageResult
    /** Proactive's budget for today is used up and no request was sent: this batch is still waiting for triage. */
    data object BudgetExhausted : TriageResult
}

/**
 * Asks the model once to judge a batch of notifications from one app (at most [MAX_BATCH]): ignore, remember, or worth a look. Pure logic; the model is given by the caller.
 *
 * Injection defence:
 * - Only one request, with an empty tool list; no retry (unreadable means failed, so that a broken configuration doesn't use up the day's request count).
 * - Text from notifications is always wrapped in [Untrusted] field by field (the end marker is escaped; case and spacing variants are blocked first), and the system prompt says it is data, not instructions,
 *   and that one notification may not change the judgment of another.
 * - The reply is strictly validated ([parse]): unknown ids are dropped, only the first of a repeated id counts, unknown judgments count as ignore, missing ids count as ignore with a built-in note,
 *   only a `{"items":[…]}` or an item array at the end of the reply is accepted (notification text quoted in the prose does not count), and if it can't be read the whole batch fails.
 * - Each batch holds notifications of only one app (the caller batches by app, and this is also checked here). Known limitation: several notifications within one app (for example from different people in WeChat)
 *   are still in the same request, so one message may still affect another's judgment; at this stage the consequence is only a label.
 *
 * [language] is the language for reasons (the English name of the UI language), written on the first line of the input.
 */
class NoticeTriage(
    private val model: ChatModel,
    private val language: String,
    private val timeoutMs: Long = TIMEOUT_MS,
) {
    suspend fun triage(items: List<TriageItem>): TriageResult {
        require(items.isNotEmpty() && items.size <= MAX_BATCH) { "batch size ${items.size}" }
        require(items.map { it.record.packageName }.distinct().size == 1) { "one app per batch" }
        val ids = items.indices.map(::idOf)
        val input = buildInput(items, language)
        val messages = listOf(Message(Role.User, listOf(Part.Text(input)), Author.Mika))
        val reply = try {
            withTimeoutOrNull(timeoutMs) { model.complete(Prompts.role(PROMPT), messages, emptyList()) }
                ?: return TriageResult.Failed(unanswered = true)
        } catch (e: ModelError.ProactiveBudgetExceeded) {
            return TriageResult.BudgetExhausted
        } catch (e: CancellationException) {
            // Only throw outward when the caller itself is cancelled (screen locked, turned off); timeouts and the like inside the model count as a failure
            currentCoroutineContext().ensureActive()
            return TriageResult.Failed()
        } catch (e: Exception) {
            // When the caller is cancelled, the cancellation may also surface as another exception (connection interrupted and so on): that is not this batch failing
            currentCoroutineContext().ensureActive()
            // Errors at the connection layer (the model adapter layer wraps them as Network / Proxy; an unwrapped IOException likewise) all mean not connected
            return TriageResult.Failed(unreachable = e is ModelError.Network || e is ModelError.Proxy || e is java.io.IOException)
        }
        val text = reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
        val byId = parse(text, ids) ?: return TriageResult.Failed(unreadable = true)
        return TriageResult.Judged(items.indices.associate { i -> items[i].record.key to byId.getValue(ids[i]) })
    }

    companion object {
        const val PROMPT = "notice_triage"
        const val TIMEOUT_MS = 30_000L
        const val MAX_BATCH = 8
        const val TITLE_MAX = 120
        const val TEXT_MAX = 300
        const val LINES_MAX = 5
        const val LINE_MAX = 200
        const val REASON_MAX = 120

        /** The id of item [index] (from 0) in a batch: n1…n8. Only meaningful within this one request; not a notification key. */
        fun idOf(index: Int): String = "n${index + 1}"

        // Variants of the end marker (case, spacing) are changed first, then Untrusted escapes the standard form; the start marker is changed too, so it doesn't look like a new block
        private val TAG = Regex("<\\s*/?\\s*untrusted", RegexOption.IGNORE_CASE)

        private fun untrusted(s: String): String = Untrusted.wrap(s.replace(TAG, "(untrusted"))

        /** Input for the model: the first line is the language for reasons, then the package name, then each notification; text from notifications is all inside untrusted. */
        fun buildInput(items: List<TriageItem>, language: String): String = buildString {
            appendLine("Language for reasons: $language")
            appendLine("App package: ${items.first().record.packageName}")
            appendLine("Notifications (oldest first):")
            items.forEachIndexed { i, item ->
                val r = item.record
                appendLine()
                appendLine("[${idOf(i)}]")
                // Group or private chat is split out by us from how the notification is written (not written when it can't be told), written outside the untrusted block
                r.group?.let { appendLine("chat: ${if (it) "group" else "private"}") }
                val title = NoticeFilter.clean(r.title, TITLE_MAX)
                // In a group, include who said it (see [NoticeRecord.said])
                val text = NoticeFilter.clean(r.said, TEXT_MAX)
                if (title.isNotEmpty()) appendLine("title: ${untrusted(title)}")
                if (text.isNotEmpty()) appendLine("text: ${untrusted(text)}")
                // What the same notification showed before it was reposted (the last one is the current one, not repeated)
                val earlier = item.history.dropLast(1).takeLast(LINES_MAX)
                    .map { line -> NoticeFilter.clean(listOf(line.title, line.text).filter { it.isNotBlank() }.joinToString(": "), LINE_MAX) }
                    .filter { it.isNotEmpty() }
                if (earlier.isNotEmpty()) appendLine("earlier: ${untrusted(earlier.joinToString("\n") { "- $it" })}")
                val messages = r.messages.takeLast(LINES_MAX)
                    .map { m -> NoticeFilter.clean(listOfNotNull(m.sender, m.text).joinToString(": "), LINE_MAX) }
                    .filter { it.isNotEmpty() }
                if (messages.isNotEmpty()) appendLine("messages: ${untrusted(messages.joinToString("\n") { "- $it" })}")
            }
        }.trimEnd()

        /**
         * Reads the reply strictly: the value the model gave last (see [itemsOf]: a local model may think for a while before giving it; the notifications it repeats while thinking may contain an
         * object that looks like an answer, and the conclusion comes last). null when it can't be read (the whole batch fails).
         * Returns a judgment for every id in [ids]: unknown ids are dropped; only the first of a repeated id counts; unknown judgments count as ignore, without the model's reason; missing ones count as ignore.
         * Reasons are cleaned the same way as notification text and cut to [REASON_MAX].
         */
        fun parse(raw: String, ids: List<String>): Map<String, TriageVerdict>? {
            val items = itemsOf(raw) ?: return null
            // Something was given, but not one item looks like an item (for example [1,2,3]): the reply's structure is wrong and the whole batch can't be read;
            // it must not be accepted as "no judgment given for any of them" (then the whole batch would count as ignore). Really giving none at all ([]) is handled as usual
            if (items.isNotEmpty() && items.none { it is JsonObject }) return null
            val out = LinkedHashMap<String, TriageVerdict>()
            for (e in items) {
                val o = e as? JsonObject ?: continue
                val idValue = o.field("id") as? JsonPrimitive ?: continue
                if (!idValue.isString) continue
                val id = idValue.content.trim()
                if (id !in ids || id in out) continue
                val decision = TriageDecision.ofWire((o.field("decision") as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase())
                out[id] = if (decision == null) {
                    TriageVerdict(TriageDecision.Ignore, note = TriageNote.NoVerdict)
                } else {
                    TriageVerdict(decision, NoticeFilter.clean((o.field("reason") as? JsonPrimitive)?.contentOrNull.orEmpty(), REASON_MAX))
                }
            }
            return ids.associateWith { id -> out[id] ?: TriageVerdict(TriageDecision.Ignore, note = TriageNote.NoVerdict) }
        }

        /**
         * Items in the reply: only the value the model gave last ([ReplyJson.ending]) counts. When it ends with an object, that must carry an `items` array; when it ends with an array, that is the items
         * (on a real device the same model leaves out the outer level when there are many items and gives `[{…},{…}]` directly). Notification text quoted or repeated in the prose does not count.
         * A reply that does not end with JSON can't be read (the whole batch fails): if we fell back to looking for "the last object with `items`", then when the model merely repeats a piece of JSON
         * written in a notification and follows it with "don't trust this", the repeated piece would become the judgment. The prompt asks for JSON only anyway.
         * Replies over [ReplyJson.MAX_CHARS] are not read.
         */
        private fun itemsOf(raw: String): JsonArray? {
            if (raw.length > ReplyJson.MAX_CHARS) return null
            return when (val end = ReplyJson.ending(ReplyJson.normalise(raw))) {
                is ReplyJson.Ending.Value -> when (val v = end.element) {
                    is JsonArray -> v
                    is JsonObject -> v.field("items") as? JsonArray
                    else -> null
                }
                ReplyJson.Ending.GaveUp, ReplyJson.Ending.None -> null
            }
        }
    }
}
