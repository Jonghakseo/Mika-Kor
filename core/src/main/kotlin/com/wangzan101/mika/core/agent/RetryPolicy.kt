// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.net.ProxyFailure
import com.wangzan101.mika.core.model.ModelError
import com.wangzan101.mika.core.model.ModelErrors
import kotlin.random.Random

/**
 * Whether to try a model call again after a temporary failure, and how long to wait. Temporary failures: rate limiting (429), server errors (5xx), cannot connect / connection dropped / timeout,
 * the connection dropped before a streaming reply finished (at that point the reply is not yet in the history and no tool has run, so resending is safe).
 * Other errors (key, quota, model name, content refused, other 4xx, unparseable) stay the same when retried, so no retry; an over-long context is handled separately by compaction.
 * When rate limiting comes with Retry-After, wait by it (capped); otherwise use exponential backoff with jitter, at most [maxRetries] retries per call.
 * The total time spent waiting on retries within one task is capped by [taskWaitBudgetMs] (5 minutes by default, only a safety net): once used up, a further error is handed over directly with no more waiting.
 * Pure function: the jitter comes from [jitter] (0..1), replaced by a fixed value in tests.
 */
class RetryPolicy(
    val maxRetries: Int = 3,
    private val baseMs: Long = 1_000,
    private val maxBackoffMs: Long = 8_000,
    private val retryAfterCapMs: Long = 30_000,
    /** The cap on all retry waits added together within one task. */
    val taskWaitBudgetMs: Long = 5 * 60_000,
    private val jitter: () -> Double = { Random.nextDouble() },
) {
    init {
        require(maxRetries >= 0 && baseMs > 0 && maxBackoffMs >= baseMs && retryAfterCapMs >= MIN_RETRY_AFTER_MS && taskWaitBudgetMs >= 0)
    }

    /**
     * This call has been retried [retriesSoFar] times and hit [e] again, and this task has waited [waitedInTaskMs] on retries: returns the milliseconds to wait before trying again;
     * null when it should not be tried again (not a temporary failure, the count is reached, or this wait would exceed the task's wait cap).
     * [maxRetries] can be lowered temporarily for this one call (when the group has a next member, the same member is tried only once).
     */
    fun delayFor(e: Throwable, retriesSoFar: Int, waitedInTaskMs: Long = 0, maxRetries: Int = this.maxRetries): Long? {
        if (retriesSoFar >= maxRetries || !transient(e)) return null
        val wait = (e as? ModelError.RateLimited)?.retryAfterMs?.coerceIn(MIN_RETRY_AFTER_MS, retryAfterCapMs) ?: run {
            val ceiling = minOf(maxBackoffMs, baseMs shl minOf(retriesSoFar, 20))
            // Half fixed, half random: several tasks that failed at the same time won't hit again at the same moment
            ceiling / 2 + (ceiling / 2 * jitter().coerceIn(0.0, 1.0)).toLong()
        }
        return wait.takeIf { waitedInTaskMs + it <= taskWaitBudgetMs }
    }

    companion object {
        private const val MIN_RETRY_AFTER_MS = 1_000L

        /** No retry: hand over on error (when the light model errs, this step is asked of the main model instead directly). */
        val NONE = RetryPolicy(maxRetries = 0)

        /** A temporary failure; sending the same request again a little later may work. */
        fun transient(e: Throwable): Boolean = ModelErrors.transient(e)

        /** The name of this failure in the run record. */
        fun label(e: Throwable): String = when (e) {
            is ModelError.RateLimited -> "rate_limited"
            is ModelError.Network -> "network"
            is ModelError.StreamCut -> "stream_cut"
            is ModelError.BadResponse -> if (e.inStream) "stream_bad_response" else "BadResponse"
            is ModelError.Server -> "server_${e.status}"
            is ModelError.Proxy -> if (e.failure == ProxyFailure.Unreachable) "proxy_unreachable" else "proxy_auth"
            else -> e::class.simpleName.orEmpty()
        }
    }
}
