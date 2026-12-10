// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.model.ModelError
import com.wangzan101.mika.core.model.ModelErrors

/**
 * Switching decision for the main model chain (project 3): after the main model fails a step, whether to switch to the next one on the chain, and to which. Pure function, easy to unit test.
 * Principle: when the error lies with this model or account (key, quota, model name, not activated, no tool support, plan eligibility), retrying is useless, so switch right away;
 * transient faults (rate limiting, 5xx, network, stream cut or bad content received in the stream, proxy unreachable) are first retried on the same model by [RetryPolicy];
 * once [ModelCaller.complete] gives up they come here and likewise switch to the next. When this task's budget is used up no model helps, so no switch;
 * a provider's daily budget only blocks that provider: switching to a different provider helps, ones from the same provider are skipped. Content refusals, an unparsable whole reply and a rejected thinking effort do not switch
 * (another model would likely do the same; context overflow is handled by compaction separately); handed over as is, with the same failure wording as when there is no fallback.
 */
internal object Failover {
    /**
     * [e] is the error from the model at [fromIndex] on the chain failing; [providerIds] is parallel to the chain and may be an empty list.
     * Provider identity and daily budget use the same ID. Returns the index of the next one to try, or null for no switch.
     */
    fun nextIndex(e: ModelError, fromIndex: Int, providerIds: List<String?>, chainSize: Int): Int? = when (e) {
        is ModelError.TaskBudgetExceeded -> null
        is ModelError.DailyBudgetExceeded -> e.providerId?.let { exhausted ->
            (fromIndex + 1 until chainSize).firstOrNull { index ->
                val candidate = providerIds.getOrNull(index)
                candidate != null && candidate != exhausted
            }
        }
        is ModelError.QuotaExceeded, is ModelError.Auth, is ModelError.IllegalHeader, is ModelError.ModelNotFound, is ModelError.ModelNotAvailable,
        is ModelError.ToolsUnsupported, is ModelError.SignInExpired, is ModelError.AccountPlanNotAllowed,
        is ModelError.ChatGptLimitReached, is ModelError.ChatGptNotEligible,
        is ModelError.RateLimited, is ModelError.Network, is ModelError.StreamCut,
        // Group currently has no available member/is exhausted: nothing left to switch to inside the group, so let the chain move to the next entry
        is ModelError.GroupUnavailable, is ModelError.GroupExhausted,
        is ModelError.Server, is ModelError.Proxy ->
            (fromIndex + 1).takeIf { it < chainSize }
        // Unreadable content mid-stream counts the same as a stream cut (see ModelErrors.streamFault); a whole reply in the wrong format does not switch
        is ModelError.BadResponse -> if (ModelErrors.streamFault(e)) (fromIndex + 1).takeIf { it < chainSize } else null
        else -> null
    }
}
