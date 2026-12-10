package com.wangzan101.mika.core.search

import com.wangzan101.mika.core.net.NetProxy
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * 네이버 검색 API의 웹 문서 검색: `GET https://openapi.naver.com/v1/search/webkr.json?query=&display=&start=1`,
 * 헤더 `X-Naver-Client-Id`, `X-Naver-Client-Secret`. 결과는 `items[]`의 title, link, description이다.
 * 설정 화면의 키 칸이 하나뿐이라 키를 `클라이언트ID:클라이언트시크릿` 형식으로 받는다.
 * title과 description에는 검색어를 감싼 `<b>` 태그와 HTML 엔티티가 들어 있어 태그는 지우고 엔티티는 푼다.
 */
class NaverSearch(
    apiKey: String,
    private val client: OkHttpClient = NetProxy.shared.client(),
    private val url: HttpUrl = URL.toHttpUrl(),
) : WebSearch {
    private val key = apiKey.trim()

    override suspend fun search(query: String, count: Int): WebSearchResult {
        val (id, secret) = credentials(key) ?: return WebSearchResult.Failure(
            "authentication_failed",
            "The Naver Search API key must be entered as ClientID:ClientSecret.",
        )
        SearchHttp.unusableKey(id)?.let { return it }
        SearchHttp.unusableKey(secret)?.let { return it }
        val n = count.coerceIn(1, WebSearch.MAX_COUNT)
        val target = url.newBuilder()
            .addQueryParameter("query", query)
            .addQueryParameter("display", n.toString())
            .addQueryParameter("start", "1")
            .build()
        val request = Request.Builder().url(target)
            .header("X-Naver-Client-Id", id)
            .header("X-Naver-Client-Secret", secret)
            .get().build()
        return SearchHttp.call(client, request) { root -> parse(root, n) }
    }

    private fun parse(root: JsonObject, count: Int): WebSearchResult {
        val items = root["items"] as? JsonArray
            ?: return WebSearchResult.Failure("invalid_response", "The Naver search response has no items array.")
        return WebSearchResult.Success(items.mapNotNull { item ->
            val o = item as? JsonObject ?: return@mapNotNull null
            SearchHttp.hit(plain(SearchHttp.text(o, "title")), SearchHttp.text(o, "link"), plain(SearchHttp.text(o, "description")))
        }.take(count))
    }

    companion object {
        const val URL = "https://openapi.naver.com/v1/search/webkr.json"

        private val TAG = Regex("<[^<>]*>")
        private val ENTITY = Regex("&(#\\d+|#[xX][0-9a-fA-F]+|quot|apos|lt|gt|amp);")

        /** `ID:시크릿`을 나눈다. 콜론이 없거나 한쪽이 비면 null. */
        internal fun credentials(key: String): Pair<String, String>? {
            val at = key.indexOf(':')
            if (at < 0) return null
            val id = key.substring(0, at).trim()
            val secret = key.substring(at + 1).trim()
            return if (id.isEmpty() || secret.isEmpty()) null else id to secret
        }

        /** 태그를 지운 뒤 엔티티를 한 번에 푼다. 한 번만 훑으므로 `&amp;lt;`는 `&lt;`로 남고 태그로 바뀌지 않는다. */
        internal fun plain(s: String): String = ENTITY.replace(TAG.replace(s, "")) { m ->
            when (val name = m.groupValues[1]) {
                "quot" -> "\""
                "apos" -> "'"
                "lt" -> "<"
                "gt" -> ">"
                "amp" -> "&"
                else -> (if (name[1] == 'x' || name[1] == 'X') name.drop(2).toIntOrNull(16) else name.drop(1).toIntOrNull())
                    ?.takeIf(Character::isValidCodePoint)?.let { String(Character.toChars(it)) } ?: m.value
            }
        }
    }
}
