// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.memory

import com.wangzan101.mika.core.model.TokenEstimate

/** [message] null means there is no memory to bring this time; [usedIds] are the items actually listed in the block, in list order. */
data class MemoryBlock(val message: String?, val usedIds: List<String>)

/**
 * The memory block of each task: placed as one user message after the conversation history and before the task text.
 *
 * Two ways of giving it:
 * - [Mode.Relevant]: pinned ones + search results above the threshold (approved how-tos listed separately with a cap), total length bound by [MAX_TOKENS]. The old way for lots of memory.
 * - [Mode.Full]: give everything without leaving any out (how-tos still bound by [MAX_PROCEDURES]), total length bound by [FULL_MAX_TOKENS].
 *
 * The product default is [Mode.Auto]: when the memories together don't exceed [FULL_MAX_TOKENS] they are all injected (how-tos too), and only beyond that does it fall back to search.
 * Memory is small to begin with (dozens of items, a few thousand characters), while current models' contexts easily run to hundreds of thousands; full injection misses nothing,
 * and the prefix stays fixed, so after a context cache hit it is cheaper than "what the search finds differs every time".
 * But once memory grows to tens of thousands of characters, stuffing it all in would eat up the context, so search is kept as a fallback.
 */
object MemoryContext {
    const val MAX_TOKENS = 800
    /** Total cap for full injection; exceeding it means it is time to fall back to search (see [Mode.Auto]). */
    const val FULL_MAX_TOKENS = 4_000
    /** With a large context window, full injection can hold more; at least [FULL_MAX_TOKENS], at most [FULL_CAP_TOKENS]. */
    const val FULL_CAP_TOKENS = 32_000

    /** The cap for full injection follows the main model's window: 1/16 of the window, clamped between [FULL_MAX_TOKENS] and [FULL_CAP_TOKENS]; when the window is unknown (<=0) the minimum is used. */
    fun fullBudget(contextTokens: Int?): Int =
        ((contextTokens ?: 0) / 16).coerceIn(FULL_MAX_TOKENS, FULL_CAP_TOKENS)
    const val MAX_PINNED = 5
    const val MAX_RELEVANT = 8
    const val MAX_PROCEDURES = 3
    const val MIN_SCORE = 0.5

    /** [Relevant]: only pinned and retrieved ones; [Full]: everything (oldest dropped when over budget); [Auto]: full when it fits, otherwise fall back to [Relevant]. */
    enum class Mode { Relevant, Full, Auto }

    private const val FACTS_HEADER = "Memories about the user (things the user told you; may be out of date; when they conflict with what the user says now, follow what they say now):"
    const val INFERRED = "inferred"
    private const val INFERRED_MARK = " (your own earlier inference, saved at the user's request; the user did not say this)"
    private const val PROCEDURES_HEADER = "Ways of doing things the user approved (when they conflict with what the user says now, follow what they say now):"

    /**
     * [rewrite]: old tool names mentioned in how-tos are replaced with current ones (see LegacyNames.rewrite); unchanged by default.
     * [mode] keeps the old search behaviour by default; the product path (AgentLoop) passes [Mode.Auto] explicitly.
     */
    fun build(
        items: List<MemoryItem>,
        goal: String,
        lastUserTurn: String?,
        rewrite: (String) -> String = { it },
        mode: Mode = Mode.Relevant,
        /** The main model's context window (tokens); determines the cap for full injection, see [fullBudget]. */
        contextTokens: Int? = null,
    ): MemoryBlock {
        val fullMax = fullBudget(contextTokens)
        val active = items.filter { it.status == MemoryStatus.active }
        if (active.isEmpty()) return MemoryBlock(null, emptyList())
        if (mode == Mode.Full) full(active, rewrite, fullMax)?.let { return it }
        // Auto: if it fits, give everything without leaving any out; if not (memory is already large), fall back to search rather than forcing tens of thousands of characters into the context
        if (mode == Mode.Auto) fullIfFits(active, rewrite, fullMax)?.let { return it }

        val query = listOfNotNull(goal, lastUserTurn).joinToString("\n")
        val ranked = MemoryIndex(active).search(query, limit = active.size)
        val score = ranked.associate { it.first.id to it.second }

        // The how-to cap counts pinned ones too
        var procedures = 0
        fun procedureFits(m: MemoryItem) = m.kind != MemoryKind.procedure || procedures < MAX_PROCEDURES

        val pinned = mutableListOf<MemoryItem>()
        for (m in active.filter { it.pinned }
            .sortedWith(compareByDescending<MemoryItem> { score[it.id] ?: 0.0 }.thenByDescending { it.updatedAt })) {
            if (pinned.size == MAX_PINNED) break
            if (!procedureFits(m)) continue
            if (m.kind == MemoryKind.procedure) procedures++
            pinned += m
        }
        val relevant = mutableListOf<MemoryItem>()
        for ((item, s) in ranked) {
            if (s < MIN_SCORE || relevant.size == MAX_RELEVANT) break
            if (item.pinned || !procedureFits(item)) continue
            if (item.kind == MemoryKind.procedure) procedures++
            relevant += item
        }

        // Keep priority from high to low: pinned (by score) first, relevant (by score) after; when too long, drop from the end
        val keep = (pinned + relevant).toMutableList()
        while (keep.isNotEmpty()) {
            val (message, ids) = render(keep, rewrite)
            if (TokenEstimate.of(message) <= MAX_TOKENS) return MemoryBlock(message, ids)
            keep.removeAt(keep.lastIndex)
        }
        return MemoryBlock(null, emptyList())
    }

    /**
     * Full: pinned ones first, the rest by update time, newest first; at most [MAX_PROCEDURES] how-tos.
     * Over [FULL_MAX_TOKENS], drop the oldest regular items first, then how-tos; if it is still over after dropping everything, return null (hand over to search).
     */
    private fun full(active: List<MemoryItem>, rewrite: (String) -> String, max: Int): MemoryBlock? {
        val (allFacts, allProcedures) = ordered(active)
        val facts = allFacts.toMutableList()
        val procedures = allProcedures.toMutableList()
        while (facts.isNotEmpty() || procedures.isNotEmpty()) {
            val (message, ids) = render(facts + procedures, rewrite)
            if (TokenEstimate.of(message) <= max) return MemoryBlock(message, ids)
            if (facts.isNotEmpty()) facts.removeAt(facts.lastIndex) else procedures.removeAt(procedures.lastIndex)
        }
        return null
    }

    /**
     * Full only if it fits; if not, return null and the caller falls back to search.
     * How-tos are not left out either: cutting to the first few by update time would drop the one relevant to this task (truncation is only done by relevance in search).
     */
    private fun fullIfFits(active: List<MemoryItem>, rewrite: (String) -> String, max: Int): MemoryBlock? {
        val (facts, procedures) = ordered(active, maxProcedures = Int.MAX_VALUE)
        val (message, ids) = render(facts + procedures, rewrite)
        return if (TokenEstimate.of(message) <= max) MemoryBlock(message, ids) else null
    }

    private fun ordered(active: List<MemoryItem>, maxProcedures: Int = MAX_PROCEDURES): Pair<List<MemoryItem>, List<MemoryItem>> {
        val sorted = active.sortedWith(compareByDescending<MemoryItem> { it.pinned }.thenByDescending { it.updatedAt })
        return sorted.filter { it.kind != MemoryKind.procedure } to
            sorted.filter { it.kind == MemoryKind.procedure }.take(maxProcedures)
    }

    private fun render(items: List<MemoryItem>, rewrite: (String) -> String): Pair<String, List<String>> {
        val (procedures, facts) = items.partition { it.kind == MemoryKind.procedure }
        val sections = listOf(FACTS_HEADER to facts, PROCEDURES_HEADER to procedures).filter { it.second.isNotEmpty() }
        val message = sections.joinToString("\n\n") { (header, list) ->
            header + "\n" + list.withIndex().joinToString("\n") { (i, m) ->
                "${i + 1}. ${if (m.kind == MemoryKind.procedure) rewrite(m.content) else m.content}" +
                    // The items Mika summed up itself were not said by the user: this section's heading says "what the user told you", so mark them one by one
                    if (m.source.type == INFERRED) INFERRED_MARK else ""
            }
        }
        return message to (facts + procedures).map { it.id }
    }
}
