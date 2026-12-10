// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.uistate

import kotlin.math.hypot

/**
 * Points to an element by description instead of a ref: [text] is the text it shows or its accessibility name (when typing it may also be the input field's hint), [role] is optional,
 * and when [field] is true only input fields are searched (for typing).
 */
data class ElementQuery(val text: String, val role: String? = null, val field: Boolean = false)

sealed interface DescribedMatch {
    /** [exact]: the name (or hint) is identical to the description; otherwise it was found by prefix or by containment, and the result must say clearly what it actually matched. */
    data class Found(val element: UiElement, val exact: Boolean) : DescribedMatch
    /** More than one matches; in [candidates] the operable ones come first, the rest in screen-read order. */
    data class Ambiguous(val candidates: List<UiElement>) : DescribedMatch
    data object None : DescribedMatch
}

/**
 * Finds the unique element on a screen by description. Whitespace is removed and case ignored before comparing. Searches in layers from strict to loose, using the first layer that gives a result:
 * name (or hint) identical → name starts with the description → name contains the description (this layer only accepts operable elements, so a passage of body text that happens to contain those characters doesn't match).
 * Within a layer, operable ones are preferred (for typing, whether it accepts input; otherwise whether it can be tapped; disabled ones don't count): exactly one means that one;
 * several, or none operable but several matched, is [DescribedMatch.Ambiguous], with no guessing. When [role] is given, only that role is considered.
 */
object DescribedTarget {
    fun match(elements: List<UiElement>, q: ElementQuery): DescribedMatch {
        val want = norm(q.text)
        if (want.isEmpty()) return DescribedMatch.None
        val pool = elements.filter { e ->
            (!q.field || e.editable) && (q.role == null || e.role.equals(q.role.trim(), ignoreCase = true))
        }
        val tiers: List<Pair<(String) -> Boolean, Boolean>> = listOf(
            { s: String -> s == want } to false, { s: String -> s.startsWith(want) } to false, { s: String -> want in s } to true,
        )
        for ((i, tier) in tiers.withIndex()) {
            val (test, actionableOnly) = tier
            val hits = pool.filter { e -> labels(e, q.field).any(test) && (!actionableOnly || usable(e, q.field)) }
            if (hits.isEmpty()) continue
            val usable = hits.filter { usable(it, q.field) }
            return when {
                usable.size == 1 -> DescribedMatch.Found(usable[0], exact = i == 0)
                usable.isEmpty() && hits.size == 1 -> DescribedMatch.Found(hits[0], exact = i == 0)
                else -> DescribedMatch.Ambiguous(usable + (hits - usable.toSet()))
            }
        }
        return DescribedMatch.None
    }

    /** Operable: for typing, whether it accepts input; otherwise whether it can be tapped or accepts input; elements the page marks as disabled don't count. */
    fun usable(e: UiElement, field: Boolean): Boolean =
        UiStates.DISABLED !in e.states && (if (field) e.editable else e.clickable || e.editable)

    /** The closest other named text to [e] (with a different name): used to tell candidates with the same name apart. */
    fun neighbour(e: UiElement, elements: List<UiElement>): String? = elements
        .filter { it !== e && it.name.isNotBlank() && norm(it.name) != norm(e.name) }
        .minByOrNull { hypot((it.centerX - e.centerX).toDouble(), (it.centerY - e.centerY).toDouble()) }?.name

    /** The text an element can be described by: its name; input fields also have their own hint. */
    private fun labels(e: UiElement, field: Boolean): List<String> =
        listOfNotNull(e.name, e.placeholder.takeIf { field || e.editable }).map(::norm).filter { it.isNotEmpty() }

    private fun norm(s: String) = s.filterNot(Char::isWhitespace).lowercase()
}
