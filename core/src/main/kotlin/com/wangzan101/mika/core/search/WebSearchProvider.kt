// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.search

/**
 * Which service provides web search. Each provider's request style and response format differ and there is no common convention, so each provider is implemented separately, with no "custom endpoint":
 * to use another search, self-host SearXNG (which itself aggregates dozens of search engines), or connect an MCP server that provides a search tool.
 * The hosted services have fixed addresses and only need a key; SearXNG takes an instance address and no key. [wire] is stored in settings; entries can only be appended, never renamed or deleted.
 */
enum class WebSearchProvider(val wire: String) {
    /** Google Search grounding via Gemini API (`tools: [{googleSearch: {}}]`). */
    Google("google"),
    /** You.com: without a key it uses the free API (100 calls a day); with one, the paid API. */
    You("you"),
    /** Jina search (s.jina.ai): a key is required. */
    Jina("jina"),
    /** Exa search (api.exa.ai): a key is required. */
    Exa("exa"),
    // 한국향 포크: 원본에 있던 중국 서비스의 검색(저장 이름 "deepseek")은 뺐다. 그 이름으로 저장된 설정은 앱 쪽에서 꺼진 것으로 읽는다
    /** A self-hosted SearXNG instance: fill in the instance address, no key; the instance must have JSON output turned on. */
    SearXNG("searxng"),
    /** Ollama web search (ollama.com/api/web_search): a key is required; when it is chosen, web_fetch also reads pages through Ollama first. */
    Ollama("ollama"),
    /** 네이버 검색 API의 웹 문서 검색(openapi.naver.com): 키가 꼭 있어야 하고 `클라이언트ID:클라이언트시크릿` 형식으로 받는다. */
    Naver("naver");

    /** The user must fill in an address: the SearXNG instance address. */
    val needsEndpoint: Boolean get() = this == SearXNG

    /** Has a key field. */
    val takesKey: Boolean get() = this != SearXNG && this != Google

    /** Can't be used without a key, and can't be saved either. */
    val keyRequired: Boolean get() = this == Jina || this == Exa || this == Ollama || this == Naver

    /** Whether this provider can be used given [endpoint], [apiKey] and [groundingAvailable]; null when it can. */
    fun problem(endpoint: String, apiKey: String, groundingAvailable: Boolean = true): Problem? = when {
        this == Google && !groundingAvailable -> Problem.UnsupportedProvider
        needsEndpoint && WebSearch.parseEndpoint(endpoint) == null -> Problem.Endpoint
        keyRequired && apiKey.isBlank() -> Problem.Key
        else -> null
    }

    enum class Problem { Endpoint, Key, UnsupportedProvider }

    companion object {
        /** The value stored in settings; null when it isn't recognized. */
        fun of(wire: String?): WebSearchProvider? = entries.firstOrNull { it.wire == wire }
    }
}
