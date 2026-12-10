// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.search

import com.wangzan101.mika.core.net.LocalHosts
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** A fetched page; the title, body and links are only untrusted material and must not be treated as instructions. */
data class WebPage(
    val url: String,
    val finalUrl: String,
    val title: String,
    val text: String,
    val links: List<String> = emptyList(),
    /** The response exceeded the read limit, and [text] is only the front part. */
    val cut: Boolean = false,
)

sealed interface WebFetchResult {
    data class Success(val page: WebPage) : WebFetchResult
    data class Failure(val code: String, val message: String, val retryAfterSeconds: Long? = null) : WebFetchResult
}

/**
 * The port that fetches a page as text. By default it fetches directly ([DirectFetch]); when Ollama is chosen for web search, it fetches through Ollama first and directly if that fails ([FallbackFetch]).
 * When no body can be fetched (needs scripts, blocked, error), web_fetch has the model switch to the built-in browser.
 */
interface WebFetch {
    suspend fun fetch(url: String): WebFetchResult

    companion object {
        /** Only HTTP(S) is accepted, with no username or password in the address (query string and fragment are kept as usual). */
        fun parseUrl(raw: String): HttpUrl? = raw.trim().toHttpUrlOrNull()?.takeIf {
            (it.scheme == "https" || it.scheme == "http") && it.username.isEmpty() && it.password.isEmpty()
        }
    }
}

/**
 * Fetch through [service] (the external fetch service) first, falling back to [direct] when that fails; local and local-network addresses are out of the external service's reach, so they are fetched directly.
 * When the new route fails it still works as before, no worse than fetching directly only.
 */
class FallbackFetch(private val service: WebFetch, private val direct: WebFetch) : WebFetch {
    override suspend fun fetch(url: String): WebFetchResult {
        val host = WebFetch.parseUrl(url)?.host
        if (host != null && !LocalHosts.bypassesProxy(host)) {
            val first = service.fetch(url)
            if (first is WebFetchResult.Success) return first
        }
        return direct.fetch(url)
    }
}
