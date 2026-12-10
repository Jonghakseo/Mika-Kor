// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.search

import com.wangzan101.mika.core.model.ApiKeyText
import com.wangzan101.mika.core.net.JsonHttp
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response

/**
 * The part shared by all search providers: sending the request, turning common HTTP statuses into failures for the model, reading JSON.
 * Each provider's special statuses are recognized first by [special]: either as a failure (such as SearXNG's 403) or as a result (such as the 422 Jina returns on zero hits).
 */
internal object SearchHttp {
    /** The maximum length of one snippet: the endpoint is untrusted, so whole page bodies must not be stuffed into the model context. */
    private const val MAX_SNIPPET_CHARS = 600

    fun json(body: JsonObject): RequestBody = JsonHttp.json(body)

    /**
     * When the key contains characters a request header can't hold, give the model an auth failure right away: otherwise the exception message OkHttp throws would include the whole key.
     * Returns null when it is valid.
     */
    fun unusableKey(key: String): WebSearchResult.Failure? =
        if (ApiKeyText.isHeaderLegal(key)) null
        else WebSearchResult.Failure("authentication_failed", "The configured API key contains unusable characters.")

    suspend fun call(
        client: OkHttpClient,
        request: Request,
        special: (Response) -> WebSearchResult? = { null },
        parse: (JsonObject) -> WebSearchResult,
    ): WebSearchResult = JsonHttp.call(
        client, request, "search", special = special,
        failure = { WebSearchResult.Failure(it.code, it.message, it.retryAfterSeconds) },
        parse = parse,
    )

    fun text(o: JsonObject, name: String): String = JsonHttp.text(o, name)

    /** Results without a URL are dropped; snippets are shortened. */
    fun hit(title: String, url: String, snippet: String): WebSearchHit? =
        if (url.isBlank()) null else WebSearchHit(title, url, snippet.trim().let(::clip))

    /** Shorten by code points: snippets come from an untrusted endpoint, and surrogate pairs such as emoji must not be cut into half characters. */
    private fun clip(s: String): String =
        if (s.codePointCount(0, s.length) <= MAX_SNIPPET_CHARS) s
        else s.substring(0, s.offsetByCodePoints(0, MAX_SNIPPET_CHARS)) + "…"
}