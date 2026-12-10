// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.net

import kotlinx.coroutines.delay
import java.util.concurrent.ConcurrentHashMap

/**
 * Process-wide shared "rate-limit degradation": zero cost normally; only after hitting HTTP 429 do later requests wait out a cooldown window, and full speed is restored on success.
 * It upgrades "back off per request, give up after a few tries" to "wait out the rate-limit window together across tasks and subagents".
 *
 * Each key stores an absolute deadline on the monotonic clock. When a task is cancelled the deadline still expires on its own, so later tasks don't inherit a cooldown duration that has already passed.
 * Several tasks each wait for the same deadline, which approximates a shared cooldown and keeps concurrent tasks from overwhelming the provider all at once.
 *
 * [providerKey] approximates with the model name for now: different models of the same provider get separate cooldowns (on the conservative side). Isolating precisely by provider
 * would require passing the provider identity all the way in; the first version doesn't do that.
 */
internal object RateLimitGovernor {
    private class State {
        @Volatile var cooldownUntilMs = 0L
        @Volatile var consecutive429 = 0
    }

    private val states = ConcurrentHashMap<String, State>()
    private val systemMonotonicMs: () -> Long = { System.nanoTime() / 1_000_000L }
    @Volatile private var nowMs: () -> Long = systemMonotonicMs

    /** Called before sending a request: waits only until the current absolute deadline and clears it once expired; returns immediately when not in cooldown (zero cost). */
    suspend fun awaitClear(providerKey: String) {
        val s = states[providerKey] ?: return
        while (true) {
            val until = s.cooldownUntilMs
            val wait = until - nowMs()
            if (wait <= 0) {
                s.cooldownUntilMs = 0
                return
            }
            delay(wait)
            // A normal delay waits until the deadline. Clear only when no concurrent caller extended the cooldown, to avoid overwriting a later deadline another coroutine just wrote.
            if (s.cooldownUntilMs == until) {
                s.cooldownUntilMs = 0
                return
            }
        }
    }

    /** How many milliseconds of cooldown remain for this key; 0 when not in cooldown. */
    fun remainingMs(providerKey: String): Long =
        states[providerKey]?.let { (it.cooldownUntilMs - nowMs()).coerceAtLeast(0) } ?: 0L

    /** Hit 429: record the absolute cooldown deadline and return this wait (ms). With Retry-After, follow it (capped at [RETRY_AFTER_CAP], and the backoff chain resets); without it, back off exponentially by consecutive 429s. */
    fun reportRateLimited(providerKey: String, retryAfterMs: Long?): Long {
        val s = states.computeIfAbsent(providerKey) { State() }
        val wait = if (retryAfterMs != null) {
            s.consecutive429 = 0
            retryAfterMs.coerceIn(MIN_RETRY_AFTER_MS, RETRY_AFTER_CAP)
        } else {
            val n = s.consecutive429 + 1
            s.consecutive429 = n
            backoff(n)
        }
        s.cooldownUntilMs = nowMs() + wait
        return wait
    }

    /** Success (2xx): clear the cooldown, reset consecutive 429s to zero, back to full speed. */
    fun reportSuccess(providerKey: String) {
        states[providerKey]?.let {
            it.cooldownUntilMs = 0
            it.consecutive429 = 0
        }
    }

    /** For tests: clear all cooldown state; a monotonic clock can be injected. */
    internal fun reset(clock: () -> Long = systemMonotonicMs) {
        states.clear()
        nowMs = clock
    }

    /** Backoff without Retry-After: 1s→2s→4s→8s→16s→32s, and beyond that capped by [MAX_BACKOFF_MS]. */
    private fun backoff(n: Int): Long {
        var ms = BASE_BACKOFF_MS
        repeat(minOf(n - 1, 6)) { ms *= 2 }
        return minOf(ms, MAX_BACKOFF_MS)
    }

    private const val MIN_RETRY_AFTER_MS = 1_000L
    private const val RETRY_AFTER_CAP = 30_000L
    private const val BASE_BACKOFF_MS = 1_000L
    private const val MAX_BACKOFF_MS = 60_000L
}
