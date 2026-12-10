// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.run.record

import com.wangzan101.mika.core.learn.replay.Anchors
import com.wangzan101.mika.core.learn.replay.Selector
import com.wangzan101.mika.core.model.takeWhole
import com.wangzan101.mika.core.model.usage.TaskCost
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import com.wangzan101.mika.core.screen.observation.InputHints
import com.wangzan101.mika.core.screen.observation.ObsKind
import com.wangzan101.mika.core.screen.observation.Observation
import com.wangzan101.mika.core.screen.observation.Place
import com.wangzan101.mika.core.screen.observation.Trust

/** One event in the run record; persisted as one line of events.jsonl, with the `type` field telling kinds apart. */
@Serializable
sealed interface RunEvent {
    val atMs: Long

    /** Before and after frames of one executed screen action. A missing image stays null rather than being faked with a nearby screenshot; unrelated to re-executing a route. */
    @Serializable @SerialName("task_playback")
    data class TaskPlayback(
        override val atMs: Long, val step: Int, val tool: String, val callId: String,
        val beforeId: Int?, val afterId: Int?, val mark: PlaybackMark? = null,
        val succeeded: Boolean = true, val source: String = "model",
    ) : RunEvent

    /** [origin] is who started this run (lowercase name of `RunOrigin`); not written for runs started on the phone. Both budgets are null when unlimited. */
    @Serializable @SerialName("task_started")
    data class TaskStarted(
        override val atMs: Long, val goal: String, val model: String,
        val origin: String? = null, val stepLimit: Int? = null, val tokenBudget: Long? = null,
    ) : RunEvent

    /** Digest of the system prompt and tool definitions this task sent to the model ([com.wangzan101.mika.core.prompt.PromptVersion]). */
    @Serializable @SerialName("prompt_version")
    data class PromptVersion(override val atMs: Long, val hash: String) : RunEvent

    /** Count or boundary progress; when the total is unknown [total] is null, and [boundary] is the latest confirmed position, date or item. */
    @Serializable
    data class Progress(val name: String, val done: Int? = null, val total: Int? = null, val boundary: String? = null)

    /**
     * [fallback] means no criteria could be listed and [criteria] is just the user's own words. Progress updates during execution reuse this event too:
     * [progress] is the latest confirmed count/boundary, and [complete] means all criteria are met or the count is reached, so the main loop finishes based on it.
     */
    @Serializable @SerialName("criteria")
    data class Criteria(
        override val atMs: Long,
        val criteria: List<String>,
        val ambiguities: List<String>,
        val kind: String = "",
        val fallback: Boolean = false,
        val progress: Progress? = null,
        val complete: Boolean = false,
        val confirmedIds: Set<Int>? = null,
    ) : RunEvent

    /** [tool]/[argsJson] is the one call actually executed in this turn; the arguments are redacted. */
    @Serializable @SerialName("model_reply")
    data class ModelReply(
        override val atMs: Long,
        val step: Int,
        val text: String,
        val tool: String?,
        val argsJson: String?,
        val inputTokens: Int?,
        val outputTokens: Int?,
        val cachedTokens: Int?,
        /** From sending the last request to receiving the full reply; earlier failed requests and backoff are recorded separately in [retryWaitMs]. */
        val latencyMs: Long = 0,
        /** The model actually used for this call; null = main model. */
        val model: String? = null,
        /** When the big/small model split is in effect: main / light / light_rejected (the light model's reply was not executed and the main model was asked instead); otherwise null. */
        val role: String? = null,
        /** Which model group the member that actually answered belongs to; null for a single model. */
        val group: String? = null,
        /** Time spent before retrying: the failed requests plus backoff waits. */
        val retryWaitMs: Long = 0,
        /**
         * The moment the reply arrived: the UI shows this step's note, the action to take or the answer from then on (a reply with a call is recorded only after it executes, so [atMs] is later than this).
         * Absent for redirected light-model replies and in old records.
         */
        val repliedAtMs: Long? = null,
    ) : RunEvent {
        /** This reply actually drove this step (redirected light-model replies don't count). */
        val acted: Boolean get() = role != "light_rejected"
    }

    /** [resultJson] includes the guard verdict and is recorded in full; only beyond [MAX_RESULT] characters is it shortened with a marker. */
    @Serializable @SerialName("tool_result")
    data class ToolResult(
        override val atMs: Long,
        val step: Int,
        val tool: String,
        val resultJson: String,
        val changed: Boolean?,
        val screenshotId: Int?,
        /** Tool execution time, including waiting inside the port for the UI to settle; excludes waiting for the user (confirmation, follow-up questions, takeover). */
        val durationMs: Long = 0,
        /** The part of it spent waiting for the UI to settle (only when the port can report it), plus time deliberately paused for pacing (dwell added when moving on from a web page that wasn't viewed long enough). */
        val waitMs: Long = 0,
        /** model | batch | replay | script (actions inside web_script) */
        val source: String = "model",
        /** The id of the model's call; routes use it to pair an action with its result. */
        val callId: String? = null,
        /** Breakdown of this step's time (only for calls through the execution entry point; not recorded when all 0). */
        val timing: StepTiming? = null,
    ) : RunEvent

    /** The replayed route reached step [step]/[total]; [matched] false means it was handed back to the model here. */
    @Serializable @SerialName("replay")
    data class Replay(override val atMs: Long, val routeId: String, val step: Int, val total: Int, val matched: Boolean, val detail: String) : RunEvent

    /** A batch of actions reached step [step]/[total]; when [stopped], [reason] explains why it stopped here. */
    @Serializable @SerialName("batch")
    data class Batch(override val atMs: Long, val step: Int, val total: Int, val stopped: Boolean, val reason: String?) : RunEvent

    /**
     * The target element and before/after anchors of one write action at the time (the element list is incomplete once tool results are shortened, so routes rely on this); [argsJson] is redacted.
     * [effective]: ok and the UI changed, or the input read back matches, or the launch succeeded. [callId] equals [ToolResult.callId] of the same call;
     * [protected]: the screen before the action was protected by the system against screenshots.
     */
    @Serializable @SerialName("action_target")
    data class ActionTarget(
        override val atMs: Long,
        val step: Int,
        val tool: String,
        val argsJson: String,
        val target: Selector?,
        val before: Anchors,
        val after: Anchors,
        val effective: Boolean,
        val callId: String? = null,
        val protected: Boolean = false,
        /** model | batch */
        val source: String = "model",
        /** The target and anchors of this step couldn't be obtained (a substep in a batch); a route can't miss a step, so the whole route is not recorded. */
        val incomplete: Boolean = false,
    ) : RunEvent

    /**
     * A frame was saved (for visualization: playback, screenshots in sources): image [mediaId] of step [step]; [place] is where it was at the time (package name or "网站 <domain>").
     * In old records this is screen_saved (converted to this kind when read).
     */
    @Serializable @SerialName("media")
    data class Media(override val atMs: Long, val mediaId: Int, val step: Int, val place: String?) : RunEvent

    /**
     * One observation recorded in the evidence ledger (see [com.wangzan101.mika.core.screen.observation.Observation]): the text is redacted and shortened, the same as that entry in the runtime ledger,
     * and evaluations rebuild the ledger from it verbatim. [id] is the ID in the ledger (answer sources point back by it); [kind] is the kind of observation, and [source] is the capability that produced it.
     * [inputs] and [focused] are the text in input fields at the time (used to tell input field echoes apart; null when reading page content).
     * In old records this is screen_text (which recorded only UI reads and full page text; converted to this kind when read, with [id] 0).
     */
    @Serializable @SerialName("observed")
    data class Observed(
        override val atMs: Long, val step: Int, val text: String, val id: Int = 0, val kind: String = ObsKind.Read.wire,
        val source: String? = null, val place: Place? = null, val title: String? = null,
        val inputs: List<String>? = null, val focused: String? = null, val untrusted: Boolean = false,
    ) : RunEvent {
        /** Convert back to an observation. */
        fun observation() = Observation(ObsKind.ofWire(kind) ?: ObsKind.Read, text, source, place, title,
            trust = if (untrusted) Trust.Untrusted else Trust.Trusted, inputs = inputs?.let { InputHints(it, focused) }, step = step, atMs = atMs, id = id)

        companion object {
            /** One observation recorded in the ledger. */
            fun of(o: Observation) = Observed(o.atMs, o.step, o.text, o.id, o.kind.wire, o.source, o.place, o.title,
                o.inputs?.names, o.inputs?.focused, o.trust == Trust.Untrusted)
        }
    }

    /** Progress of one actual tool call. Reads can be shown merged, actions are shown one by one; [obsIds] point to the text read in this step, and [title] is the title of the page read. */
    @Serializable @SerialName("activity")
    data class Activity(
        override val atMs: Long,
        val step: Int,
        val kind: String,
        val label: String,
        val target: String? = null,
        val effect: String? = null,
        val obsIds: List<Int> = emptyList(),
        val source: String = "model",
        val callId: String? = null,
        val title: String? = null,
        /** This call didn't succeed ([effect] is the error code, for developers only). */
        val failed: Boolean = false,
        /** The irreversibility judgment recognized this as an outward action (send, submit); after a stop, the wrap-up note of what was done counts by this how many were sent. */
        val outward: Boolean = false,
        /** The external MCP connector this call went through (its name in the config); null when MCP wasn't used. */
        val mcpConnector: String? = null,
    ) : RunEvent

    @Serializable @SerialName("state")
    data class State(override val atMs: Long, val name: String, val detail: String) : RunEvent

    @Serializable @SerialName("confirmation")
    data class Confirmation(
        override val atMs: Long,
        val action: String,
        val target: String?,
        val content: String?,
        val amount: String?,
        val decision: String?,
    ) : RunEvent

    /**
     * The approval verdict for an outward, irreversible or paid action (decided by code, not self-reported by the model). [source] is who started it (model / batch / script / replay);
     * [payment] true means this step costs money (in Ask mode only this needs the user's approval); [decision] allowed / required / mismatch / denied.
     */
    @Serializable @SerialName("approval")
    data class Approval(
        override val atMs: Long, val step: Int, val source: String, val tool: String, val action: String, val matched: String,
        val risk: String, val payment: Boolean = false, val decision: String,
    ) : RunEvent

    @Serializable @SerialName("takeover")
    data class Takeover(override val atMs: Long, val reason: String, val outcome: String?, val durationMs: Long?, val inputCount: Int?) : RunEvent

    @Serializable @SerialName("barrier")
    data class Barrier(override val atMs: Long, val kind: String) : RunEvent

    /**
     * Literal check of the final answer (the answer at step [step]): [claims] is the number of checkable facts in the answer, [unmatched] the ones that couldn't be found in the material read;
     * [outward] means this task did something outward or irreversible (so a verifier model was also asked).
     */
    @Serializable @SerialName("answer_check")
    data class AnswerCheck(override val atMs: Long, val step: Int, val claims: Int, val unmatched: List<String>, val outward: Boolean = false) : RunEvent

    /** Parts of the handed-over answer that still didn't match after being sent back once, marked as unconfirmed. */
    @Serializable @SerialName("unconfirmed")
    data class Unconfirmed(override val atMs: Long, val step: Int, val items: List<String>) : RunEvent

    /** Answer sources the code found in the evidence ledger (app or web page, which step, that step's screenshot); the "Source" in the UI uses this. */
    @Serializable @SerialName("sources")
    data class Sources(override val atMs: Long, val items: List<com.wangzan101.mika.core.safety.verify.AnswerSource>) : RunEvent

    /** [step]: which step's final answer was checked (in old records, the finish call; this event may be recorded before or after that reply); absent in old records. */
    @Serializable @SerialName("verifier")
    data class Verifier(override val atMs: Long, val verdict: String, val detailJson: String, val step: Int? = null) : RunEvent

    /** Entries actually listed in this task's memory block (recorded by code, not self-reported by the model). */
    @Serializable @SerialName("memory_used")
    data class MemoryUsed(override val atMs: Long, val ids: List<String>) : RunEvent

    /** The agent saved one with memory_save; [status] is active / pending. */
    @Serializable @SerialName("memory_saved")
    data class MemorySaved(override val atMs: Long, val id: String, val kind: String, val status: String) : RunEvent

    /** A personal skill used: [how] = viewed (the agent looked at it with skill_read); old records also have injected (the full text used to be injected at task start), which counts as used too when read. */
    @Serializable @SerialName("skill_used")
    data class SkillUsed(override val atMs: Long, val name: String, val how: String) : RunEvent

    @Serializable @SerialName("compressed")
    data class Compressed(override val atMs: Long, val foldedSteps: Int) : RunEvent

    /** [outcome]: succeeded / unverified / failed / cancelled / error; [kind] is the failure category (lowercase name of FailKind), null otherwise, absent in old records. */
    @Serializable @SerialName("task_ended")
    data class TaskEnded(override val atMs: Long, val outcome: String, val answerOrReason: String, val kind: String? = null) : RunEvent

    /**
     * Total metered model calls during this run (see [com.wangzan101.mika.core.model.usage.RunUsageTally]).
     * [calls] is the number of outer logical calls, including side calls such as intent check, checking, vision and compaction, and outer failure retries;
     * [httpCalls] is the number of inference requests actually handed to the HTTP client, which also includes compatibility resends inside adapters. Old records lack it, and it can't be inferred from [calls].
     * [unreported] / [httpUnreported] are the logical calls that reported no usage and the actual requests without a matching final usage, respectively; tokens of failed requests are not estimated.
     * Recorded once at finish, after [TaskEnded]; outcome judgment and memory extraction after the answer is handed over are not included (the Token usage page counts them all).
     */
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    @Serializable @SerialName("model_calls")
    data class ModelCalls(
        override val atMs: Long, val calls: Int, val unreported: Int, val inputTokens: Long, val outputTokens: Long, val cachedTokens: Long,
        val httpCalls: Int? = null, val httpUnreported: Int? = null,
        /** Cost estimate (see [com.wangzan101.mika.core.model.usage.RunCost]); called deepSeekCost in old records, which is still read. */
        @kotlinx.serialization.json.JsonNames("deepSeekCost") val cost: TaskCost? = null,
    ) : RunEvent

    /**
     * After the answer is handed to the user, another model is asked to judge this run's outcome against the result the user wanted (see [com.wangzan101.mika.core.agent.OutcomeJudge]):
     * [outcome] is done / partial / not_possible / unknown (not judged); [reason] says in one sentence what was missing. Recorded after [TaskEnded]; absent in old records.
     */
    @Serializable @SerialName("outcome")
    data class OutcomeJudged(override val atMs: Long, val outcome: String, val reason: String = "", val model: String? = null) : RunEvent

    companion object {
        const val MAX_FIELD = 2000

        /** Cap on tool results: far larger than one screen's element list, only to stop abnormally large output from bloating the record file and memory. */
        const val MAX_RESULT = 100_000

        val json = Json { classDiscriminator = "type"; ignoreUnknownKeys = true }

        fun encode(e: RunEvent): String = json.encodeToString(serializer(), e)

        /** One record line; events from before the rename (screen_text, screen_saved) are converted to the current form before reading. */
        fun decode(line: String): RunEvent = json.decodeFromJsonElement(serializer(), LegacyEvents.upgrade(json.parseToJsonElement(line)))

        /** The place written in the run record: an app is its package name, a site is "网站 <domain>" (the same form as past records). */
        fun placeLabel(p: Place?): String? = p?.let { if (it.kind == com.wangzan101.mika.core.screen.observation.PlaceKind.Site) "网站 ${it.name}" else it.name }

        fun clip(s: String): String = if (s.length <= MAX_FIELD) s else s.takeWhole(MAX_FIELD) + "…(已截短)"

        fun clipResult(s: String): String =
            if (s.length <= MAX_RESULT) s else s.takeWhole(MAX_RESULT) + "…(已截短,原长 ${s.length} 字)"
    }
}

/** Contents of run.json: the summary of one run, accumulated from events. */
@Serializable
data class RunSummary(
    val id: String,
    val goal: String,
    val model: String = "",
    val startedAtMs: Long,
    val endedAtMs: Long? = null,
    val outcome: String? = null,
    val answerOrReason: String? = null,
    val criteria: List<String> = emptyList(),
    val verdict: String? = null,
    /** Outcome judged after the answer was handed over ([RunEvent.OutcomeJudged.outcome]); null when never judged (failed, cancelled, old records). */
    val judged: String? = null,
    val steps: Int = 0,
    /** Step limit of this run (see [RunEvent.TaskStarted.stepLimit]); null in old records or when unlimited. */
    val stepLimit: Int? = null,
    val inputTokens: Int = 0,
    val outputTokens: Int = 0,
    val cachedTokens: Int = 0,
    /** Who started it (see [RunEvent.TaskStarted.origin]); empty when started on the phone. */
    val origin: String? = null,
) {
    /** Add one event to the summary. */
    fun with(e: RunEvent): RunSummary = when (e) {
        is RunEvent.TaskStarted -> copy(model = e.model, origin = e.origin, stepLimit = e.stepLimit)
        is RunEvent.Criteria -> copy(criteria = e.criteria)
        is RunEvent.ModelReply -> copy(
            steps = maxOf(steps, e.step),
            inputTokens = inputTokens + (e.inputTokens ?: 0),
            outputTokens = outputTokens + (e.outputTokens ?: 0),
            cachedTokens = cachedTokens + (e.cachedTokens ?: 0),
        )
        is RunEvent.Verifier -> copy(verdict = e.verdict)
        is RunEvent.TaskEnded -> copy(endedAtMs = e.atMs, outcome = e.outcome, answerOrReason = e.answerOrReason)
        is RunEvent.OutcomeJudged -> copy(judged = e.outcome)
        else -> this
    }
}

/**
 * The parts of one tool call's duration: [settleMs] waiting for the UI to settle or change; [typeMs] typing piece by piece; [paceMs] deliberate pauses for pacing
 * (the dwell before an action in an app, the spacing between outward actions, the dwell added on web pages; same as [RunEvent.ToolResult.waitMs]); [readMs] reading the UI tree;
 * [shotMs] screenshots for the model; [ocrMs] recognizing text on the screen; [gestureMs] the action itself (injecting gestures, key presses). All are included in durationMs and do not overlap
 * (screen reads while waiting for the UI count only as waiting); the rest is finding controls, checking and building the result. Substeps record their own; the outer call does not include its substeps'.
 */
@Serializable
data class StepTiming(
    val settleMs: Long = 0,
    val typeMs: Long = 0,
    val paceMs: Long = 0,
    val readMs: Long = 0,
    val shotMs: Long = 0,
    val ocrMs: Long = 0,
    val gestureMs: Long = 0,
) {
    val any: Boolean get() = settleMs > 0 || typeMs > 0 || paceMs > 0 || readMs > 0 || shotMs > 0 || ocrMs > 0 || gestureMs > 0

    /** Adds part by part (negative counts as 0); used for the summary. */
    fun plus(o: StepTiming) = StepTiming(
        settleMs + o.settleMs.coerceAtLeast(0), typeMs + o.typeMs.coerceAtLeast(0), paceMs + o.paceMs.coerceAtLeast(0),
        readMs + o.readMs.coerceAtLeast(0), shotMs + o.shotMs.coerceAtLeast(0), ocrMs + o.ocrMs.coerceAtLeast(0),
        gestureMs + o.gestureMs.coerceAtLeast(0),
    )
}
