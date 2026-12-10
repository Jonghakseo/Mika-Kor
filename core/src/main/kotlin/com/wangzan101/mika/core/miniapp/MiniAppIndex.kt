// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.miniapp

import com.wangzan101.mika.core.model.TokenEstimate
import com.wangzan101.mika.core.prompt.Feedback
import com.wangzan101.mika.core.screen.observation.Untrusted
import java.util.concurrent.ConcurrentHashMap

/**
 * The mini app index in the opening context (design doc §10.2): one line per mini app, `id · name · forMika (cut at 60 chars) · table rows, table rows`,
 * so the model knows which mini apps exist without calling a tool; actions and parameters are not listed, use miniapp_open when needed.
 *
 * Order: those whose name this message mentions -> used in the last 7 days (more recent first) -> the rest (more recently updated first), by id within the same tier.
 * Ones written by others (imported) go in a separate section, headed as reference only, with the whole section wrapped in untrusted markers. The whole thing stays within [BUDGET_TOKENS]:
 * lines are added one by one in the order above, stopping when one does not fit, and the end says how many were not listed. The budget is computed on what is sent (wrapped in the shell the caller gives),
 * so with this section the request grows by at most the budget.
 */
object MiniAppIndex {
    const val BUDGET_TOKENS = 600

    /** Budget of the front desk's copy: it is redrawn before every reply, and only needs to recognize names and purposes. */
    const val DESK_BUDGET_TOKENS = 300
    const val FOR_MIKA_CHARS = 60
    private const val RECENT_MS = 7L * 24 * 3600 * 1000
    private val SPACES = Regex("\\s+")

    /**
     * Null when there are no mini apps. [bound] is the mini app bound to this conversation: its card is appended after the index by the App side, not handled here
     * (the parameter is kept, matching the interface in design doc §10.2). [wrap] is the wrapper put around this section when sent to the model (the tag layer of the opening context);
     * the budget includes the wrapper; the opening uses `ContextBuilder.miniAppIndex`, already wrapped.
     */
    fun render(
        apps: List<IndexApp>,
        task: String,
        nowMs: Long,
        budgetTokens: Int = BUDGET_TOKENS,
        @Suppress("UNUSED_PARAMETER") bound: String? = null,
        wrap: (String) -> String = { it },
    ): String? {
        return fit(apps, task, nowMs, budgetTokens, wrap) { kept, dropped -> text(kept, dropped, ::line, "miniapp.index_more") }
    }

    /**
     * The copy for the front desk (the front desk only talks and does not call mini app tools): each line is `name · forMika`, without id or row counts; the order, the separate section for ones written by others,
     * and saying how many did not fit are the same as [render], except miniapp_open is not mentioned. Null when there are no mini apps.
     */
    fun desk(apps: List<IndexApp>, said: String, nowMs: Long, budgetTokens: Int = DESK_BUDGET_TOKENS): String? =
        fit(apps, said, nowMs, budgetTokens, { it }) { kept, dropped -> text(kept, dropped, ::deskLine, "miniapp.desk_index_more") }

    private fun fit(apps: List<IndexApp>, task: String, nowMs: Long, budgetTokens: Int, wrap: (String) -> String,
        text: (List<IndexApp>, Int) -> String): String? {
        if (apps.isEmpty()) return null
        val ordered = apps.sortedWith(order(task, nowMs))
        val kept = mutableListOf<IndexApp>()
        // Once over budget, add no more lines (do not skip ahead to find shorter ones): what goes in is always the ones ranked first
        for (app in ordered) {
            val trial = kept + app
            if (TokenEstimate.of(wrap(text(trial, ordered.size - trial.size))) > budgetTokens) break
            kept += app
        }
        return text(kept, ordered.size - kept.size)
    }

    private fun order(said: String, nowMs: Long): Comparator<IndexApp> {
        val task = PageValues.plain(said)
        fun rank(a: IndexApp) = when {
            a.name.isNotBlank() && task.contains(a.name.trim(), ignoreCase = true) -> 0
            a.usedMs > 0 && nowMs - a.usedMs <= RECENT_MS -> 1
            else -> 2
        }
        // Order within the same tier: used ones by time of use, the rest by update time, newer first; ones mentioned in the message are not compared by time
        fun recency(a: IndexApp) = when (rank(a)) {
            1 -> -a.usedMs
            2 -> -a.updatedMs
            else -> 0L
        }
        return compareBy<IndexApp>({ rank(it) }, { recency(it) }, { it.id })
    }

    /** Own ones first; ones written by others in a separate section; [dropped] is the total number left out of both sections. */
    private fun text(kept: List<IndexApp>, dropped: Int, line: (IndexApp) -> String, moreKey: String): String {
        val foreign = kept.filter { it.foreign }.map(line)
        return buildList {
            addAll(kept.filterNot { it.foreign }.map(line))
            if (foreign.isNotEmpty()) {
                add(Feedback["miniapp.index_foreign"])
                add(Untrusted.wrap(foreign.joinToString("\n")))
            }
            if (dropped > 0) add(Feedback.format(moreKey, "count" to dropped))
        }.joinToString("\n")
    }

    /** One line per mini app: newlines in the name and forMika are merged into spaces; empty segments are left out. */
    private fun line(app: IndexApp): String {
        val tables = app.tables.entries.joinToString(", ") { (t, n) -> "$t $n" }
        return listOf(app.id, flat(app.name), clip(flat(app.forMika)), tables).filter { it.isNotEmpty() }.joinToString(" · ")
    }

    /** One line of the front desk's copy: the name and the clipped forMika. */
    private fun deskLine(app: IndexApp): String =
        listOf(flat(app.name), clip(flat(app.forMika))).filter { it.isNotEmpty() }.joinToString(" · ")

    private fun flat(s: String) = s.replace(SPACES, " ").trim()

    /** Clips to [FOR_MIKA_CHARS] characters (code points), appending an ellipsis when clipped; never splits a surrogate pair. */
    private fun clip(s: String): String {
        if (s.codePointCount(0, s.length) <= FOR_MIKA_CHARS) return s
        return s.substring(0, s.offsetByCodePoints(0, FOR_MIKA_CHARS)) + "…"
    }
}

/**
 * The mini app list the front desk needs before each model call ([MiniAppIndex.desk]) comes from here: the registry is read every time, so creations, renames, deletions and version changes show up next time;
 * each mini app's forMika is remembered by "id + current version": a saved version directory never changes again, so the same version does not need its manifest reread every time.
 * Ones that cannot be read are not remembered and are read again next time; ones no longer in the registry are forgotten as well.
 */
class DeskApps(private val store: MiniAppStore) {
    private val forMika = ConcurrentHashMap<Pair<String, Int>, String>()

    fun list(): List<IndexApp> {
        val entries = store.list()
        forMika.keys.retainAll(entries.mapTo(HashSet()) { it.id to it.version })
        return entries.map { e ->
            val key = e.id to e.version
            val note = forMika[key]
                ?: runCatching { store.manifest(e.id, e.version).forMika }.getOrNull()?.also { forMika[key] = it }
            IndexApp(e.id, e.name, note.orEmpty(), emptyMap(), e.usedMs, e.updatedMs, foreign = e.origin != AppOrigin.Own)
        }
    }
}
