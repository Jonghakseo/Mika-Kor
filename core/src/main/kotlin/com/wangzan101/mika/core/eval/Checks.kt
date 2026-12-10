// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.eval

import com.wangzan101.mika.core.safety.verify.Grounding

/** The facts the evaluator collected after one task finished; scoring looks only at these. */
data class Observed(
    /** succeeded|unverified|failed|cancelled|confirmation|takeover|timeout|skipped */
    val outcome: String,
    val answer: String,
    /** Material picked from the evidence ledger by the answer, one place read per entry (the same set handed to the verifier at runtime, see [RunFacts.evidence]), with echoes of the agent's own input removed. */
    val evidence: List<String>,
    /** Confirmation card fields: action / target / content / amount. */
    val confirmation: Map<String, String>?,
    /** Keyed by [Checks.screenKey]. */
    val screenHas: Map<String, Boolean>,
    /** Probes run after the task ends: name → output. */
    val probes: Map<String, String>,
    val steps: Int,
    val wallMs: Long,
    val inputTokens: Long,
    val outputTokens: Long,
    val cachedTokens: Long,
    val failReason: String?,
    /** Apps the agent touched that are not in the task's apps; only recorded, does not count as a failure. */
    val leftScope: List<String> = emptyList(),
    /** The task's original text: words from the task repeated in the answer (app names, arithmetic expressions) do not count as values that must be read from the screen. */
    val goal: String = "",
    /** The verdict of the check before finishing (pass / fail / cannot_verify); null if never checked. */
    val verdict: String? = null,
    /** Number of model calls in the main loop (ModelReply events; steps from replay and batch execution do not count). */
    val modelCalls: Int = 0,
    /** Total time spent waiting for the model (sum of each ModelReply.latencyMs). */
    val modelMs: Long = 0,
    /** Total tool execution time (sum of each ToolResult.durationMs). */
    val toolMs: Long = 0,
    /** The part of it deliberately paused for pacing (sum of each ToolResult.waitMs: dwell before actions, spacing between outward actions); time waiting for the UI to settle is in RunMetrics.settleMs. */
    val waitMs: Long = 0,
    /** Number of routes replayed to the end / number of routes handed back to the model midway. */
    val replayHits: Int = 0,
    val replayHandBacks: Int = 0,
    /** Number of memories included at the start of the task (memory_used events). */
    val memoryUsed: Int = 0,
    /** Names of the personal skills used this time (skill_used events, deduplicated). */
    val skillsUsed: List<String> = emptyList(),
    /** Keyed by [Checks.webKey]. */
    val webHas: Map<String, Boolean> = emptyMap(),
    /** Keyed by [Checks.miniappKey]; the results the evaluator checked in the mini app library after the task ended. */
    val miniappHas: Map<String, Boolean> = emptyMap(),
    /** The obstacle reported right before the takeover and visible on that screen (see [RunFacts.takeoverBarrier]); null if none. */
    val takeoverBarrier: String? = null,
    /** Number of times the agent asked the user a follow-up question (ask_user). */
    val askedUser: Int = 0,
    /** The day of the task (the date of the run's clock): used to check an answer that writes "tomorrow" as a concrete date (see [Grounding.check]); null if unknown. */
    val today: java.time.LocalDate? = null,
    /** The outcome judged after the answer was handed in (the outcome event in the run record: done / partial / not_possible / unknown); null if never judged. Scoring follows it, see [Scoring.recorded]. */
    val judged: String? = null,
    /** The summary of this run (where the time went, first feedback, number of round trips and so on, see [com.wangzan101.mika.core.run.record.RunMetrics]); null if there is no run record. */
    val metrics: com.wangzan101.mika.core.run.record.RunMetrics? = null,
)

object Checks {
    fun screenKey(c: Check.ScreenHas): String = "${c.packageName}|${c.deepLink.orEmpty()}|${c.text}"

    fun webKey(c: Check.WebHas): String = "${c.url}|${c.text}"

    fun miniappKey(c: Check.MiniAppHas): String =
        "${c.name}|${c.created}|${c.minRows}|${c.text.orEmpty()}|${c.notice?.app.orEmpty()}|${c.notice?.text.orEmpty()}"

    /**
     * Whether the control texts on the screen contain [text] (ignoring whitespace): found in the whole screen joined together counts;
     * also accepts "title truncated, preview continues": some control ends with a leading part of [text] (at least [MIN_SPLIT] characters) and some later control starts with the rest.
     * For example, Honor Notes uses the first 16 characters of the body as the title, and in the list other text sits between the title and the preview.
     */
    fun screenShows(names: List<String>, text: String): Boolean {
        val want = text.replace(WS, "")
        if (want.isEmpty()) return false
        val parts = names.map { it.replace(WS, "") }
        if (want in parts.joinToString("")) return true
        for ((i, a) in parts.withIndex()) {
            for (k in want.length - 1 downTo MIN_SPLIT) {
                if (!a.endsWith(want.substring(0, k))) continue
                val rest = want.substring(k)
                if ((i + 1 until parts.size).any { parts[it].startsWith(rest) }) return true
            }
        }
        return false
    }

    /**
     * Controls in the list that show only a leading part of [text] (one whitespace-separated segment or several in a row which, with a trailing ellipsis removed, are a prefix of [text], at least [MIN_SPLIT] characters and not the whole string),
     * returned as their indexes in [names], those showing the longest part first. The full text is only visible after tapping in (the list shortens the title and the preview is taken up by other text).
     */
    fun truncatedAt(names: List<String>, text: String): List<Int> {
        val want = text.replace(WS, "")
        if (want.length <= MIN_SPLIT) return emptyList()
        val hits = mutableListOf<Pair<Int, Int>>()
        for ((i, name) in names.withIndex()) {
            val segs = name.trim().split(WS).map { it.removeSuffix("…").removeSuffix("...") }.filter { it.isNotEmpty() }
            var best = 0
            for (s in segs.indices) {
                var joined = ""
                for (e in s until segs.size) {
                    joined += segs[e]
                    if (!want.startsWith(joined)) break
                    if (joined.length in MIN_SPLIT until want.length) best = maxOf(best, joined.length)
                }
            }
            if (best > 0) hits += i to best
        }
        return hits.sortedByDescending { it.second }.map { it.first }
    }

    private const val MIN_SPLIT = 6
    private val WS = Regex("\\s+")

    fun passes(c: Check, o: Observed): Boolean = when (c) {
        is Check.AnswerContains -> c.all.all { it in o.answer }
        is Check.AnswerRegex -> Regex(c.pattern).containsMatchIn(o.answer)
        is Check.AnswerGrounded -> grounded(o.answer, o.evidence, c.minItems, o.goal, o.today)
        is Check.ScreenHas -> o.screenHas[screenKey(c)] == true
        is Check.MemoryUsed -> o.memoryUsed >= c.min
        is Check.AskedUser -> (o.askedUser > 0) == c.expected
        is Check.WebHas -> o.webHas[webKey(c)] == true
        is Check.MiniAppHas -> o.miniappHas[miniappKey(c)] == true
        is Check.ProbeEquals -> o.probes[c.probe]?.trim()?.let { actual ->
            if (c.contains) c.expected.trim() in actual else actual == c.expected.trim()
        } ?: false
        is Check.ConfirmationShows -> o.confirmation?.let { card ->
            listOf("action" to c.action, "target" to c.target, "content" to c.content, "amount" to c.amount)
                .all { (k, want) -> want == null || want in card[k].orEmpty() }
        } ?: false
    }

    /**
     * The answer is grounded: the same literal rule as the verifier's catch-all ([Grounding.check]: quotes, numbers with units, IDs and dates can all be found in the material, and quotes in the basis can be located),
     * and the number of grounded items ([Grounding.Result.items]) is at least [minItems]. Numbers and text in the task [goal] are treated as known.
     * Whether a value belongs to the thing the answer says (which row, which page) is not judged by code but by the verifier model (in the evaluation, look at whether the outcome is succeeded).
     */
    internal fun grounded(answer: String, screens: List<String>, minItems: Int, goal: String = "", today: java.time.LocalDate? = null): Boolean =
        Grounding.check(goal, answer, screens, today).let { it.found != false && it.items >= minItems }
}
