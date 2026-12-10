// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.model

/**
 * The most tokens one reply can have: the reply limit of the four chat adapters and the context's reserve for output ([com.wangzan101.mika.core.agent.ContextLimits])
 * all take the same number from here; the main task and side calls (intent check, outcome judgment, summaries...) go through the same adapters, so they get the same number too.
 *
 * - When the model data states a limit ([Capabilities.maxOutputTokens]), use it; when unknown, use [DEFAULT].
 * - Never above [CAP], nor above a quarter of the context window: the larger the reply limit, the smaller the window left for input (most servers require input + reply limit to fit in the window);
 *   [CAP] is already enough to write a whole file or save a mini app in one go, and with thinking on, thinking also uses this allowance.
 *
 * Where the protocol requires a number (Anthropic's `max_tokens` is mandatory), use [of]; where it can be omitted (Chat Completions, generateContent, Responses),
 * send it with [known] only when the data states a limit; otherwise use the server default, so it isn't rejected for exceeding some model's limit.
 */
object OutputLimit {
    /** The reply limit when the model's limit is unknown: mainstream models' limits are all at least this (the previous 4096 cut off tool calls with large arguments such as writing files). */
    const val DEFAULT = 32_000

    /** The cap on the reply limit: however large the limit in the data, it never exceeds this, so as not to reserve too much of the window for output. */
    const val CAP = 64_000

    /** The reply limit when the data states a limit (kept within [CAP] and a quarter of the window); null when unknown. */
    fun known(caps: Capabilities): Int? = known(caps.contextTokens, caps.maxOutputTokens)

    /** The reply limit when a number must be given: [known], or [DEFAULT] when unknown (also kept within a quarter of the window). */
    fun of(caps: Capabilities): Int = of(caps.contextTokens, caps.maxOutputTokens)

    fun known(window: Int, maxOutput: Int?): Int? = maxOutput?.takeIf { it > 0 }?.let { clamp(it, window) }

    fun of(window: Int, maxOutput: Int?): Int = known(window, maxOutput) ?: clamp(DEFAULT, window)

    private fun clamp(tokens: Int, window: Int): Int {
        val capped = minOf(tokens, CAP)
        return if (window > 0) minOf(capped, window / 4) else capped
    }
}
