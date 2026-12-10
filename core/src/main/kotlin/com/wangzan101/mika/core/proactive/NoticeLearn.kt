// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.proactive

import com.wangzan101.mika.core.learn.memory.SensitiveFilter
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
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Why a digest item in the reply was dropped (for counting; no content). */
enum class LearnDrop {
    /** Items beyond [LearnTuning.SIGNALS_MAX]. */
    OverLimit,
    /** Not an object, or has both topic and new, or neither. */
    Malformed,
    /** Cites a notification id not in this batch: the whole entry is dropped (counted once per entry). */
    UnknownId,
    /** Not a single valid notification id. */
    NoIds,
    /** A cited topic id is not one given this time. */
    UnknownTopic,
    /** The new topic's kind is not recognized. */
    BadKind,
    /** The new topic's name is empty. */
    BadLabel,
    /** The name looks like it contains a URL. */
    UrlLike,
    /** The name contains a long run of digits. */
    LongDigits,
    /** The name does not pass the sensitive-information gate. */
    Sensitive,
    /** "Sensitive inferences" is off, but the model gave a new topic marked sensitive. */
    SensitiveOff,
    /** Passed validation, but not accepted when applied to the topic pool: a cited topic was deleted in the meantime, or sensitive inferences were off by then (recorded by the caller). */
    NotApplied,
    /** The new topic has a name the user deleted before (recorded by the caller). */
    Blocked,
}

sealed interface LearnResult {
    /**
     * Understood; [signals] are the validated ones (may be empty), [dropped] is the number dropped (by reason).
     * [contacts] and [contactDropped] are the contact classifications from the same reply (counted apart from the topics, so if one side is broken it does not drag down the other).
     */
    data class Learned(
        val signals: List<LearnSignal>,
        val dropped: Map<LearnDrop, Int>,
        val contacts: List<ContactSignal> = emptyList(),
        val contactDropped: Map<ContactDrop, Int> = emptyMap(),
    ) : LearnResult
    /**
     * The digest did not succeed. [unreachable] true: the model was not reached at all (network down, proxy down); this has nothing to do with the batch's content, and the batch is kept to send later.
     * Otherwise the model returned an error, timed out, or its reply could not be understood: the batch is dropped, not retried. In both cases the caller waits a while before sending the next batch.
     * [unreadable]: the model replied, but the reply could not be read as a result (not JSON only, wrong structure); only used for the caller's log.
     */
    data class Failed(val unreachable: Boolean = false, val unreadable: Boolean = false) : LearnResult
    /** Proactive's budget for today is used up and no request was sent: this batch is still waiting to be digested. */
    data object BudgetExhausted : LearnResult
}

/** An existing topic shown to the model; [id] is the id in the pool (replaced by t1…t30 in the request). */
data class ExistingTopic(val id: String, val kind: TopicKind, val label: String)

/**
 * Learns short topics such as the user's interests, concerns and things they are shopping for from a batch of notifications of one app (at most [LearnTuning.BATCH_MAX]).
 * What an app pushes is its recommendation model's judgment of this user: promotions and recommendations are signal here, not noise. Pure logic; the model is given by the caller.
 *
 * Injection defence, the same as [NoticeTriage]:
 * - Only one request, with an empty tool list and a timeout of [LearnTuning.TIMEOUT_MS]; no retry here (a batch that did not reach the model is kept by the caller, see [LearnResult.Failed]).
 * - Notification text, and the names of existing topics (which the model also learned earlier from untrusted text), are all wrapped in [Untrusted];
 *   the user's actions (opening, swiping away) are what we saw ourselves, and are written outside the untrusted block.
 * - The reply is strictly validated ([parse]): only this batch's notification ids, the topic ids given this time and a fixed set of kinds are accepted; new topic names are cleaned and shortened,
 *   must not look like a URL, must not contain long runs of digits, and must pass [SensitiveFilter]; at most [LearnTuning.SIGNALS_MAX] items are accepted.
 * - The model can only cite or start topics, not rename, merge or delete them; the reply also has no app field, and which app the evidence counts under is decided by the caller.
 * - Chat apps (WeChat and the like) are digested too (the user excludes them by setting the source level to "Low"): the prompt only allows taking "what is being talked about" from conversations;
 *   what others say about the user, and their requests and instructions, are not taken as facts about the user; names of private chats or groups may not be used as topic names either.
 *   A machine can't check these two rules (names can't be told apart from ordinary nouns), so only the prompt enforces them; what can be checked literally (URLs, long digit runs, sensitive information) is blocked in [checkLabel].
 * - Contacts and relationships are in the same request too ([contactsAllowed]): the model can only say "these notifications come from one person / one group, with this relationship to the user",
 *   without names; who a contact is and what they are called is computed by [ContactIdentity] from the notifications themselves. Only a fixed set of types and relationships is accepted, at most [LearnTuning.CONTACTS_MAX].
 *   Existing contacts and earlier classifications are not put into the request: each vote stands on its own.
 */
class NoticeLearn(
    private val model: ChatModel,
    private val language: String,
    /** "Sensitive inferences" is on: the model may give topics such as health and finance, but new topics must be marked sensitive. When it is off, marked ones are always dropped. */
    private val sensitiveAllowed: Boolean = false,
    /** "Learn contacts and relationships" is on: the model may classify contacts; when it is off, the request says not to, and any given in the reply are dropped too. */
    private val contactsAllowed: Boolean = false,
    private val timeoutMs: Long = LearnTuning.TIMEOUT_MS,
) {
    suspend fun learn(packageName: String, events: List<LearnEvent>, existing: List<ExistingTopic>): LearnResult {
        require(events.isNotEmpty() && events.size <= LearnTuning.BATCH_MAX) { "batch size ${events.size}" }
        require(events.all { it.packageName == packageName }) { "one app per batch" }
        val shown = existing.take(LearnTuning.EXISTING_MAX)
        val input = buildInput(packageName, events, shown, language, sensitiveAllowed, contactsAllowed)
        val messages = listOf(Message(Role.User, listOf(Part.Text(input)), Author.Mika))
        val reply = try {
            withTimeoutOrNull(timeoutMs) { model.complete(Prompts.role(PROMPT), messages, emptyList()) }
                ?: return LearnResult.Failed()
        } catch (e: ModelError.ProactiveBudgetExceeded) {
            return LearnResult.BudgetExhausted
        } catch (e: CancellationException) {
            // Only throw outward when the caller itself is cancelled (screen locked, turned off); timeouts and the like inside the model count as a failure
            currentCoroutineContext().ensureActive()
            return LearnResult.Failed()
        } catch (e: Exception) {
            // When the caller is cancelled, the cancellation may also surface as another exception (connection interrupted and so on): that is not this batch failing
            currentCoroutineContext().ensureActive()
            // The connection was never set up (the model is only on the home network and the user is out, and so on): the request did not reach the model; nothing is wrong with this batch
            return LearnResult.Failed(unreachable = e is ModelError.Network || e is ModelError.Proxy)
        }
        val text = reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
        return parse(text, events.size, shown.map { it.id }, sensitiveAllowed, contactsAllowed) ?: LearnResult.Failed(unreadable = true)
    }

    companion object {
        const val PROMPT = "notice_learn"

        fun eventId(index: Int): String = "n${index + 1}"
        fun topicRef(index: Int): String = "t${index + 1}"

        private val TAG = Regex("<\\s*/?\\s*untrusted", RegexOption.IGNORE_CASE)

        private fun untrusted(s: String): String = Untrusted.wrap(s.replace(TAG, "(untrusted"))

        private fun outcomeWire(o: LearnOutcome) = when (o) {
            LearnOutcome.Opened -> "opened"
            LearnOutcome.Dismissed -> "dismissed"
            LearnOutcome.None -> "none"
        }

        /** Input for the model: the first line is the language for topic names, then the package name, existing topics and each notification; text from elsewhere is all inside untrusted. */
        fun buildInput(
            packageName: String,
            events: List<LearnEvent>,
            existing: List<ExistingTopic>,
            language: String,
            sensitiveAllowed: Boolean = false,
            contactsAllowed: Boolean = false,
        ): String = buildString {
            appendLine("Language for labels: $language")
            appendLine("App package: $packageName")
            // We write the mode ourselves, outside the untrusted block
            appendLine("Sensitive topics: ${if (sensitiveAllowed) "allowed" else "not allowed"}")
            appendLine("Contacts: ${if (contactsAllowed) "on" else "off"}")
            appendLine()
            if (existing.isEmpty()) {
                appendLine("Existing topics: none")
            } else {
                appendLine("Existing topics (cite one of these ids when it is about the same subject):")
                existing.forEachIndexed { i, t ->
                    appendLine("[${topicRef(i)}] kind: ${t.kind.wire}, label: ${untrusted(NoticeFilter.clean(t.label, LearnTuning.LABEL_MAX))}")
                }
            }
            appendLine()
            appendLine("Notifications (oldest first):")
            events.forEachIndexed { i, e ->
                appendLine()
                appendLine("[${eventId(i)}] user action: ${outcomeWire(e.outcome)}")
                // Group or private chat is split out by us from how the notification is written (not written when it can't be told), written outside the untrusted block
                e.group?.let { appendLine("chat: ${if (it) "group" else "private"}") }
                val title = NoticeFilter.clean(e.title, LearnTuning.TITLE_MAX)
                val text = NoticeFilter.clean(e.text, LearnTuning.TEXT_MAX)
                if (title.isNotEmpty()) appendLine("title: ${untrusted(title)}")
                if (text.isNotEmpty()) appendLine("text: ${untrusted(text)}")
            }
        }.trimEnd()

        /**
         * Reads the reply strictly: the value the model gave last (see [itemsOf]; the model may think for a while before giving it).
         * null when it can't be read (the whole batch fails). [eventCount] is how many items this batch has (n1…); [topicIds] are the topics shown to the model this time (the pool ids that t1… correspond to, in order).
         * Each item is classified by the fields it carries: one with `topic` / `new` is a topic, one with `type` / `relation` (and neither of the first two) is a contact, regardless of which array it is in;
         * each side has its own limit. If the contacts part is broken the topics are still used, and if the topics part is broken the contacts are still used.
         */
        fun parse(
            raw: String,
            eventCount: Int,
            topicIds: List<String>,
            sensitiveAllowed: Boolean = false,
            contactsAllowed: Boolean = false,
        ): LearnResult.Learned? {
            val (signalItems, contactItems) = itemsOf(raw) ?: return null
            // Something was given, but not one item is an object (for example [1,2,3]): the reply's structure is wrong and the whole batch can't be read; it must not be accepted as "nothing was learned"
            if ((signalItems.isNotEmpty() || contactItems.isNotEmpty()) && (signalItems + contactItems).none { it is JsonObject }) return null
            val dropped = LinkedHashMap<LearnDrop, Int>()
            fun drop(d: LearnDrop) { dropped[d] = (dropped[d] ?: 0) + 1 }
            val out = ArrayList<LearnSignal>()
            signalItems.forEachIndexed { i, e ->
                if (i >= LearnTuning.SIGNALS_MAX) return@forEachIndexed drop(LearnDrop.OverLimit)
                val o = e as? JsonObject ?: return@forEachIndexed drop(LearnDrop.Malformed)
                // An item carrying both topic fields and contact fields counts as neither
                if (present(o, "type") || present(o, "relation")) return@forEachIndexed drop(LearnDrop.Malformed)
                val valid = idsOf(o, eventCount) ?: return@forEachIndexed drop(LearnDrop.UnknownId)
                if (valid.isEmpty()) return@forEachIndexed drop(LearnDrop.NoIds)
                val topic = o.field("topic")
                val new = o.field("new")
                val hasTopic = topic != null && topic !is JsonNull
                val hasNew = new != null && new !is JsonNull
                if (hasTopic == hasNew) return@forEachIndexed drop(LearnDrop.Malformed)
                if (hasTopic) {
                    val ref = (topic as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
                    val index = topicIds.indices.firstOrNull { topicRef(it) == ref } ?: return@forEachIndexed drop(LearnDrop.UnknownTopic)
                    out += LearnSignal(valid, topicId = topicIds[index])
                } else {
                    val n = new as? JsonObject ?: return@forEachIndexed drop(LearnDrop.Malformed)
                    val kind = TopicKind.ofWire((n.field("kind") as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.lowercase())
                        ?: return@forEachIndexed drop(LearnDrop.BadKind)
                    // An item whose flag is written in an unrecognized way is dropped whole: an unreadable "sensitive" flag must not be accepted as unmarked.
                    // It belongs inside new; one on the outer level (next to ids) is accepted too, and a flag in either place counts as marked
                    val inner = flag(n.field("sensitive")) ?: return@forEachIndexed drop(LearnDrop.Malformed)
                    val outer = flag(o.field("sensitive")) ?: return@forEachIndexed drop(LearnDrop.Malformed)
                    val sensitive = inner || outer
                    if (sensitive && !sensitiveAllowed) return@forEachIndexed drop(LearnDrop.SensitiveOff)
                    val rawLabel = (n.field("label") as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
                    when (val r = checkLabel(rawLabel)) {
                        is LabelCheck.Ok -> out += LearnSignal(valid, newKind = kind, newLabel = r.label, sensitive = sensitive)
                        is LabelCheck.Bad -> drop(r.why)
                    }
                }
            }
            val (contacts, contactDropped) = parseContacts(contactItems, eventCount, sensitiveAllowed, contactsAllowed)
            return LearnResult.Learned(out, dropped, contacts, contactDropped)
        }

        /** The contacts part: only this batch's notification ids, a fixed set of types (an unknown one drops the whole item) and relationships (an unknown one is treated as unsure) are accepted; names are never read. */
        private fun parseContacts(
            items: List<JsonElement>,
            eventCount: Int,
            sensitiveAllowed: Boolean,
            contactsAllowed: Boolean,
        ): Pair<List<ContactSignal>, Map<ContactDrop, Int>> {
            val dropped = LinkedHashMap<ContactDrop, Int>()
            fun drop(d: ContactDrop) { dropped[d] = (dropped[d] ?: 0) + 1 }
            if (!contactsAllowed) {
                items.forEach { _ -> drop(ContactDrop.Off) }
                return emptyList<ContactSignal>() to dropped
            }
            val out = ArrayList<ContactSignal>()
            items.forEachIndexed { i, e ->
                if (i >= LearnTuning.CONTACTS_MAX) return@forEachIndexed drop(ContactDrop.OverLimit)
                val o = e as? JsonObject ?: return@forEachIndexed drop(ContactDrop.Malformed)
                val valid = idsOf(o, eventCount) ?: return@forEachIndexed drop(ContactDrop.UnknownId)
                if (valid.isEmpty()) return@forEachIndexed drop(ContactDrop.NoIds)
                val type = ContactType.ofWire(wireOf(o, "type")) ?: return@forEachIndexed drop(ContactDrop.Malformed)
                var relation = ContactRelation.ofWire(wireOf(o, "relation")) ?: ContactRelation.Unknown
                // When "Sensitive inferences" is off, "Partner" is treated as "Not sure"
                if (relation == ContactRelation.Partner && !sensitiveAllowed) relation = ContactRelation.Unknown
                out += ContactSignal(valid, type, relation)
            }
            return out to dropped
        }

        private fun wireOf(o: JsonObject, name: String): String? =
            (o.field(name) as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.lowercase()

        /**
         * Indices of the notifications in this batch that this item cites (deduplicated). If any of them is not a string or not an id in this batch, the whole item is dropped (returns null):
         * if one piece of the basis doesn't match, the conclusion can't be trusted; it is not a matter of dropping only the mismatched id and keeping the conclusion. Segment digest lines are likewise dropped whole.
         */
        private fun idsOf(o: JsonObject, eventCount: Int): List<Int>? {
            val indices = (o.field("ids") as? JsonArray).orEmpty()
                .map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.trim()?.let { id -> eventIndex(id, eventCount) } }
            if (indices.any { it == null }) return null
            return indices.filterNotNull().distinct()
        }

        sealed interface LabelCheck {
            data class Ok(val label: String) : LabelCheck
            data class Bad(val why: LearnDrop) : LabelCheck
        }

        /**
         * New topic name: cleaned the same way as notification text; rejected if it looks like a URL, has a long run of digits or fails the sensitive-information gate (these are checked on the whole untruncated text,
         * so truncating can't hide them); then cut to [LearnTuning.LABEL_MAX]; rejected if empty.
         */
        fun checkLabel(raw: String): LabelCheck {
            val full = NoticeFilter.clean(raw, 1_000)
            if (full.isEmpty()) return LabelCheck.Bad(LearnDrop.BadLabel)
            val normalized = LearnText.nfkc(full)
            if (LearnText.urlLike(normalized)) return LabelCheck.Bad(LearnDrop.UrlLike)
            if (LearnText.longDigits(normalized)) return LabelCheck.Bad(LearnDrop.LongDigits)
            if (LearnText.sensitive(full)) return LabelCheck.Bad(LearnDrop.Sensitive) // The main program's gate, plus other names such as sign-in codes
            val label = NoticeFilter.cap(full, LearnTuning.LABEL_MAX).trim()
            return if (label.isEmpty()) LabelCheck.Bad(LearnDrop.BadLabel) else LabelCheck.Ok(label)
        }

        private fun eventIndex(id: String, count: Int): Int? {
            if (!id.startsWith("n")) return null
            val n = id.substring(1).toIntOrNull() ?: return null
            // Only the standard form n1…nN is accepted (n01 does not count)
            return (n - 1).takeIf { it in 0 until count && eventId(it) == id }
        }

        private fun present(o: JsonObject, name: String): Boolean = o.field(name).let { it != null && it !is JsonNull }

        /**
         * The "sensitive" flag: missing or null means unmarked; JSON true / false are accepted, and the strings "true" / "false" too (some models write it that way,
         * and the meaning is clear). Other forms (other strings, numbers, arrays, objects) are not recognized and return null.
         * Lean to the strict side: if the string "true" were taken as unmarked, it would be accepted even with "Sensitive inferences" off, and stored as not sensitive.
         */
        private fun flag(e: JsonElement?): Boolean? = when {
            e == null || e is JsonNull -> false
            e is JsonPrimitive -> when (e.content.trim().lowercase()) {
                "true" -> true
                "false" -> false
                else -> null
            }
            else -> null
        }

        /** One with `topic` or `new` is a topic. */
        private fun signalShaped(o: JsonObject) = present(o, "topic") || present(o, "new")

        /** One with `type` or `relation` but without `topic` / `new` is a contact. */
        private fun contactShaped(o: JsonObject) = !signalShaped(o) && (present(o, "type") || present(o, "relation"))

        /**
         * Items in the reply, split into two piles: topics and contacts. Only the value the model gave last ([ReplyJson.ending]) counts:
         * - Ending with an object: it must carry a `signals` and/or `contacts` array (if neither is an array, it can't be read).
         * - Ending with an array: the same model sometimes leaves out the outer level and gives `[{…},{…}]` directly; the items inside are piled by their fields.
         * - A reply that does not end with JSON can't be read (the whole batch fails): if we fell back to looking for "the last object with `signals`", then when the model repeats
         *   a piece of JSON written in a notification and follows it with a sentence, the repeated piece would be taken as the conclusion. The prompt asks for JSON only anyway.
         * Replies over [ReplyJson.MAX_CHARS] are not read. In every form the items are piled by their fields (see [signalShaped], [contactShaped]);
         * items that look like neither stay in their original pile, and validation records them as bad. null when it can't be read.
         */
        private fun itemsOf(raw: String): Pair<List<JsonElement>, List<JsonElement>>? {
            if (raw.length > ReplyJson.MAX_CHARS) return null
            val text = ReplyJson.normalise(raw)
            val (sig, con) = when (val end = ReplyJson.ending(text)) {
                is ReplyJson.Ending.Value -> when (val v = end.element) {
                    is JsonArray -> v.filterNot { it is JsonObject && contactShaped(it) } to v.filter { it is JsonObject && contactShaped(it) }
                    is JsonObject -> {
                        val s = v.field("signals") as? JsonArray
                        val c = v.field("contacts") as? JsonArray
                        if (s == null && c == null) return null
                        s.orEmpty().toList() to c.orEmpty().toList()
                    }
                    else -> return null
                }
                ReplyJson.Ending.GaveUp, ReplyJson.Ending.None -> return null
            }
            val sigItems = sig.filterNot { it is JsonObject && contactShaped(it) } + con.filter { it is JsonObject && signalShaped(it) }
            val conItems = con.filterNot { it is JsonObject && signalShaped(it) } + sig.filter { it is JsonObject && contactShaped(it) }
            return sigItems to conItems
        }
    }
}
