// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.model.TokenEstimate
import com.wangzan101.mika.core.run.trace.RunTrace
import com.wangzan101.mika.core.action.ConfirmDecision
import com.wangzan101.mika.core.model.Author
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelError
import com.wangzan101.mika.core.model.ModelNeed
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import com.wangzan101.mika.core.model.SingleToolCall
import com.wangzan101.mika.core.model.StreamingChatModel
import com.wangzan101.mika.core.model.ToolSpec
import com.wangzan101.mika.core.model.Usage
import com.wangzan101.mika.core.run.record.Redactor
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.tool.ToolDispatcher
import com.wangzan101.mika.core.tool.parseArgs
import kotlinx.coroutines.CancellationException
import com.wangzan101.mika.core.model.usage.ConversationMeter
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * One model call: history is append-only, compacted once only when the estimate crosses the trigger point ([ContextCompressor], the full history is untouched), transient main model faults are retried per [retry], and a context overflow is compacted harder and resent once;
 * with lightSteps on, work is split between the large and small model per [router] (light model errors are not retried; this step asks the main model directly instead). [reset] at the start of each task.
 *
 * Both the main and light model can be model groups ([ModelPool]): a call picks one by member capabilities and strategy, and on failure switches to the next per [FailoverPolicy];
 * each member has its own compaction state and usage anchor, and on switching members [viewFor] removes other models' private data.
 */
internal class ModelCaller(
    private val model: ChatModel,
    private val tools: ToolDispatcher,
    private val router: ModelRouter?,
    private val flags: SpeedFlags,
    private val retry: RetryPolicy,
    private val emit: (RunEvent) -> Unit,
    private val now: () -> Long,
    private val autonomous: Boolean = false,
    private val trace: RunTrace? = null,
    /** Fallbacks for the main model (project 3): when the main model fails a step and [Failover] says switch, they take over in order; none by default, behaving as before. */
    private val fallbacks: List<ChatModel> = emptyList(),
    /** Provider IDs parallel to the main model chain, used to decide whether a daily budget applies to a fallback. */
    private val chainProviderIds: List<String?> = emptyList(),
) {
    /** One compaction state per model: each has its own context and its own sent history, so a compaction for the light model does not disturb the main model's request prefix. */
    private val compressors = java.util.IdentityHashMap<ChatModel, ContextCompressor>()
    private fun compressorFor(m: ChatModel) =
        compressors.getOrPut(m) { ContextCompressor(tools.index,
            diffScreens = tools.inlineScreen, triggerOverride = m.capabilities.compactionTriggerTokens,
            foldEvery = m.capabilities.compactionEveryRounds, maxOutput = m.capabilities.maxOutputTokens) }
    private val compactions = java.util.IdentityHashMap<ChatModel, CompactionState>()
    /** Time already spent waiting for retries in this task (counted against [RetryPolicy.taskWaitBudgetMs]). */
    private var taskRetryWaitMs = 0L

    /** Main model chain: [model] plus the fallbacks. Once switched, the rest of this task uses it (same reasoning as disabling the light model); [reset] goes back to the main model. */
    private val chain: List<ChatModel> = listOf(model) + fallbacks
    private var chainIndex = 0

    /** The main model's original error in this task, and the first error of each model on the chain (for the wording when the whole chain fails, MK-1 batch 2); cleared by [reset]. */
    private var headError: ModelError? = null
    private val trialLog = ArrayList<Pair<Int, ModelError>>()
    /** Chain indexes skipped first in this task because of rate-limit cooldown and not yet returned to ([ModelRetry.skipCooling]); cleared by [reset]. */
    private val skippedCooling = ArrayList<Int>()

    /** The model actually used by the latest main model call: the fallback once switched to it; [routed] accounts by it. */
    var lastMainUsed: ChatModel = model
        private set

    /** This task's system prompt: assembled at the start from the same tool list sent to the model ([SystemPrompt.assemble]), unchanged within the task. */
    var systemPrompt: String = ""

    /** Plugin prompt hook: the assembled system prompt passes through it before going to the model; sent as is when null. */
    var promptTransform: (suspend (String) -> String)? = null

    /** Time the latest call spent before the request that succeeded (failed requests, backoff, switching members); counted from the first request actually sent. */
    var lastRetryWaitMs = 0L
        private set

    /** Which model gave each reply already in the history (by message identity); used on switching models to remove other models' private data. Unrecorded ones (in the history before the task started) are treated as given by the main model. */
    private val producers = java.util.IdentityHashMap<Message, ChatModel>()

    /** Replies carrying real usage (by message identity) and the model that gave them are the anchors for measuring request size ([UsageMeter]); cleared after compaction rewrites the prefix. */
    private val anchors = java.util.IdentityHashMap<Message, Pair<ChatModel, UsageMeter.Anchor>>()
    /** Fixed overhead estimate of each model's latest request; recorded into the anchor together with usage when the reply enters the history. */
    private val lastOverhead = java.util.IdentityHashMap<ChatModel, Int>()

    fun reset(prompt: String) {
        systemPrompt = prompt
        compactions.clear()
        taskRetryWaitMs = 0
        chainIndex = 0
        headError = null
        trialLog.clear()
        skippedCooling.clear()
        lastMainUsed = model
        compressors.values.forEach { it.forget() }
        producers.clear()
        anchors.clear()
        lastOverhead.clear()
    }

    /** A reply entered the history: record which model gave it; one with real usage is recorded as an anchor for the context size. */
    fun noteReply(m: Message, used: ChatModel, usage: Usage?) {
        if (m.role == Role.Assistant) producers[m] = used
        val overhead = lastOverhead[used]
        if (usage != null && overhead != null) anchors[m] = used to UsageMeter.Anchor(usage, overhead)
    }

    /** How large the whole request to [using] is: the latest reply it gave with real usage is the anchor; without one, fully estimated (see [UsageMeter]). */
    private fun requestTokens(messages: List<Message>, using: ChatModel, overhead: Int, scale: Double): Int =
        UsageMeter.of(messages, overhead, scale) { m -> anchors[m]?.takeIf { it.first === using }?.second }

    /** Whether the split is in effect in this task: the switch is on, the light model can take phone steps, and it was not disabled by an unrecoverable error. */
    private val routing: Boolean get() = flags.lightSteps && router?.active == true

    /** With the split on, record each call's model and role in the run record (also after it is disabled, for comparison). */
    val recordRoles: Boolean get() = flags.lightSteps && router != null

    fun roleOf(m: ChatModel) = if (router?.isLight(m) == true) ROLE_LIGHT else ROLE_MAIN

    /** Which model group the member used by this call belongs to; null for a single model. When a subtask has no router, falls back to the main pool. */
    fun groupOf(m: ChatModel): String? {
        router?.groupOf(m)?.let { return it }
        val mainPool = model.asPool()
        return if (mainPool === m || mainPool.owns(m)) mainPool.groupName else null
    }

    /**
     * Picks the model per [router]. When the light model errors, calls no tool (a reply without a call is the final answer, which only the main model gives), or wants to give up, confirm, take over, ask the user, or do something irreversible,
     * its reply is not executed (usage recorded as [ROLE_LIGHT_REJECTED]) and this step asks the main model instead; before that, [restarted] reports the new time of asking.
     * Returns the reply and the model actually used.
     */
    suspend fun routed(
        history: List<Message>, specs: List<ToolSpec>, track: StepTrack, step: Int, restarted: (Long) -> Unit,
        onText: ((String) -> Unit)? = null,
    ): Pair<ModelReply, ChatModel> {
        val r = router?.takeIf { routing } ?: return askRouted(history, specs, step, onText = onText)
        val picked = r.pick(track.context(step, history.any { m -> m.parts.any { it is Part.Image } }).copy(userSpoke = userSpokeSinceReply(history)))
        if (!r.isLight(picked)) return askRouted(history, specs, step, onText = onText)
        // The light model's context may be smaller: its overflow reports and how much its compaction folds do not affect the main model (compaction state is kept per model)
        val asked = now()
        val light = try {
            complete(history, specs, picked.asPool(), RetryPolicy.NONE, step, onText)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ModelError.TaskBudgetExceeded) {
            // The whole run shares one budget; after the light model fails, the main model cannot be asked instead.
            throw e
        } catch (e: Exception) {
            // Key, quota, model name or the request itself is wrong, so retrying is useless: the remaining steps of this task use the main model
            if (e is ModelError.Auth || e is ModelError.IllegalHeader || e is ModelError.QuotaExceeded || e is ModelError.DailyBudgetExceeded || e is ModelError.ModelNotFound ||
                e is ModelError.ModelNotAvailable || e is ModelError.ToolsUnsupported ||
                e is ModelError.ChatGptLimitReached || e is ModelError.ChatGptNotEligible || e is ModelError.SignInExpired || e is ModelError.AccountPlanNotAllowed ||
                e is ModelError.GroupUnavailable || e is ModelError.GroupExhausted ||
                (e is ModelError.Server && e.status in 400..499)) r.disable()
            null
        }
        val first = light?.first?.parts?.firstActionCall()
        if (light != null && first != null && !needsMain(first)) return light
        r.noteTrouble()
        val reply = light?.first
        val used = light?.second
        val text = reply?.parts?.filterIsInstance<Part.Text>()?.joinToString("") { it.text }?.trim().orEmpty()
        emit(RunEvent.ModelReply(
            now(), step, RunEvent.clip(Redactor.text(text)), first?.name, first?.let { Redactor.args(tools.verb(it.name), it.argsJson, secretField = true) },
            reply?.usage?.inputTokens, reply?.usage?.outputTokens, reply?.usage?.cachedInputTokens, now() - asked,
            used?.name ?: picked.name, ROLE_LIGHT_REJECTED, group = r.groupOf(picked),
        ))
        emit(RunEvent.State(now(), "light_to_main", first?.name ?: if (light == null) "light_error" else "no_tool"))
        onText?.invoke("")
        restarted(now())
        return askRouted(history, specs, step, onText = onText)
    }

    /** There are the user's own words after the last model reply (a steer, see [Author.User]); the opening message comes before the first reply and does not count. */
    private fun userSpokeSinceReply(history: List<Message>): Boolean {
        val last = history.indexOfLast { it.role == Role.Assistant }
        return last >= 0 && (last + 1 until history.size).any { history[it].author == Author.User }
    }

    private fun needsMain(call: Part.ToolCall): Boolean =
        ModelRouter.mainOnly(call.name, tools.verb(call.name)) ||
            (!autonomous && ConfirmDecision.mayBeIrreversible(tools, call.name, parseArgs(call.argsJson)))

    /**
     * Asks [using] (the main model by default): what is sent is a compacted copy of the history meant for it ([viewFor]).
     * Asking the main model goes through the main model chain: when [complete] gives up (retries exhausted or not retryable) and [Failover] says switch, ask the next on the chain;
     * when the chain is used up, or [Failover] says no switch, rethrow as is, with the same failure wording as without fallbacks. Asking other models is still a single call.
     * When a model on the chain is still in rate-limit cooldown, skip it and ask the later ones first, by the rule shared with the front desk's [RetryingChatModel], [ModelRetry.skipCooling].
     */
    suspend fun ask(history: List<Message>, specs: List<ToolSpec>, step: Int, using: ChatModel = model, onText: ((String) -> Unit)? = null): ModelReply =
        askRouted(history, specs, step, using, onText).first

    /** Same as [ask], returning the model that actually answered (any member of a group). Asking the main model likewise goes through the main model chain. */
    suspend fun askRouted(
        history: List<Message>, specs: List<ToolSpec>, step: Int, using: ChatModel = model, onText: ((String) -> Unit)? = null,
    ): Pair<ModelReply, ChatModel> {
        if (using !== model) return complete(viewFor(history, using), specs, using.asPool(), retry, step, onText)
        // Wording when the whole chain fails (MK-1 batch 2): based on the main model's original error, with what each fallback got wrong attached (see [terminalError]);
        // if only one model was tried, hand it over as is, same as without fallbacks. Each step first records the error into [trialLog]: after switching,
        // later steps start directly with the fallback and the main model's error is not at hand; only this record lets the whole chain's wording be put back together.
        while (true) {
            val current = chain[chainIndex]
            // Same rule as the front desk ([ModelRetry.skipCooling]): it is still in rate-limit cooldown, the wait exceeds the threshold for switching models,
            // and among the later ones not yet asked there is one that need not wait that long, so ask the later ones first; return to it only if none of them answered
            val untried = (chainIndex + 1 until chain.size).filter { i -> trialLog.none { it.first == i } }
            if (ModelRetry.skipCooling(current.name, untried.map { chain[it].name })) {
                skippedCooling += chainIndex
                emit(RunEvent.State(now(), "model_switch", "${current.name} -> ${chain[untried.first()].name} cooling"))
                chainIndex = untried.first()
                continue
            }
            try {
                val result = complete(
                    viewFor(history, current), specs, current.asPool(), retry, step, onText,
                    hasFallback = chainIndex + 1 < chain.size,
                )
                lastMainUsed = result.second
                return result
            } catch (e: ModelError) {
                if (trialLog.none { it.first == chainIndex }) trialLog += chainIndex to e
                if (chainIndex == 0 && headError == null) headError = e
                val next = Failover.nextIndex(e, chainIndex, chainProviderIds, chain.size)
                    // End of the chain: go back to the ones skipped for cooldown, switching to one only if this error allows switching to it
                    ?: skippedCooling.firstOrNull { Failover.nextIndex(e, it - 1, chainProviderIds, it + 1) == it }
                        ?.also { skippedCooling.remove(it) }
                    ?: throw terminalError(e)
                onText?.invoke("")
                emit(RunEvent.State(now(), "model_switch", "${current.name} -> ${chain[next].name} ${RetryPolicy.label(e)}"))
                chainIndex = next
            }
        }
    }

    /** No more switching on the chain; decide which error to hand over: budget errors as is; as is if only one model was tried; wrapped in [ModelError.ChainFailed] if the whole chain was tried. */
    private fun terminalError(e: ModelError): ModelError {
        // When the current error is a budget error, it wins; otherwise an earlier budget error on the chain takes precedence over wrapping (review T-1112-74a8f2 D1): budget errors are not wrapped in ChainFailed, handed over as is
        if (e is ModelError.TaskBudgetExceeded || e is ModelError.DailyBudgetExceeded) return e
        trialLog.map { it.second }.firstOrNull {
            it is ModelError.TaskBudgetExceeded || it is ModelError.DailyBudgetExceeded
        }?.let { return it }
        return if (trialLog.size < 2) e
        else ModelError.ChainFailed(headError ?: e, trialLog.map { (index, err) -> chain[index].name to err })
    }

    /**
     * History sent to [to]: replies not given by [to] have their thinking content and the private data on calls removed (these can only be sent back as is to the model that produced them).
     * Replies with no recorded source are treated as given by the main model: kept when sending to the main model (or a group containing it), stripped when sending to the light model or a fallback. Only whether the fields exist matters, regardless of provider.
     */
    private fun viewFor(history: List<Message>, to: ChatModel): List<Message> {
        if (producers.isEmpty() && to === model) return history
        return history.map { m ->
            val from = producers[m]
            val foreign = m.role == Role.Assistant && (from?.let { !belongsTo(to, it) } ?: !belongsTo(to, model))
            if (!foreign || m.parts.none { it is Part.Thinking || (it is Part.ToolCall && it.opaque != null) }) m
            else m.copy(parts = m.parts.mapNotNull { p ->
                when {
                    p is Part.Thinking -> null
                    p is Part.ToolCall && p.opaque != null -> p.copy(opaque = null)
                    else -> p
                }
            })
        }
    }

    /** Whether [from] is a member of the [to] pool; for a single model, by object identity. */
    private fun belongsTo(to: ChatModel, from: ChatModel): Boolean =
        (to as? ModelPool)?.owns(from) ?: (to === from)

    /** When a request was first actually sent in one call; kept after switching members, waiting time counts from it. */
    private class AttemptClock { var firstAttemptAt: Long? = null }

    /**
     * One call: order the members by strategy and try them one by one; on success return the reply and the model actually used.
     * When a group has several candidates, the same member is retried at most once, leaving the chance to the next; a single model keeps the original retry count.
     * When a rate limit means a long wait ([ModelRetry]) and more members follow, don't wait, switch right away; the last member looks at [hasFallback] (whether the main model chain still has a fallback, given by [askRouted]).
     */
    private suspend fun complete(
        history: List<Message>, specs: List<ToolSpec>, pool: ModelPool, policy: RetryPolicy, step: Int,
        onText: ((String) -> Unit)? = null, hasFallback: Boolean = false,
    ): Pair<ModelReply, ChatModel> {
        lastRetryWaitMs = 0
        // A single-model pool ignores the selection criteria: no need to estimate the whole history for it (this step is expensive in long conversations)
        val candidates = if (pool is SingleMemberPool) pool.members else pool.ordered(needOf(history, specs))
        if (candidates.isEmpty()) throw ModelError.GroupUnavailable(pool.groupName ?: "", "没有可用成员")
        val clock = AttemptClock()
        var last: Throwable? = null
        for ((index, member) in candidates.withIndex()) {
            val using = member.model
            val memberBegan = now()
            try {
                val reply = attemptMember(
                    viewFor(history, using), specs, using, policy, step, onText, clock,
                    maxRetries = if (candidates.size > 1) minOf(policy.maxRetries, 1) else policy.maxRetries,
                    hasNext = index < candidates.lastIndex || hasFallback,
                )
                pool.noteResult(member, now() - memberBegan, null)
                return reply to using
            } catch (e: CancellationException) {
                throw e
            } catch (e: ModelError) {
                last = e
                pool.noteResult(member, now() - memberBegan, e)
                if (!FailoverPolicy.canFailover(e) || index == candidates.lastIndex) throw e
                onText?.invoke("")
                val next = candidates.getOrNull(index + 1)
                emit(RunEvent.State(
                    now(), "model_route",
                    "${pool.groupName ?: "group"} ${member.label} -> ${next?.label ?: "-"} ${RetryPolicy.label(e)}",
                ))
            } catch (e: Exception) {
                last = e
                pool.noteResult(member, now() - memberBegan, e)
                if (index == candidates.lastIndex) throw e
                onText?.invoke("")
            }
        }
        throw last ?: ModelError.GroupUnavailable(pool.groupName ?: "")
    }

    /** One full attempt on [using]: compact, send the request, retry the same member, compact again on overflow. [hasNext]: after it gives up there is still a next member in the group or a fallback on the chain to switch to. */
    private suspend fun attemptMember(
        history: List<Message>, specs: List<ToolSpec>, using: ChatModel, policy: RetryPolicy, step: Int,
        onText: ((String) -> Unit)?, clock: AttemptClock, maxRetries: Int, hasNext: Boolean,
    ): ModelReply {
        val retrier = ModelRetry(policy, maxRetries, hasNext)
        val overhead = TokenEstimate.of(systemPrompt) + specs.sumOf { TokenEstimate.of(it.name + it.description + it.parametersJsonSchema) }
        val contextTokens = using.capabilities.contextTokens
        val compressor = compressorFor(using)
        var compaction = compactions[using] ?: CompactionState()
        var overflowRetried = false
        var overflowRewrote = false
        while (true) {
            val current = ContextRecovery.ensure(history, compressor.current(history, contextTokens))
            val currentTokens = requestTokens(current, using, overhead, compressor.scale)
            val raw = compressor.compress(history, contextTokens, currentTokens, compaction.aggressive, overhead, using.capabilities.maxImages)
            if (raw.rewritten) anchors.clear()
            val restored = ContextRecovery.ensure(history, raw.messages)
            val sent = if (restored === raw.messages) raw else raw.copy(messages = restored, estimate = TokenEstimate.of(restored))
            val (next, report) = CompactionPolicy.sent(compaction, sent.foldedSteps)
            if (report) emit(RunEvent.Compressed(now(), sent.foldedSteps))
            compaction = next
            compactions[using] = compaction
            try {
                // When a diff's base was cut or folded, the next write action has to send a full screen
                if (tools.inlineScreen) tools.setVisibleObservations(visibleReads(sent.messages))
                // After hitting a 429, wait for the global cooldown window to pass before sending (returns immediately when not cooling, zero cost)
                ModelRetry.beforeSend(using.name)
                // Counted from the first request sent: failed requests, backoff and switching members all count as retry waiting; preparation before the first send does not
                val sentAt = now()
                lastRetryWaitMs = clock.firstAttemptAt?.let { sentAt - it } ?: 0L
                if (clock.firstAttemptAt == null) clock.firstAttemptAt = sentAt
                // The main loop executes only the first tool call per turn (the rest get parallel_tool_call_skipped): ask the adapter to turn off parallel calls on protocols that support it
                suspend fun invokeModel(): ModelReply = withContext(SingleToolCall()) {
                    val prompt = promptTransform?.invoke(systemPrompt) ?: systemPrompt
                    if (onText == null) using.complete(prompt, sent.messages, specs)
                    else if (using is StreamingChatModel) using.completeStreaming(prompt, sent.messages, specs, onText)
                    else using.complete(prompt, sent.messages, specs).also { result ->
                        result.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
                            .takeIf(String::isNotEmpty)?.let(onText)
                    }
                }
                suspend fun send(): ModelReply =
                    if (currentCoroutineContext()[ConversationMeter] != null && roleOf(using) == ROLE_MAIN)
                        withContext(ConversationMeter.MainRequest(step)) { invokeModel() }
                    else invokeModel()
                val reply = if (trace == null) send() else {
                    val change = when {
                        overflowRewrote -> "overflow_compaction folded=" + raw.foldedSteps
                        raw.rewritten && current != sent.messages -> "history_rewritten folded=" + raw.foldedSteps
                        else -> null
                    }
                    overflowRewrote = false
                    trace.modelCall(step, using, tools::verb, change, sent.messages) { send() }
                }
                return reply.also { r ->
                    ModelRetry.succeeded(using.name)
                    lastOverhead[using] = overhead
                    r.usage?.let { compressor.calibrate(sent.estimate + overhead, it.inputTokens) }
                }
            } catch (e: ModelError.ContextTooLong) {
                onText?.invoke("")
                val (after, again) = CompactionPolicy.overflow(compaction, overflowRetried) {
                    compressor.overflow(history, contextTokens, overhead)
                }
                compaction = after
                compactions[using] = compaction
                overflowRetried = true
                if (again) { anchors.clear(); overflowRewrote = true }
                if (!again) throw e
            } catch (e: ModelError) {
                onText?.invoke("")
                // Rate limits go into the global cooldown, the rest back off; rules shared with the front desk via [ModelRetry]
                val wait = retrier.waitAfter(e, using.name, taskRetryWaitMs) ?: throw e
                taskRetryWaitMs += wait
                emit(RunEvent.State(now(), "model_retry", "${roleOf(using)} ${RetryPolicy.label(e)} #${retrier.retries} ${wait}ms"))
                // Cancelling the task while waiting ends it here
                retrier.pause(e, wait)
            }
        }
    }

    /** What this request needs from a member: whether tools are needed, whether there are images, the estimated size. */
    private fun needOf(history: List<Message>, specs: List<ToolSpec>): ModelNeed {
        val images = history.sumOf { m -> m.parts.count { it is Part.Image } }
        val overhead = TokenEstimate.of(systemPrompt) + specs.sumOf { TokenEstimate.of(it.name + it.description + it.parametersJsonSchema) }
        return ModelNeed(
            toolCalls = specs.isNotEmpty(), vision = images > 0, images = images,
            estimatedTokens = TokenEstimate.of(history) + overhead,
        )
    }

    companion object {
        /** Values of [RunEvent.ModelReply.role]; null when the split is not in effect. */
        const val ROLE_MAIN = "main"
        const val ROLE_LIGHT = "light"
        /** The light model's reply was not executed and this step asked the main model instead; still one model call, usage recorded as usual. */
        const val ROLE_LIGHT_REJECTED = "light_rejected"
    }
}

/** Reads still fully visible in the sent history (by ID): read results with an element list and action results with a screen object. */
internal fun visibleReads(messages: List<Message>): Set<String> {
    val out = HashSet<String>()
    for (m in messages) for (p in m.parts) {
        if (p !is Part.ToolResult) continue
        val obj = try { Json.parseToJsonElement(p.content) as? JsonObject } catch (e: SerializationException) { null } ?: continue
        val shown = (obj["screen"] as? JsonObject) ?: obj.takeIf(ScreenElementTable::hasRows) ?: continue
        (shown["snapshotId"] as? JsonPrimitive)?.contentOrNull?.let(out::add)
    }
    return out
}
