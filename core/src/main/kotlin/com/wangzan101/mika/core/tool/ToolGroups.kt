// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.tool

import com.wangzan101.mika.core.model.ToolSpec

/**
 * Tools are sent to the model in two layers: those always there (general tools of the core, capabilities that aren't folded), and groups per capability (folded, they show only entry tools with short descriptions;
 * on first use they open into the whole group with full text again and stay open for the rest of the task). General tools offered only while a group with a screen is open (takeover, report obstacle, recall screen image, multi-step batch)
 * count as one group [SCREENS], which opens whenever any screen opens it.
 *
 * The order is fixed: always there → [SCREENS] → each capability's group (in registration order). Opening a group changes only the part from that group on,
 * the bytes before it stay the same; the request prefix is invalidated at most once per opening.
 */
internal object ToolGroups {
    /** The group shared by the groups that have a screen. */
    const val SCREENS = "screens"

    /** A frozen tool: full definition, entry definition while folded (null when not an entry tool), and its group (null when always there). */
    class Slot(val full: ToolSpec, val entry: ToolSpec?, val group: String?)

    /**
     * Tools sent to the model at this moment: [expanded] are the open groups (including [SCREENS]); [extra] are definitions the loop adds itself that belong to some group
     * (multi-step batch belongs to [SCREENS]); they go at the end of that group and are given only while that group is open.
     */
    fun layout(slots: List<Slot>, expanded: Set<String>, extra: Map<String, List<ToolSpec>> = emptyMap()): List<ToolSpec> =
        order(slots).flatMap { g ->
            val members = slots.filter { it.group == g }
            if (g == null || g in expanded) members.map { it.full } + extra[g].orEmpty()
            else members.mapNotNull { it.entry }
        }

    /** Order of the groups: always there, [SCREENS], then by the order in which capabilities first appear. */
    fun order(slots: List<Slot>): List<String?> = listOf(null, SCREENS) + slots.mapNotNull { it.group }.filter { it != SCREENS }.distinct()
}
