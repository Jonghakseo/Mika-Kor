// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.model.ModelError
import com.wangzan101.mika.core.net.RateLimitGovernor
import kotlinx.coroutines.delay

/**
 * Whether to retry a transient fault on the same model within one call, and how long to wait. The task main loop ([ModelCaller]) and the front desk ([RetryingChatModel]) share this one,
 * instead of each writing their own.
 *
 * - Rate limits (429) go into the process-wide cooldown ([RateLimitGovernor]), so other tasks, the front desk and subagents all wait; [beforeSend] waits it out before the next send, with no extra sleep.
 *   When more members or fallbacks follow ([hasNext]) it gets only one chance; a Retry-After over [RATE_LIMIT_FAILOVER_WAIT_BUDGET_MS] hands it over to switch right away;
 *   at the start of the next call, if this model still has that long to cool down and a later one need not wait that long, switch first too ([skipCooling]).
 * - Other transient faults (5xx, network, stream cut, bad frame in the stream, proxy unreachable) back off per [RetryPolicy.delayFor], waited out by [pause].
 * - All are bounded by [RetryPolicy.taskWaitBudgetMs]: the caller passes in how long this turn has already waited.
 */
internal class ModelRetry(
    private val policy: RetryPolicy,
    private val maxRetries: Int = policy.maxRetries,
    private val hasNext: Boolean = false,
) {
    /** How many times this call has retried on this model. */
    var retries = 0
        private set

    /** Milliseconds to wait after [e] before retrying; null for no retry (not a transient fault, or the count or waiting hit the limit). [waited] is the time already waited for retries in this turn. */
    fun waitAfter(e: ModelError, model: String, waited: Long): Long? {
        val wait = if (e is ModelError.RateLimited) {
            val wait = RateLimitGovernor.reportRateLimited(model, e.retryAfterMs)
            val withinRetryLimit = retries < maxRetries && (!hasNext || retries < RATE_LIMIT_FAILOVER_RETRIES)
            val withinWaitLimit = !hasNext || wait <= RATE_LIMIT_FAILOVER_WAIT_BUDGET_MS
            if (!withinRetryLimit || !withinWaitLimit || waited + wait > policy.taskWaitBudgetMs) return null
            wait
        } else {
            policy.delayFor(e, retries, waited, maxRetries) ?: return null
        }
        retries += 1
        return wait
    }

    /** Waits the time given by [waitAfter]: a rate-limit cooldown is waited by [beforeSend] before the next send, so this only waits other backoffs. Cancelling the coroutine ends it here. */
    suspend fun pause(e: ModelError, wait: Long) {
        if (e !is ModelError.RateLimited) delay(wait)
    }

    companion object {
        /** When more group members or fallbacks follow, give the current model only one 429 retry, to avoid using up the wait budget on a single model's cooldown. */
        private const val RATE_LIMIT_FAILOVER_RETRIES = 1
        /** When more group members or fallbacks follow, a Retry-After longer than this switches right away. */
        private const val RATE_LIMIT_FAILOVER_WAIT_BUDGET_MS = 5_000L

        /**
         * The cooldown of [model] still has more than [RATE_LIMIT_FAILOVER_WAIT_BUDGET_MS] to go, and [later], which comes after it, has one whose cooldown is no longer than that: do not wait for it yet, ask the later ones.
         * When every later cooldown is longer, do not skip, so that we don't switch to waiting for a longer one.
         */
        fun skipCooling(model: String, later: List<String>): Boolean =
            RateLimitGovernor.remainingMs(model) > RATE_LIMIT_FAILOVER_WAIT_BUDGET_MS &&
                later.any { RateLimitGovernor.remainingMs(it) <= RATE_LIMIT_FAILOVER_WAIT_BUDGET_MS }

        /** Before sending a request: if this model has hit a 429, wait for the global cooldown window to pass (returns immediately when not cooling down). */
        suspend fun beforeSend(model: String) = RateLimitGovernor.awaitClear(model)

        /** Request succeeded: clear this model's cooldown. */
        fun succeeded(model: String) = RateLimitGovernor.reportSuccess(model)
    }
}
