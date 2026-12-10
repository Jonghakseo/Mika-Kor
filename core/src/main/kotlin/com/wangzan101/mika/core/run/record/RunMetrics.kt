// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.run.record

import com.wangzan101.mika.core.model.usage.TaskCost
import kotlinx.serialization.Serializable

/**
 * The summary of one run, computed entirely from the events in the run record (a pure function, see [of]); once persisted it is not lost when events are cleaned up (see [RunMetricsStore]).
 * All times count from [RunEvent.TaskStarted]: preparation before it (loading knowledge, connecting the phone) is not counted.
 *
 * - [totalMs]: from start to [RunEvent.TaskEnded]; for an unfinished run ([ended] is false) to the last event.
 * - [firstFeedbackMs]: from start to the first time the user sees real progress of this run: the earliest model reply that was actually executed arrives ([RunEvent.ModelReply.repliedAtMs];
 *   old records use its [RunEvent.atMs]), when the UI shows its progress note, the thing to do or the answer; or the earliest activity (the first step done, when a replay does not go through the model).
 *   Light-model replies that were rerouted do not count (the user does not see them); when an answer is shown piece by piece the first piece appears earlier, but that is not recorded and does not count. Null when neither exists.
 * - [modelCalls]: the number of model reply events, i.e. the main loop's request count (including rerouted light-model replies; [lightCalls] is the light model's share);
 *   [callsWithoutUsage] are those for which the provider reported no usage. Tokens are the sum of these replies' usage ([inputTokens] includes [cachedTokens]).
 * - [allCalls] etc.: all metered outer logical calls during the run ([RunEvent.ModelCalls], including side calls and outer retries);
 *   [allHttpCalls] is the actual number of HTTP requests (also including resends inside adapters); null for old records that lack it.
 * - [modelMs]: the sum of each reply's request time (from sending the last request to receiving all of it); earlier failed requests and backoff are recorded separately in [retryWaitMs].
 * - [observeMs] / [actMs]: the execution time of top-level tool calls (called directly by the model, or replayed), split by the activity kind the execution entry point assigned: calls whose risk is read-only are reads
 *   (reading the screen, reading web pages, listing elements, screenshots, looking things up...), the rest are actions (tap, type, swipe, open an app...). In the outer call of a batch of actions or a page script,
 *   reads among the substeps count as reads and the rest as actions, without double counting; control calls with no activity (wait, ask the user, request confirmation, hand to the user, say it can't be done) count as neither.
 *   [uiWaitMs] is the time each call deliberately paused for pacing (ToolResult.waitMs; for a batch of actions it is recorded on the outer call; the name is kept from before), not counted as an action;
 *   time spent waiting for the UI to settle is in [settleMs].
 * - [settleMs] / [typeMs] / [paceMs] / [readMs] / [shotMs] / [ocrMs] / [gestureMs]: across all steps (including substeps, each recorded once), the sum of time spent waiting for the UI to settle or change,
 *   typing piece by piece, pausing for pacing, reading the UI tree, taking screenshots for the model, recognizing text on the screen, and the action itself (see [StepTiming]); all are included in the read and action times,
 *   do not overlap, and show where the time goes. 0 for old records that lack them.
 * - [otherMs]: total time minus model, read and action time; what remains is waiting for the user, retry backoff, control calls, checks and other overhead.
 * - [steps]: how many turns the main loop reached (the largest step number among replies actually executed); [observeCalls] / [actCalls] are how many reads and actions were done (including substeps).
 * - [outcome]: [RunEvent.TaskEnded.outcome], unfinished if not ended; [failKind] is the failure category; [judged] is the outcome judged separately after the answer was given.
 */
@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
@Serializable
data class RunMetrics(
    val runId: String = "",
    val goal: String = "",
    val startedAtMs: Long = 0,
    val totalMs: Long = 0,
    val ended: Boolean = false,
    val firstFeedbackMs: Long? = null,
    val modelCalls: Int = 0,
    val lightCalls: Int = 0,
    val callsWithoutUsage: Int = 0,
    val inputTokens: Long = 0,
    val outputTokens: Long = 0,
    val cachedTokens: Long = 0,
    val allCalls: Int? = null,
    val allHttpCalls: Int? = null,
    val allInputTokens: Long? = null,
    val allOutputTokens: Long? = null,
    val modelMs: Long = 0,
    val retryWaitMs: Long = 0,
    val observeMs: Long = 0,
    val actMs: Long = 0,
    val uiWaitMs: Long = 0,
    val settleMs: Long = 0,
    val typeMs: Long = 0,
    val paceMs: Long = 0,
    val readMs: Long = 0,
    val shotMs: Long = 0,
    val ocrMs: Long = 0,
    val gestureMs: Long = 0,
    val observeCalls: Int = 0,
    val actCalls: Int = 0,
    val steps: Int = 0,
    val outcome: String = UNFINISHED,
    val failKind: String? = null,
    val judged: String? = null,
    @kotlinx.serialization.json.JsonNames("deepSeekCost") val cost: TaskCost? = null,
) {
    val otherMs: Long get() = (totalMs - modelMs - observeMs - actMs).coerceAtLeast(0)

    /** Input plus output (cache hits are included in input). */
    val tokens: Long get() = inputTokens + outputTokens

    /** Got done: reported success (including unverified), and after the answer was given it was not judged as only partly done or impossible. */
    val succeeded: Boolean get() = outcome in SUCCESS && judged !in NOT_DONE

    /**
     * Accumulates in event order; [build] can be called at any time. The run record's writer thread uses it to compute while writing, so it need not reread the whole record when wrapping up.
     * Keeps only a few numbers of each tool result, not the text.
     */
    class Builder(private val runId: String = "") {
        private class Tool(val step: Int, val source: String, val callId: String?, val durationMs: Long, val waitMs: Long)

        private var goal = ""
        private var started: Long? = null
        private var last = 0L
        private var ended: RunEvent.TaskEnded? = null
        private var firstFeedback: Long? = null
        private var calls = 0
        private var light = 0
        private var noUsage = 0
        private var input = 0L
        private var output = 0L
        private var cached = 0L
        private var all: RunEvent.ModelCalls? = null
        private var modelMs = 0L
        private var retryMs = 0L
        private var steps = 0
        private var judged: String? = null
        private val tools = mutableListOf<Tool>()
        private var parts = StepTiming()
        /** (source, step, call id) → activity kind (observe / act). */
        private val kinds = HashMap<Triple<String, Int, String?>, String>()

        fun add(e: RunEvent) {
            last = maxOf(last, e.atMs)
            when (e) {
                is RunEvent.TaskStarted -> if (started == null) { started = e.atMs; goal = e.goal.take(GOAL_MAX) }
                is RunEvent.ModelReply -> {
                    calls++
                    if (e.role == ROLE_LIGHT || !e.acted) light++
                    if (e.inputTokens == null && e.outputTokens == null) noUsage++
                    input += e.inputTokens ?: 0
                    output += e.outputTokens ?: 0
                    cached += e.cachedTokens ?: 0
                    modelMs += e.latencyMs.coerceAtLeast(0)
                    retryMs += e.retryWaitMs.coerceAtLeast(0)
                    if (e.acted) {
                        steps = maxOf(steps, e.step)
                        feedback(e.repliedAtMs ?: e.atMs)
                    }
                }
                is RunEvent.ToolResult -> {
                    tools += Tool(e.step, e.source, e.callId, e.durationMs.coerceAtLeast(0), e.waitMs.coerceAtLeast(0))
                    e.timing?.let { parts = parts.plus(it) }
                }
                is RunEvent.Activity -> {
                    kinds[Triple(e.source, e.step, e.callId)] = e.kind
                    feedback(e.atMs)
                }
                is RunEvent.TaskEnded -> if (ended == null) ended = e
                is RunEvent.ModelCalls -> all = e
                is RunEvent.OutcomeJudged -> judged = e.outcome
                else -> Unit
            }
        }

        private fun feedback(at: Long) {
            if (firstFeedback == null || at < firstFeedback!!) firstFeedback = at
        }

        /** Null when there is no start event (the record was opened but the run never started). */
        fun build(): RunMetrics? {
            val start = started ?: return null
            val end = ended
            val kindOf = { t: Tool -> kinds[Triple(t.source, t.step, t.callId)] }
            val (top, nested) = tools.partition { it.source !in NESTED }
            var observe = 0L
            var act = 0L
            for (t in top) {
                val kind = kindOf(t)
                val inner = nested.filter { it.step == t.step }
                // The outer call's duration already includes its substeps: reads among the substeps count as reads, the rest as actions
                val innerObserve = inner.filter { kindOf(it) == OBSERVE }.sumOf { it.durationMs }.coerceAtMost(t.durationMs)
                when {
                    kind == OBSERVE -> observe += t.durationMs
                    // The waitMs recorded on the outer call is time spent waiting for the UI on a condition after the substeps; it is not inside the substeps and does not count as an action either
                    inner.isNotEmpty() -> { observe += innerObserve; act += (t.durationMs - innerObserve - t.waitMs).coerceAtLeast(0) }
                    // Dwell added for pacing (waitMs) counts as waiting, not as an action
                    kind != null -> act += (t.durationMs - t.waitMs).coerceAtLeast(0)
                    else -> Unit
                }
            }
            val counted = kinds.values
            return RunMetrics(
                runId = runId,
                goal = goal,
                startedAtMs = start,
                totalMs = ((end?.atMs ?: last) - start).coerceAtLeast(0),
                ended = end != null,
                firstFeedbackMs = firstFeedback?.let { (it - start).coerceAtLeast(0) },
                modelCalls = calls,
                lightCalls = light,
                callsWithoutUsage = noUsage,
                inputTokens = input,
                outputTokens = output,
                cachedTokens = cached,
                allCalls = all?.calls,
                allHttpCalls = all?.httpCalls,
                allInputTokens = all?.inputTokens,
                allOutputTokens = all?.outputTokens,
                modelMs = modelMs,
                retryWaitMs = retryMs,
                observeMs = observe,
                actMs = act,
                uiWaitMs = top.sumOf { it.waitMs },
                settleMs = parts.settleMs,
                typeMs = parts.typeMs,
                paceMs = parts.paceMs,
                readMs = parts.readMs,
                shotMs = parts.shotMs,
                ocrMs = parts.ocrMs,
                gestureMs = parts.gestureMs,
                observeCalls = counted.count { it == OBSERVE },
                actCalls = counted.count { it == ACT },
                steps = steps,
                outcome = end?.outcome ?: UNFINISHED,
                failKind = end?.kind,
                judged = judged,
                cost = all?.cost,
            )
        }
    }

    companion object {
        const val UNFINISHED = "unfinished"
        const val GOAL_MAX = 80
        private const val OBSERVE = "observe"
        private const val ACT = "act"
        private const val ROLE_LIGHT = "light"
        /** Substeps wrapped in an outer call: one step in a batch of actions, one action in a page script. */
        private val NESTED = setOf("batch", "script")
        private val SUCCESS = setOf("succeeded", "unverified")
        private val NOT_DONE = setOf("partial", "not_possible")

        /** The summary of one run; null when there is no start event. */
        fun of(events: List<RunEvent>, runId: String = ""): RunMetrics? = Builder(runId).apply { events.forEach(::add) }.build()
    }
}

/**
 * Aggregate over many runs ([of]): success rate, median duration and median first feedback, average round trips and tokens, and where the time went (each item's sum as a share of the sum of total durations).
 * First feedback takes the median only over runs that have it; null if none do.
 */
data class RunStats(
    val runs: Int,
    val succeeded: Int,
    val medianTotalMs: Long,
    val medianFirstFeedbackMs: Long?,
    val avgModelCalls: Double,
    val avgTokens: Double,
    val totalMs: Long,
    val modelMs: Long,
    val observeMs: Long,
    val actMs: Long,
    val otherMs: Long,
) {
    val successRate: Double get() = if (runs == 0) 0.0 else succeeded.toDouble() / runs

    companion object {
        fun of(runs: List<RunMetrics>): RunStats = RunStats(
            runs = runs.size,
            succeeded = runs.count { it.succeeded },
            medianTotalMs = median(runs.map { it.totalMs }) ?: 0,
            medianFirstFeedbackMs = median(runs.mapNotNull { it.firstFeedbackMs }),
            avgModelCalls = if (runs.isEmpty()) 0.0 else runs.sumOf { it.modelCalls }.toDouble() / runs.size,
            avgTokens = if (runs.isEmpty()) 0.0 else runs.sumOf { it.tokens }.toDouble() / runs.size,
            totalMs = runs.sumOf { it.totalMs },
            modelMs = runs.sumOf { it.modelMs },
            observeMs = runs.sumOf { it.observeMs },
            actMs = runs.sumOf { it.actMs },
            otherMs = runs.sumOf { it.otherMs },
        )

        /** Median; with an even count, the mean of the middle two (rounded down). Null for an empty list. */
        fun median(xs: List<Long>): Long? {
            if (xs.isEmpty()) return null
            val s = xs.sorted()
            val m = s.size / 2
            return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) / 2
        }
    }
}
