// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.uistate

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

object ScreenJson {
    /**
     * The element array for observe; center becomes 0–999, the same as tap coordinates (pixels are only used inside the port); bounds becomes size=[width,height] (same grid, saving two redundant corner coordinates); returns the array and the number of elements cut off.
     * State flags (states, editable, scrollable, focused, secret) normally come with the window tree ([UiTreeJson]); when the snapshot has no window tree (web) they are written on the elements,
     * otherwise the model cannot tell what is checked, what can be tapped, or which part can scroll. The link target href only exists on the web and is always written.
     * Rows that can only be long-pressed (since #1242 they also get entries and carry a ref in the window tree) stay in the table themselves, so every ref in the tree matches;
     * such a row has no name and is not clickable, so [UiElement.meaningful] does not count it (element counts for effect judgment and quality judgment are unchanged).
     */
    fun elements(s: ScreenSnapshot, maxElements: Int): Pair<JsonArray, Int> {
        val all = s.elements.filter { it.meaningful || it.longClickable }
        val ownStates = s.windows.isEmpty()
        val arr = buildJsonArray {
            for (e in all.take(maxElements)) add(buildJsonObject {
                put("ref", e.ref)
                put("role", e.role)
                put("name", e.name)
                put("center", buildJsonObject { put("x", normalize(e.centerX, s.width)); put("y", normalize(e.centerY, s.height)) })
                if (e.bounds.size == 4) put("size", JsonArray(listOf(JsonPrimitive(e.bounds[2] - e.bounds[0]), JsonPrimitive(e.bounds[3] - e.bounds[1]))))
                e.resourceId?.let { put("resourceId", it) }
                if (e.hint) put("hint", true)
                if (ownStates) {
                    val states = UiStates.ALL.filter { it in e.states }
                    if (states.isNotEmpty()) put("states", JsonArray(states.map(::JsonPrimitive)))
                    if (e.editable) put("editable", true)
                    if (e.scrollable) put("scrollable", true)
                    if (e.longClickable) put("longClickable", true)
                    if (e.focused) put("focused", true)
                    if (e.secret) put("secret", true)
                }
                e.href?.let { put("href", it) }
            })
        }
        return arr to (all.size - arr.size).coerceAtLeast(0)
    }
}
