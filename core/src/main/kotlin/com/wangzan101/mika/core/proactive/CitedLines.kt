// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.proactive

import com.wangzan101.mika.core.model.ModelJson.field
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The reading shared by every level of the daily message digest: the model's reply is a list of lines, and each must point to the input items it is based on (ids in this request); lines that can't are dropped;
 * if any cited id is not from this request, the whole line is dropped too.
 * Only the JSON value at the end of the reply ([ReplyJson]) is accepted: `{"<key>":[…]}` or a bare array; other forms and over-long ones can't be read.
 * Each line's text is cleaned the way notification text is, with links and long digit strings masked ([LearnText.maskLinksAndLongNumbers]), and cut to [maxLen];
 * a line that fails the sensitive-information check ([LearnText.sensitive]: passwords, verification codes, card numbers and the like, plus other names for them such as login codes) is dropped whole.
 */
internal object CitedLines {
    /**
     * [brief]: a one-sentence overview given alongside the lines in the reply (only with the form `{"<key>":[…],"brief":"…"}`; used by the daily, weekly and monthly digests).
     * It points to no input, so it is kept only when what it says is exactly the accepted lines: if no line was accepted, or some line was dropped for having no source, failing the sensitive-information check
     * and the like ([NoteDrop.OverLimit] doesn't count—that only means too many were written), the overview may still carry the dropped content, so it is dropped. Null when missing or invalid.
     */
    class Parsed(val lines: List<NoteSignal>, val dropped: Map<NoteDrop, Int>, val brief: String? = null)

    /**
     * [idPrefix] plus a sequence number is an input item's id (`e1`…, `s1`…), [count] in total; at most [maxItems] lines are accepted at once. Null if it can't be read.
     */
    fun parse(raw: String, key: String, idPrefix: String, count: Int, maxItems: Int, maxLen: Int): Parsed? {
        if (raw.length > ReplyJson.MAX_CHARS) return null
        var rawBrief: String? = null
        val items = when (val end = ReplyJson.ending(ReplyJson.normalise(raw))) {
            is ReplyJson.Ending.Value -> when (val v = end.element) {
                is JsonArray -> v
                is JsonObject -> {
                    rawBrief = (v.field("brief") as? JsonPrimitive)?.takeIf { it.isString }?.content
                    v.field(key) as? JsonArray ?: return null
                }
                else -> return null
            }
            else -> return null
        }
        // Something was given, but not one item is an object (such as [1,2,3]): the reply's structure is wrong and can't be read—it must not be accepted as "no lines written"
        // (on the segment digest side, a batch with no lines written would mark the source text as done)
        if (items.isNotEmpty() && items.none { it is JsonObject }) return null
        val dropped = LinkedHashMap<NoteDrop, Int>()
        fun drop(d: NoteDrop) { dropped[d] = (dropped[d] ?: 0) + 1 }
        val out = ArrayList<NoteSignal>()
        items.forEachIndexed { i, e ->
            if (i >= maxItems) return@forEachIndexed drop(NoteDrop.OverLimit)
            val o = e as? JsonObject ?: return@forEachIndexed drop(NoteDrop.Malformed)
            val ids = (o.field("ids") as? JsonArray).orEmpty()
                .map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.trim()?.let { id -> index(id, idPrefix, count) } }
            // Cites an id not in this request: part of this line has no source, so the whole line is dropped (not just that id struck out)
            if (ids.any { it == null }) return@forEachIndexed drop(NoteDrop.UnknownId)
            val valid = ids.filterNotNull().distinct()
            if (valid.isEmpty()) return@forEachIndexed drop(NoteDrop.NoIds)
            val rawText = (o.field("text") as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
            val full = NoticeFilter.clean(rawText, 1_000)
            if (full.isEmpty()) return@forEachIndexed drop(NoteDrop.Malformed)
            if (LearnText.sensitive(full)) return@forEachIndexed drop(NoteDrop.Sensitive)
            val text = NoticeFilter.cap(LearnText.maskLinksAndLongNumbers(full, LearnTuning.NOTE_DIGIT_RUN_MAX), maxLen).trim()
            if (text.isEmpty()) return@forEachIndexed drop(NoteDrop.Malformed)
            out += NoteSignal(valid, text)
        }
        val clean = out.isNotEmpty() && dropped.keys.all { it == NoteDrop.OverLimit }
        return Parsed(out, dropped, if (clean) rawBrief?.let(LearnText::brief) else null)
    }

    fun id(prefix: String, index: Int): String = "$prefix${index + 1}"

    private fun index(id: String, prefix: String, count: Int): Int? {
        if (!id.startsWith(prefix)) return null
        val n = id.substring(prefix.length).toIntOrNull() ?: return null
        return (n - 1).takeIf { it in 0 until count && id(prefix, it) == id }
    }
}
