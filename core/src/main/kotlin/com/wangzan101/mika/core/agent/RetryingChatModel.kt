// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelError
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.StreamingChatModel
import com.wangzan101.mika.core.model.ToolSpec
import kotlinx.coroutines.CancellationException

/**
 * A list of models in order (the main one first, then the fallbacks; just one also works), used by the front desk (chat and calls): they do not go through [ModelCaller],
 * and have no model groups and health records like [GroupPool]. Failures are handled like the task main loop: a temporary failure (rate limit, 5xx, network, stream drop, bad frame in the stream)
 * is first retried on the same model per [retry] (how long to wait and the rate-limit cooldown both go through [ModelRetry], shared with [ModelCaller]),
 * and after giving up, an error that allows failover moves to the next one ([FailoverPolicy.canFailover]; also when no one in the group is available). Every call starts by asking the main model;
 * when the main model is still in rate-limit cooldown, the wait exceeds the threshold for switching models, and a later model doesn't have to wait that long, the later ones are asked first ([ModelRetry.skipCooling]);
 * if none of the later ones answer, go back, wait for the skipped model's cooldown to end, and ask it.
 * [RetryPolicy.taskWaitBudgetMs] governs the total time spent waiting on retries within one call.
 *
 * When switching models, other vendors' thinking content and private tool-call fields are removed ([stripForeignPrivate]); if text has already been streamed out, clear it with onText("") before retrying or switching models.
 */
class RetryingChatModel(
    private val models: List<ChatModel>,
    private val retry: RetryPolicy = RetryPolicy(),
) : StreamingChatModel {
    init {
        require(models.isNotEmpty()) { "RetryingChatModel requires at least one model" }
    }

    override val capabilities: Capabilities
        get() = models.first().capabilities

    override val name: String
        get() = models.first().name

    override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply =
        attempt(system, messages, tools, onText = null)

    override suspend fun completeStreaming(
        system: String,
        messages: List<Message>,
        tools: List<ToolSpec>,
        onText: (String) -> Unit,
    ): ModelReply = attempt(system, messages, tools, onText)

    private suspend fun attempt(system: String, messages: List<Message>, tools: List<ToolSpec>, onText: ((String) -> Unit)?): ModelReply {
        var waited = 0L
        // Retry on the index-th model per [ModelRetry]; on giving up, throw its last error
        suspend fun ask(index: Int): ModelReply {
            val model = models[index]
            // The main model sees the context as is; a fallback can't read another vendor's private fields, and sending them as is often gets rejected outright
            val view = if (index == 0) messages else stripForeignPrivate(messages)
            val again = ModelRetry(retry, hasNext = index < models.lastIndex)
            while (true) {
                try {
                    ModelRetry.beforeSend(model.name)
                    return send(model, system, view, tools, onText).also { ModelRetry.succeeded(model.name) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onText?.invoke("")
                    val wait = (e as? ModelError)?.let { again.waitAfter(it, model.name, waited) } ?: throw e
                    waited += wait
                    again.pause(e as ModelError, wait)
                }
            }
        }
        var last: Throwable? = null
        val skipped = ArrayList<Int>()
        for (index in models.indices) {
            // This model is still in rate-limit cooldown, the wait exceeds the threshold for switching models, and a later one doesn't have to wait that long: ask the later ones first
            if (ModelRetry.skipCooling(models[index].name, models.drop(index + 1).map { it.name })) {
                skipped += index
                continue
            }
            try {
                return ask(index)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                last = e
                if (index == models.lastIndex || !canFailover(e)) break
            }
        }
        // None of the later ones answered: go back, wait for the skipped models' cooldown to end and ask them, so that every model is asked just as without skipping
        for (index in skipped) {
            try {
                return ask(index)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                last = e
                if (!canFailover(e)) break
            }
        }
        throw last ?: IllegalStateException("RetryingChatModel has no models")
    }

    private suspend fun send(model: ChatModel, system: String, view: List<Message>, tools: List<ToolSpec>, onText: ((String) -> Unit)?): ModelReply =
        if (onText != null && model is StreamingChatModel) {
            model.completeStreaming(system, view, tools, onText)
        } else {
            model.complete(system, view, tools).also { r ->
                if (onText != null) {
                    r.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
                        .takeIf { it.isNotEmpty() }?.let(onText)
                }
            }
        }

    private fun canFailover(e: Throwable): Boolean =
        FailoverPolicy.canFailover(e) ||
            e is ModelError.GroupExhausted ||
            e is ModelError.GroupUnavailable
}
