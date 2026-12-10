// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat

import kotlinx.serialization.Serializable

/**
 * One voice call in a conversation: when it connected, when and why it hung up, and whether anything was said.
 * Every turn spoken in the call is stored in the conversation as usual ([com.wangzan101.mika.core.agent.Turn.callId] points back to [id] here);
 * this record is only for the UI: the chat screen draws "Voice call · 9:41" and "Call ended · 3:12" around those turns,
 * and "Call history" at the top right of the call screen lists them. A call where nothing was said is recorded too and drawn as a single line on the chat screen.
 *
 * [endMs] is null: still in the call, or the app was killed mid-call before the hang-up could be recorded.
 * [endReason] is a wire value such as [END_IDLE]; unknown ones are treated as a normal hang-up.
 */
@Serializable
data class ConversationCall(
    val id: String,
    val startMs: Long,
    val endMs: Long? = null,
    val endReason: String? = null,
    /** Whether this call has turns stored in the conversation; one without is drawn on the chat screen as a single "Nothing said" line. */
    val spoke: Boolean = false,
) {
    val durationMs: Long? get() = endMs?.let { (it - startMs).coerceAtLeast(0) }

    companion object {
        const val END_HANGUP = "hangup"
        const val END_IDLE = "idle"
    }
}

/** Records are sorted by connect time; a new record with the same ID replaces the old one (one is recorded on connect, and the end is filled in on hang-up). */
internal fun List<ConversationCall>.upsert(call: ConversationCall): List<ConversationCall> =
    (filterNot { it.id == call.id } + call).sortedBy { it.startMs }
