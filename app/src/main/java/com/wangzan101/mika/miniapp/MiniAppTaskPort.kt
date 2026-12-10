// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.miniapp

import android.util.Log
import com.wangzan101.mika.core.miniapp.ActionResult
import com.wangzan101.mika.core.miniapp.MiniAppMark
import com.wangzan101.mika.core.miniapp.MiniAppPort
import com.wangzan101.mika.core.miniapp.PageCaller
import com.wangzan101.mika.core.miniapp.SaveOutcome
import com.wangzan101.mika.core.miniapp.SaveRequest
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject

/**
 * The mini app port for one task: exactly like [base], and additionally calls [onMark] after a mini app is saved ([SaveOutcome.Saved]) or a batch is written into a mini app
 * ([ActionResult.Wrote]); the chat screen then draws the mini app card and the "Recorded in <name> · Undo" line under that turn's answer.
 * The run in a tool result doesn't carry the mini app ID; [nameOf] looks the name up by ID on demand (reads the registry; the caller is already on a background thread); the ID is used if it isn't found.
 * Callback errors are only logged and don't affect the tool result.
 * The conversation's bound mini app is resolved by [bound] (a front desk conversation and its child conversations count as one conversation, see [MiniApps.boundInDesk]); whether this group is opened at the start of a run depends on it.
 */
class MiniAppTaskPort(
    private val base: MiniAppPort,
    private val nameOf: (String) -> String?,
    private val onMark: (MiniAppMark) -> Unit,
    private val bound: (String) -> String? = base::boundTo,
) : MiniAppPort by base {
    override fun boundTo(conversationId: String): String? = bound(conversationId)

    override suspend fun run(id: String, action: String, params: JsonObject, source: String, allowAsk: Boolean, page: PageCaller?): ActionResult =
        base.run(id, action, params, source, allowAsk, page).also { r ->
            if (r is ActionResult.Wrote) mark { MiniAppMark(id, nameOf(id)?.takeIf { it.isNotBlank() } ?: id, r.batch) }
        }

    override suspend fun save(req: SaveRequest): SaveOutcome =
        base.save(req).also { r ->
            if (r is SaveOutcome.Saved) mark { MiniAppMark(r.entry.id, r.entry.name) }
        }

    private inline fun mark(make: () -> MiniAppMark) {
        try {
            onMark(make())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "could not note a mini app result for the chat", e)
        }
    }

    private companion object {
        const val TAG = "MiniAppTaskPort"
    }
}
