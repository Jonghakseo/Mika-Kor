// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.memory

import com.wangzan101.mika.core.model.takeWhole
import com.wangzan101.mika.core.screen.observation.ObsKind
import com.wangzan101.mika.core.screen.observation.PlaceKind
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.tool.PACKAGE_NAME_RE

/**
 * Compresses the events of one run into a cross-conversation summary. A pure function, no model call: [label] turns tool names into UI wording, [appLabel] turns package names into app names.
 * Fragmentary tasks that only read the screen a few times and took no action are not recorded ([record] returns null). Apps are stored as package names and websites as host names: they are stable facts to filter and trace back by.
 */
object TaskMemoryRecorder {

    fun record(
        goal: String,
        events: List<RunEvent>,
        now: Long,
        id: String,
        label: (String) -> String = { it },
        appLabel: (String) -> String = { it },
    ): TaskMemory? {
        val acts = events.filterIsInstance<RunEvent.Activity>()
        // No action taken at all (control actions are already excluded when recording), or just a quick look: do not record
        if (acts.none { it.kind != "observe" } && acts.size < 2) return null

        val reads = events.filterIsInstance<RunEvent.Observed>().filter { it.kind == ObsKind.Read.wire && it.text.isNotBlank() }
        val readByStep: Map<Int, String> = reads.groupBy { it.step }.mapValues { (_, xs) -> xs.joinToString("\n") { it.text } }

        val steps = mutableListOf<TaskMemoryStep>()
        var lastObserve: String? = null
        for (a in acts.sortedBy { it.step }) {
            val what = listOfNotNull(label(a.label), where(a.target, appLabel), a.title?.takeIf(String::isNotBlank)).joinToString(" · ")
            val tags = listOfNotNull("对外发出".takeIf { a.outward && !a.failed }, "没成功".takeIf { a.failed })
            val line = "第 ${a.step} 步 $what" + if (tags.isEmpty()) "" else "(${tags.joinToString("、")})"
            // Consecutive reads of the same place are recorded as one line
            if (a.kind == "observe" && line == lastObserve) continue
            lastObserve = if (a.kind == "observe") line else null
            steps += TaskMemoryStep(a.atMs, line.clip(LABEL_MAX), readByStep[a.step].orEmpty().clip(DETAIL_MAX))
        }
        if (steps.isEmpty()) return null

        return TaskMemory(
            id = id,
            // Stored as is (the markers of mini app page values are kept, see PageValues): when searching by text, TaskMemoryIndex compares the plain text itself
            goal = goal.clip(GOAL_MAX),
            conclusion = conclusion(events).clip(CONCLUSION_MAX),
            apps = apps(events, acts),
            sites = sites(events, acts),
            createdAt = now,
            steps = steps.take(STEP_MAX),
        )
    }

    /**
     * Only the outcome word ("办成" (got done), "完成" (completed), "失败" (failed)...), without the text of the answer or the reason. Used for tasks whose answer mostly restates what others wrote
     * (those that read notifications, see [com.wangzan101.mika.core.proactive.NoticeRuns]): the summary can be found by later tasks, so that text is not kept.
     */
    fun outcome(events: List<RunEvent>): String = conclusion(events, text = false)

    /** One-sentence conclusion: first look at the outcome judged after the answer was given; if there is none, fall back to the outcome of the task itself. When [text] is false only the outcome word is kept. */
    private fun conclusion(events: List<RunEvent>, text: Boolean = true): String {
        events.filterIsInstance<RunEvent.OutcomeJudged>().lastOrNull()?.let { j ->
            val word = when (j.outcome) {
                "done" -> "办成"
                "partial" -> "只办成一部分"
                "not_possible" -> "没办成"
                else -> ""
            }
            return listOf(word, j.reason.takeIf { text }.orEmpty()).filter { it.isNotBlank() }.joinToString("：")
        }
        events.filterIsInstance<RunEvent.TaskEnded>().lastOrNull()?.let { e ->
            val word = when (e.outcome) {
                "succeeded" -> "完成"
                "unverified" -> "完成(未核实)"
                "failed" -> "失败"
                "cancelled" -> "已取消"
                "error" -> "出错"
                else -> ""
            }
            return listOf(word, e.answerOrReason.takeIf { text }.orEmpty()).filter { it.isNotBlank() }.joinToString("：")
        }
        return ""
    }

    private fun apps(events: List<RunEvent>, acts: List<RunEvent.Activity>): List<String> =
        (acts.mapNotNull { it.target }.filter { PACKAGE_NAME_RE.matches(it) } +
            events.filterIsInstance<RunEvent.Observed>().mapNotNull { it.place?.takeIf { p -> p.kind == PlaceKind.App }?.name })
            .distinct().take(APP_MAX)

    private fun sites(events: List<RunEvent>, acts: List<RunEvent.Activity>): List<String> =
        (acts.mapNotNull { it.target }.filter { it.startsWith(SITE_PREFIX) }.map { it.removePrefix(SITE_PREFIX).trim() } +
            events.filterIsInstance<RunEvent.Observed>().mapNotNull { it.place?.takeIf { p -> p.kind == PlaceKind.Site }?.name })
            .distinct().take(SITE_MAX)

    /** The human-facing wording of an activity target: "网站 " followed by a domain keeps only the domain, package names become app names, anything else (URLs, search queries) as is; null when empty. */
    private fun where(target: String?, appLabel: (String) -> String): String? = target?.let {
        when {
            it.isBlank() -> null
            it.startsWith(SITE_PREFIX) -> it.removePrefix(SITE_PREFIX).trim()
            PACKAGE_NAME_RE.matches(it) -> appLabel(it)
            else -> it
        }
    }

    /** In the run record, the target of a web page screen is written as `网站 <domain>` (site <domain>). */
    private const val SITE_PREFIX = "网站 "

    private const val GOAL_MAX = 120
    private const val CONCLUSION_MAX = 200
    private const val LABEL_MAX = 200
    private const val DETAIL_MAX = 800
    private const val STEP_MAX = 60
    private const val APP_MAX = 8
    private const val SITE_MAX = 8

    private fun String.clip(max: Int): String = if (length <= max) this else takeWhole(max) + "…"
}
