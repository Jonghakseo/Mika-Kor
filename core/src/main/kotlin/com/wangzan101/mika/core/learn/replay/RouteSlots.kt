// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.replay

import com.wangzan101.mika.core.miniapp.PageValues

/**
 * Takes parameters from between the template's fixed literal segments, keeping the full original text (including whitespace at the start and end of a parameter). Only a unique split is accepted.
 * No semantic rewriting; complex/ambiguous templates are handed back to the original model, and both paths are checked by RouteMatcher.validated.
 */
internal object RouteSlots {
    private val SLOT = Regex("\\{(\\d+)\\}")
    private const val MAX_CHARS = 8_000
    private const val MAX_SLOTS = 8
    private const val MAX_SEARCH = 128

    fun extract(route: Route, said: String): List<String>? {
        // Both the user's words and the template are compared on the plain text (with mini app page-value markers removed, see PageValues)
        val goal = PageValues.plain(said)
        val template = PageValues.plain(route.template)
        if (goal.length > MAX_CHARS || template.length > MAX_CHARS || route.slots !in 0..MAX_SLOTS) return null
        val holes = SLOT.findAll(template).toList()
        val ids = holes.map { it.groupValues[1].toIntOrNull() ?: return null }
        // The recorder numbers slots in the order of actions, not necessarily the order in the user's words; templates with duplicate or missing numbers are not guessed at.
        if (ids.sorted() != (1..route.slots).toList()) return null
        val parts = SLOT.split(template)
        if (holes.isEmpty()) return emptyList<String>().takeIf {
            goal.filterNot(Char::isWhitespace) == parts.single().filterNot(Char::isWhitespace)
        }
        // Parameter boundaries are matched against the original fixed text; whitespace must not be stripped first, dropping indentation or trailing line breaks.
        // If the fixed segments differ in whitespace, hand back to the original model instead of guessing which whitespace belongs to the parameter.
        if (!goal.startsWith(parts.first())) return null
        if (parts.drop(1).dropLast(1).any(String::isBlank)) return null
        val slots = MutableList(route.slots) { "" }
        val matches = mutableListOf<List<String>>()
        var searched = 0
        var exhausted = false
        fun visit(hole: Int, start: Int) {
            if (matches.size > 1 || exhausted) return
            if (++searched > MAX_SEARCH) { exhausted = true; return }
            if (hole == holes.size) {
                if (start == goal.length && RouteMatcher.validated(route, slots, goal) != null) matches += slots.toList()
                return
            }
            val next = parts[hole + 1]
            if (next.isEmpty()) {
                if (start < goal.length) {
                    slots[ids[hole] - 1] = goal.substring(start)
                    visit(hole + 1, goal.length)
                }
                return
            }
            var end = goal.indexOf(next, start + 1)
            while (end >= 0 && matches.size <= 1 && !exhausted) {
                slots[ids[hole] - 1] = goal.substring(start, end)
                visit(hole + 1, end + next.length)
                end = goal.indexOf(next, end + 1)
            }
        }
        visit(0, parts.first().length)
        return matches.singleOrNull().takeUnless { exhausted }
    }
}
