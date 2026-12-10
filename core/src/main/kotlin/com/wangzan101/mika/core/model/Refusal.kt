// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.model

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * The single way to recognize "content refused": providers phrase it differently; streaming, non-streaming, whole replies and error frames are all recognized here and always turned into [ModelError.ContentRefused].
 * A refused reply is not accepted even if it carries some text or calls: that is a cut-off half, and handing it over as an answer or executing it would both be wrong; an empty reply can't be taken as "said nothing" and asked again either.
 *
 * - Gemini: `promptFeedback.blockReason`, or a candidate's `finishReason` is one of [GEMINI_FINISHES] (the same set for chat, image generation and read-aloud).
 * - Chat Completions: `finish_reason = content_filter`, or `refusal` in the message / delta; the code of an HTTP error or error frame is one of [ERROR_CODES].
 * - Anthropic: `stop_reason = refusal`.
 * - Responses: a `refusal` block in the output, or `incomplete_details.reason = content_filter`.
 */
object Refusal {
    val GEMINI_FINISHES = setOf("SAFETY", "RECITATION", "PROHIBITED_CONTENT", "BLOCKLIST", "SPII", "IMAGE_SAFETY")
    const val CHAT_FINISH = "content_filter"
    const val ANTHROPIC_STOP = "refusal"
    /** Error codes OpenAI-compatible APIs (including Azure) use when reporting refused content via HTTP 400 or an error frame. */
    val ERROR_CODES = setOf("content_filter", "content_policy_violation")

    /** The prompt was blocked in a Gemini reply (whole or one frame): `promptFeedback.blockReason`. */
    fun geminiBlocked(root: JsonObject): Boolean =
        ((root["promptFeedback"] as? JsonObject)?.get("blockReason") as? JsonPrimitive)?.contentOrNull != null

    /** Throws [ModelError.ContentRefused] when [refused] is true. */
    fun check(refused: Boolean) {
        if (refused) throw ModelError.ContentRefused()
    }
}
