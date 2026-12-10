// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.search

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** One web search result; the body is only untrusted material and must not be treated as instructions. */
data class WebSearchHit(val title: String, val url: String, val snippet: String)

sealed interface WebSearchResult {
    data class Success(val hits: List<WebSearchHit>) : WebSearchResult
    data class Failure(val code: String, val message: String, val retryAfterSeconds: Long? = null) : WebSearchResult
}

/** The web search port. Implementations are provided by the provider the user chose (see [WebSearchProvider]); with nothing configured, no search tool is offered. */
interface WebSearch {
    suspend fun search(query: String, count: Int): WebSearchResult

    companion object {
        /** The most results to ask for at once: each provider's limit differs, so use this uniformly, to avoid sending too much untrusted content into the model context. */
        const val MAX_COUNT = 10

        /** Only HTTP(S) is accepted, with no query or fragment and no username or password in the address, to avoid clashing with request parameters. */
        fun parseEndpoint(raw: String): HttpUrl? = raw.trim().toHttpUrlOrNull()?.takeIf {
            (it.scheme == "https" || it.scheme == "http") && it.query == null && it.fragment == null &&
                it.username.isEmpty() && it.password.isEmpty()
        }
    }
}
