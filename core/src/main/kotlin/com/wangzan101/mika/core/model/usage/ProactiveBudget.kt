// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.model.usage

import com.wangzan101.mika.core.model.ModelError

/**
 * Daily token budget for Proactive (cheap calls sent on its own in the background, such as sorting notifications): summed across providers, per local calendar day,
 * and independent of the providers' daily budgets—Proactive usage doesn't count toward a provider's, and a provider's doesn't block Proactive.
 * There is no "no limit": unset or invalid values both mean [DEFAULT_DAILY_LIMIT]. Once used up, callers should stop quietly without bothering the user.
 *
 * There is also a cap by request count ([callLimit], which follows the token cap): some providers don't report usage, and failed requests have no usage,
 * so the token count stays at 0, and counting only tokens would mean no cap at all; background calls have nobody watching and must not be uncapped.
 *
 * Triage (sorting notifications) uses only [TRIAGE_SHARE_PERCENT]% of each cap and stops itself first ([triageExhausted]); the rest is kept for other
 * low-frequency uses in Proactive; the hard cap no use may exceed is [check] (the full amount).
 */
object ProactiveBudget {
    // On a real device (local model without thinking), one triage batch including the prompt measured 470–700 tokens; models with thinking use several times more.
    // 20,000 would cover only thirty or forty batches.
    const val DEFAULT_DAILY_LIMIT = 200_000L

    /** Floor of the daily request cap: however small the token cap is set, at least this many requests. */
    const val CALL_LIMIT_FLOOR = 200L

    /**
     * Daily request cap = token cap / this number. One triage measured about 500 tokens; counting 250 leaves a 2x margin:
     * providers that report usage always hit the token cap first; this cap only catches the case where usage isn't reported (token count stays at 0).
     */
    const val TOKENS_PER_CALL_ALLOWANCE = 250L

    /** Share (percentage) triage may use, applied to both tokens and request count; the rest is kept for other uses in Proactive. */
    const val TRIAGE_SHARE_PERCENT = 80L

    /** Which cap was used up. */
    enum class Limit { Tokens, Calls }

    /** Maximum requests actually sent per day (including retries), summed across providers: which follows the token cap [tokenLimit], not below [CALL_LIMIT_FLOOR]. */
    fun callLimit(tokenLimit: Long): Long = maxOf(CALL_LIMIT_FLOOR, tokenLimit / TOKENS_PER_CALL_ALLOWANCE)

    /** The share of cap [limit] that triage may use. */
    fun triageShare(limit: Long): Long = limit * TRIAGE_SHARE_PERCENT / 100

    /**
     * With [tokensToday] tokens used and [callsToday] requests sent today, which cap is used up when counting the full amount of token cap [tokenLimit]; null if neither.
     * Other uses use this with the full amount; triage uses [triageExhausted].
     */
    fun exhausted(tokensToday: Long, callsToday: Long, tokenLimit: Long): Limit? = when {
        !allowed(tokensToday, tokenLimit) -> Limit.Tokens
        !allowed(callsToday, callLimit(tokenLimit)) -> Limit.Calls
        else -> null
    }

    /** Same as [exhausted], but counts only the triage share ([TRIAGE_SHARE_PERCENT]%): triage stops itself here. */
    fun triageExhausted(tokensToday: Long, callsToday: Long, tokenLimit: Long): Limit? = when {
        !allowed(tokensToday, triageShare(tokenLimit)) -> Limit.Tokens
        !allowed(callsToday, triageShare(callLimit(tokenLimit))) -> Limit.Calls
        else -> null
    }

    /** The value stored in settings; anything outside the [TokenBudgetLimits] range (including unset) uses the default. */
    fun limitOf(stored: Long?): Long = stored?.takeIf(TokenBudgetLimits::valid) ?: DEFAULT_DAILY_LIMIT

    /** Whether one more request may be sent with [usedToday] used today; stops on reaching the cap, the same rule as the providers' daily budgets. */
    fun allowed(usedToday: Long, limit: Long): Boolean = usedToday < limit

    /**
     * Throws [ModelError.ProactiveBudgetExceeded] when no more may be sent; call before every actual request—once at the start of a call, and also before the adapter
     * sends another request within the same call (compatibility retry, resend after token refresh) (see beforeRetry of [metered]).
     * [callsToday] is the number of requests already sent today (including those already sent in this call but not yet in the ledger); it also stops at [callLimit] (then [ModelError.ProactiveBudgetExceeded.byCalls] in the error is true).
     * This is the hard cap on the full amount, shared by all uses.
     */
    fun check(usedToday: Long, limit: Long, callsToday: Long = 0) {
        if (!allowed(usedToday, limit)) throw ModelError.ProactiveBudgetExceeded(limit, usedToday)
        val calls = callLimit(limit)
        if (!allowed(callsToday, calls)) throw ModelError.ProactiveBudgetExceeded(calls, callsToday, byCalls = true)
    }
}
