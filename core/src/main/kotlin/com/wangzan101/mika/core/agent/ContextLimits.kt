// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.model.OutputLimit

/**
 * The lines drawn on one model's context window. All counted on the **whole request** (system prompt + tool definitions + messages, the same basis as the input tokens the provider reports);
 * fixed overhead is not subtracted here; the measuring side ([UsageMeter]) adds it in, only once. The trigger point is computed only in [of].
 *
 * - [usable]: the window minus the reserve for output. The reserve is the reply limit in the request ([OutputLimit.of]: the limit stated in the model profile or a default,
 *   capped at [OutputLimit.CAP], a quarter of the window for small windows); input is compacted to within [usable], so adding the reply limit still does not exceed the window.
 * - [margin]: the headroom between the trigger point and [usable] (at most [MARGIN_TOKENS], a quarter of [usable] for small windows); also the hysteresis after compaction:
 *   after compacting, the request must grow at least this much before compacting again, so it does not compact every step.
 * - [trigger]: compact once when the current request exceeds it. Not lower than [MIN_TRIGGER_SHARE] of the window, not higher than [usable].
 * - [target]: one compaction must bring the whole request below it ([AFTER_COMPACTION] of [usable], and at least one [margin] below the trigger point).
 */
class ContextLimits private constructor(
    val window: Int, val usable: Int, val trigger: Int, val margin: Int, val target: Int,
    val minTrigger: Int,
) {
    companion object {
        /** Upper bound of the headroom the trigger point leaves below the usable window. */
        const val MARGIN_TOKENS = 13_000
        /** One compaction must get below this share of the usable window. */
        const val AFTER_COMPACTION = 0.5
        /** Lower bound of the trigger point (as a share of the window): even when another trigger point is given, it does not get so low that it compacts right at the start. */
        const val MIN_TRIGGER_SHARE = 0.5

        /**
         * [window]: the model's context length. [triggerOverride]: a per-model trigger point (tokens of the whole request); limited to between the lower bound and [usable].
         * [maxOutput]: the reply limit stated in the model profile ([com.wangzan101.mika.core.model.Capabilities.maxOutputTokens]), null when unknown.
         */
        fun of(window: Int, triggerOverride: Int? = null, maxOutput: Int? = null): ContextLimits {
            val w = window.coerceAtLeast(0)
            val usable = if (w == 0) 0 else w - OutputLimit.of(w, maxOutput)
            val margin = minOf(MARGIN_TOKENS, usable / 4)
            val floor = minOf((w * MIN_TRIGGER_SHARE).toInt(), usable)
            val trigger = (triggerOverride ?: (usable - margin)).coerceIn(floor, usable)
            val target = minOf((usable * AFTER_COMPACTION).toInt(), trigger - margin).coerceAtLeast(0)
            return ContextLimits(w, usable, trigger, margin, target, floor)
        }
    }
}
