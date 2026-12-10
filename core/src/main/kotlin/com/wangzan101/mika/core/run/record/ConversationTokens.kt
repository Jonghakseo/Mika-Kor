// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.run.record

/**
 * How many tokens all turns in one conversation used together, computed from each turn's run summary ([RunMetrics]), on the same basis as the top line of "See how it went"
 * ([RunMetrics.tokens]: input plus output reported by each reply of the main loop).
 *
 * [missing] is the turns not fully counted: the summary isn't written yet, it was old enough to be cleared (only the latest [RunMetricsStore.DEFAULT_KEEP] are kept),
 * or the provider didn't report usage for some replies; the UI then says "at least" and doesn't estimate.
 */
data class ConversationTokens(val tokens: Long, val turns: Int, val missing: Int) {
    val partial: Boolean get() = missing > 0

    companion object {
        /** Tokens of one turn; null when there is no summary or nothing was reported (all 0), so the UI doesn't say "0 Token". */
        fun turn(m: RunMetrics?, includeSideCalls: Boolean = false): Long? {
            m ?: return null
            val input = m.allInputTokens
            val output = m.allOutputTokens
            val tokens = if (includeSideCalls && input != null && output != null) input + output else m.tokens
            return tokens.takeIf { it > 0 }
        }

        /** [runIds] are the finished turns in this conversation (each counted once); null when there is no number at all, and the UI shows nothing. */
        fun of(runIds: List<String>, metrics: Map<String, RunMetrics>): ConversationTokens? {
            val ids = runIds.distinct()
            var sum = 0L
            var missing = 0
            for (id in ids) {
                val m = metrics[id]
                if (m == null) { missing++; continue }
                sum += m.tokens
                if (m.callsWithoutUsage > 0) missing++
            }
            if (sum <= 0) return null
            return ConversationTokens(sum, ids.size, missing)
        }
    }
}
