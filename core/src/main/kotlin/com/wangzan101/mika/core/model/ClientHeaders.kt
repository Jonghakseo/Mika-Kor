// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.model

import okhttp3.Request
import java.util.UUID

/**
 * The session ID a conversation presents externally: every request of the same conversation (main model, vision, light, title, check, intent check, wrap-up note after stop) uses the same one,
 * so the provider can route the requests to one place and reuse the prompt cache. Computed from the conversation id (UUID v3, irreversible), so the conversation id itself is never sent.
 * Requests that belong to no conversation (connection test, listing models) use a new one from [fresh] each time.
 */
@JvmInline
value class ModelSession(val id: String) {
    companion object {
        fun of(conversationId: String): ModelSession =
            ModelSession(UUID.nameUUIDFromBytes("mika-conversation:$conversationId".toByteArray()).toString())

        fun fresh(): ModelSession = ModelSession(UUID.randomUUID().toString())
    }
}

/** Headers sent with every request to a model service; each adapter adds the key header itself. */
object ClientHeaders {
    /**
     * [userAgent] states which version of Mika this is (given by the app; core doesn't write a version number); [sessionHeader] is the header name the provider declares for the session ID,
     * and when none is declared (null or empty) no session ID is sent.
     */
    fun of(userAgent: String, sessionHeader: String?, session: ModelSession): Map<String, String> = buildMap {
        put("User-Agent", userAgent)
        if (!sessionHeader.isNullOrBlank()) put(sessionHeader.trim(), session.id)
    }
}

internal fun Request.Builder.withHeaders(headers: Map<String, String>): Request.Builder =
    apply { headers.forEach { (k, v) -> headerOrReject(k, v) } }
