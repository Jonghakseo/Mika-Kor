// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Q1+Q2 prototype: the stable key for "locate an item + find the next one, skip those done" in the `do_each` loop, and "scroll to find more".
 *
 * Findings (Q1 verified, Q2 ongoing):
 * - `ref` is renumbered on every screen read, so it cannot identify "the same item" across snapshots;
 * - `resourceId` exists in the real a11y tree, but list items share one structure (same widget type, exactly the same resourceId), so it cannot tell item 1 from item 2;
 * - the identity stable across snapshots and scrolls is `contentKey = role|name` (the content);
 * - items with the same name are told apart **within one screen** by `ordinal` (the position of that name in this snapshot), but ordinal depends on position, breaks after scrolling and cannot be used across screens.
 *
 * This is an unwired prototype, only to validate the stable key and the scrolling approach; it will be settled when `do_each` is properly implemented.
 */
internal class EachCursor {

    /** One matched item: the element visible to the model + locating info. */
    data class Item(
        val contentKey: String, // role|name -- identity stable across snapshots and scrolls
        val ordinal: Int,       // Number of this item among same-name items in this snapshot (0,1,...); only distinguishes same names within this snapshot, not used across screens
        val role: String,
        val name: String,
        val ref: String,        // ref used for tapping in this turn (the clickable ancestor's actionRef, its own ref only if there is none; valid within this snapshot)
    )

    /** Matches [elements] by pattern (role? / text?) and computes contentKey and ordinal for each item. */
    fun match(elements: List<JsonObject>, role: String?, text: String?): List<Item> {
        val count = mutableMapOf<String, Int>()
        val out = mutableListOf<Item>()
        for (e in elements) {
            val r = (e["role"] as? JsonPrimitive)?.contentOrNull ?: ""
            val n = (e["name"] as? JsonPrimitive)?.contentOrNull ?: ""
            // A tap has to land on the clickable ancestor: in find results, actionRef is the clickable ancestor and ref is the hit node itself.
            val ref = (e["actionRef"] as? JsonPrimitive)?.contentOrNull
                ?: (e["ref"] as? JsonPrimitive)?.contentOrNull ?: ""
            val roleOk = role == null || r == role
            val textOk = text == null || n.contains(text)
            if (!roleOk || !textOk) continue
            val ck = "$r|$n"
            val o = count.getOrDefault(ck, 0)
            count[ck] = o + 1
            out += Item(ck, o, r, n, ref)
        }
        return out
    }
}

/**
 * Q2 prototype: scroll cursor -- across many screen reads and scrolls, does each contentKey exactly once and stops at the bottom.
 *
 * Usage (the caller drives scrolling, the cursor only decides):
 * ```
 * var justScrolled = false
 * while (true) {
 *     val elements = readScreen()
 *     when (val s = cursor.advance(elements, justScrolled)) {
 *         is DoNext -> { doItem(s.item); cursor.finish(s.item); justScrolled = false }
 *         Scroll    -> { scrollDown(); justScrolled = true }
 *         End       -> break
 *     }
 * }
 * ```
 *
 * Stop condition: just scrolled once, and this screen read shows no new contentKey (reached the bottom).
 * Known limit: items with the same name (same contentKey) collapse into "do once" -- the element itself does not carry enough to tell two same-name items apart across scrolls;
 * the real fix is finer item matching (making contentKey unique), not the key.
 */
internal class ScrollCursor(
    private val role: String?,
    private val text: String?,
) {
    private val each = EachCursor()
    val seen = mutableSetOf<String>()   // contentKeys seen (across scrolls)
    val done = mutableSetOf<String>()   // contentKeys already handled

    sealed class Step {
        data class DoNext(val item: EachCursor.Item) : Step()
        object Scroll : Step()
        object End : Step()
    }

    /** Given the [elements] read on the current screen and whether it just scrolled [justScrolled], returns the next step. */
    fun advance(elements: List<JsonObject>, justScrolled: Boolean): Step {
        val items = each.match(elements, role, text)
        val newContent = items.filter { it.contentKey !in seen }.map { it.contentKey }
        seen += items.map { it.contentKey }
        val next = items.firstOrNull { it.contentKey !in done }
        if (next != null) return Step.DoNext(next)
        return if (justScrolled && newContent.isEmpty()) Step.End else Step.Scroll
    }

    /** After handling [item], marks its contentKey as done. */
    fun finish(item: EachCursor.Item) {
        done += item.contentKey
    }
}
