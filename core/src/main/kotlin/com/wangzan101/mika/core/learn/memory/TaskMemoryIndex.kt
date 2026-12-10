// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.memory

import com.wangzan101.mika.core.miniapp.PageValues

/** Search over cross-conversation task summaries: filter by keyword, app package name and time range, and return the few most relevant (newest first). */
class TaskMemoryIndex(private val items: List<TaskMemory>) {

    /** One entry in the first-layer index: title, time, apps/websites used, one-sentence conclusion and number of steps, without the raw text of steps. */
    data class Hit(
        val id: String,
        val goal: String,
        val conclusion: String,
        val apps: List<String>,
        val sites: List<String>,
        val createdAt: Long,
        val steps: Int,
    )

    /** [query] is searched in the goal, conclusion and step labels (empty = no filter); [app] filters by package name; [since] keeps only those at or after this time. */
    fun search(query: String, app: String?, since: Long?, limit: Int): List<TaskMemory> {
        val q = PageValues.plain(query).trim()
        val appKey = app?.trim()?.takeIf { it.isNotEmpty() }
        return items.asSequence()
            .filter { since == null || it.createdAt >= since }
            .filter { appKey == null || it.apps.contains(appKey) }
            .filter {
                q.isEmpty() || PageValues.plain(it.goal).contains(q, ignoreCase = true) ||
                    it.conclusion.contains(q, ignoreCase = true) ||
                    it.steps.any { s -> s.label.contains(q, ignoreCase = true) }
            }
            .sortedByDescending { it.createdAt }
            .take(limit)
            .toList()
    }

    companion object {
        fun hit(m: TaskMemory): Hit =
            Hit(m.id, m.goal, m.conclusion, m.apps, m.sites, m.createdAt, m.steps.size)
    }
}
