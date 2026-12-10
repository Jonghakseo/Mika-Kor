// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.browser

import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.UUID

/**
 * A search engine: the name shown on the start page and in the address bar ([displayName]), search terms turned into a search URL ([searchUrl]),
 * and search terms read back from a URL ([queryOf], to show the search terms in "Recently opened" and the address bar).
 * The built-in ones are [SearchEngine], the user-added ones are [CustomSearchEngine].
 */
sealed interface SearchEngineSpec {
    val id: String
    val displayName: String

    fun searchUrl(query: String): String

    /** The search terms when the URL is this engine's search results page, otherwise null. */
    fun queryOf(url: String): String?

    companion object {
        /** Which engine in [engines] the URL is a search results page of, and what was searched; null when none. Decodes only once. */
        fun match(url: String, engines: List<SearchEngineSpec>): Pair<SearchEngineSpec, String>? =
            engines.firstNotNullOfOrNull { e -> e.queryOf(url)?.let { e to it } }

        /** Which engine in [engines] the URL is a search results page of; null when none. */
        fun of(url: String, engines: List<SearchEngineSpec>): SearchEngineSpec? = match(url, engines)?.first
    }
}

/**
 * Built-in search engines. Each is just a prefix: the search URL is the prefix plus the encoded terms, and conversely the search terms are recognized from a URL.
 * Names follow the UI language: most languages write the brand name as is; Simplified Chinese writes "必应" (Bing), "谷歌" (Google), "百度" (Baidu).
 */
enum class SearchEngine(override val id: String, private val nameRes: Int, private val prefix: String) : SearchEngineSpec {
    // 한국향 포크: 네이버·다음을 더하고 네이버를 맨 앞에 둔다. 저장된 값은 id라서 순서를 바꿔도 기존 선택은 그대로다
    Naver("naver", R.string.browser_engine_naver, "https://search.naver.com/search.naver?query="),
    Google("google", R.string.browser_engine_google, "https://www.google.com/search?q="),
    Daum("daum", R.string.browser_engine_daum, "https://search.daum.net/search?q="),
    Bing("bing", R.string.browser_engine_bing, "https://www.bing.com/search?q="),
    DuckDuckGo("duckduckgo", R.string.browser_engine_duckduckgo, "https://duckduckgo.com/?q="),
    Baidu("baidu", R.string.browser_engine_baidu, "https://www.baidu.com/s?wd=");

    override val displayName: String get() = tr(nameRes)

    override fun searchUrl(query: String): String = prefix + URLEncoder.encode(query.trim(), "UTF-8")

    override fun queryOf(url: String): String? {
        if (!url.startsWith(prefix)) return null
        val q = url.removePrefix(prefix).substringBefore('&').substringBefore('#')
        return decode(q)
    }

    companion object {
        /** 고른 적이 없거나 저장된 값을 읽을 수 없을 때 쓰는 엔진. 원본은 Bing이었다. */
        val DEFAULT: SearchEngine = Naver

        fun fromId(id: String?): SearchEngine? = entries.firstOrNull { it.id == id }
    }
}

/**
 * A user-added search engine: a URL template, for example `https://example.com/search?q=%s` where [PLACEHOLDER] stands for the search terms.
 * The template must have exactly one placeholder; generated URLs start with the first half of the template, followed by the second half (if any).
 * When reading search terms back from a URL: if the second half is empty, take up to `&` or `#`; otherwise take up to where the second half appears.
 */
@ConsistentCopyVisibility
data class CustomSearchEngine private constructor(
    override val id: String,
    private val name: String,
    val template: String,
) : SearchEngineSpec {
    override val displayName: String get() = name

    private val prefix = template.substringBefore(PLACEHOLDER)
    private val suffix = template.substringAfter(PLACEHOLDER, "")

    override fun searchUrl(query: String): String =
        template.replace(PLACEHOLDER, URLEncoder.encode(query.trim(), "UTF-8"))

    override fun queryOf(url: String): String? {
        if (!url.startsWith(prefix)) return null
        val rest = url.removePrefix(prefix)
        val raw = if (suffix.isEmpty()) {
            rest.substringBefore('&').substringBefore('#')
        } else {
            rest.substring(0, suffixStart(rest) ?: return null)
        }
        return decode(raw)
    }

    /** Where the template's second half appears: it must be followed by the end, `&` or `#`, so the cut is not wrong when the search terms happen to contain that same text. */
    private fun suffixStart(rest: String): Int? {
        var from = 0
        while (true) {
            val i = rest.indexOf(suffix, from)
            if (i < 0) return null
            val after = i + suffix.length
            if (after == rest.length || rest[after] == '&' || rest[after] == '#') return i
            from = i + 1
        }
    }

    companion object {
        const val PLACEHOLDER = "%s"

        /** Creates one from the name and URL the user entered; null when the name is empty, the URL is not http(s), or there is not exactly one placeholder. */
        fun create(name: String, template: String): CustomSearchEngine? =
            create("custom:" + UUID.randomUUID(), name, template)

        /** Restores from saved content; null when invalid (older version, file corrupted). */
        internal fun create(id: String, name: String, template: String): CustomSearchEngine? {
            val n = name.trim()
            val t = template.trim()
            if (n.isEmpty() || id.isBlank() || !valid(t)) return null
            return CustomSearchEngine(id, n, t)
        }

        private fun valid(template: String): Boolean {
            if (Regex(PLACEHOLDER).findAll(template).count() != 1) return false
            if (!template.startsWith("http://") && !template.startsWith("https://")) return false
            if (template.any { it.isWhitespace() }) return false
            val hostStart = template.indexOf("://") + 3
            val authorityEnd = listOf(template.indexOf('/', hostStart), template.indexOf('?', hostStart), template.indexOf('#', hostStart))
                .filter { it >= 0 }.minOrNull() ?: template.length
            if (template.indexOf(PLACEHOLDER) < authorityEnd) return false
            return runCatching { URI(template.replace(PLACEHOLDER, "mika")).rawAuthority?.isNotBlank() == true }.getOrDefault(false)
        }
    }
}

private fun decode(raw: String): String? =
    runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
