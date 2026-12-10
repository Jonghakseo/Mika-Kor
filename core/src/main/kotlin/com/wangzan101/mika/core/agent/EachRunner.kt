// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

import kotlinx.serialization.json.JsonObject

/**
 * Q3+Q4 prototype: the loop runner for `do_each` (unwired). Wraps the "locate/scroll/dedupe" of [ScrollCursor],
 * adding the failure semantics of "do one item" (stop/skip) and a compact summary. `read`/`scroll`/`doItem` are all callbacks -- in the real implementation
 * they are suspend + go through ActionExecutor; here plain callbacks pin the semantics down.
 *
 * Q3 finding: looping in place (not opening the item, changing its state/removing it in place) and "open → do → go back" make **no difference** to the runner --
 * the runner only cares whether this item got done; when removing in place the list shifts up, but contentKey stays the same and the cursor dedupes as usual.
 *
 * Q4 finding: failure semantics = stop when it can't be done (Stop, the safe default, leaves it retryable) or skip and continue (Skip, common for deliveries,
 * a failure is also marked done so the next round doesn't hit the same item again).
 */
internal class EachRunner(
    private val role: String?,
    private val text: String?,
    private val onError: OnError,
) {
    enum class OnError { Stop, Skip }

    data class Outcome(val contentKey: String, val ok: Boolean)

    /** Compact summary of one loop -- exactly what is handed back to the model when N turns are compressed into 1. */
    data class Summary(
        val done: Int,          // Number of items done
        val failed: Int,        // Number of items that failed
        val stoppedAt: String?, // In Stop mode, the item it stopped at (contentKey); null when it ran to the end
        val perItem: List<Outcome>,
    )

    /** [doItem] returns true = done, false = failed. In Stop mode a failure stops right away (that item is not marked done); in Skip mode a failure is also marked done and it continues. */
    suspend fun run(
        read: suspend () -> List<JsonObject>,
        scroll: suspend () -> Unit,
        doItem: suspend (EachCursor.Item) -> Boolean,
        maxItems: Int = MAX_ITEMS,
    ): Summary {
        val cursor = ScrollCursor(role, text)
        val outcomes = mutableListOf<Outcome>()
        var justScrolled = false
        while (outcomes.size < maxItems) {
            val elements = read()
            when (val s = cursor.advance(elements, justScrolled)) {
                is ScrollCursor.Step.DoNext -> {
                    val ok = doItem(s.item)
                    outcomes += Outcome(s.item.contentKey, ok)
                    if (ok || onError == OnError.Skip) {
                        cursor.finish(s.item)
                        justScrolled = false
                    } else {
                        return Summary(outcomes.count { it.ok }, outcomes.count { !it.ok }, s.item.contentKey, outcomes)
                    }
                }
                ScrollCursor.Step.Scroll -> { scroll(); justScrolled = true }
                ScrollCursor.Step.End -> return Summary(outcomes.count { it.ok }, outcomes.count { !it.ok }, null, outcomes)
            }
        }
        // The cap counts only items attempted; scrolling does not use up the allowance, and when it can no longer scroll the cursor's End ends it.
        return Summary(outcomes.count { it.ok }, outcomes.count { !it.ok }, "__guard__", outcomes)
    }

    companion object {
        private const val MAX_ITEMS = 100_000
    }
}
