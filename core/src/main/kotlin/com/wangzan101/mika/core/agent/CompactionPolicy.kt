// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

/**
 * Compaction bookkeeping for one model: whether this task has switched to aggressive compaction (the model reported overflow), how many steps were folded the last time it was sent, and at what strength.
 * One per model, so the light model's compaction does not drag down the main model.
 */
internal data class CompactionState(val aggressive: Boolean = false, val lastFolded: Int = 0, val lastAggressive: Boolean = false)

/** Compaction timing: when to record a compaction event, and whether to compact harder and resend when the context is too long. Pure functions. */
internal object CompactionPolicy {
    /** [folded] steps were folded in this send. Returns the bookkeeping afterwards, and whether to record a compaction event (only when the number of folded steps or the strength changed). */
    fun sent(s: CompactionState, folded: Int): Pair<CompactionState, Boolean> {
        val report = folded > 0 && (folded != s.lastFolded || s.aggressive != s.lastAggressive)
        return s.copy(lastFolded = folded, lastAggressive = s.aggressive) to report
    }

    /**
     * The model reported the context is too long. Each overflow is resent only once: if [retried] is true (this call was already resent for overflow) it is not sent again;
     * otherwise [shrinks] compacts aggressively again from the full history, and resends only if the result is smaller than what was just sent (history having grown since the last aggressive compaction also counts). Aggressive compaction is used from then on.
     */
    fun overflow(s: CompactionState, retried: Boolean, shrinks: () -> Boolean): Pair<CompactionState, Boolean> =
        s.copy(aggressive = true) to (!retried && shrinks())
}
