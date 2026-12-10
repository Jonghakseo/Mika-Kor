// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings

import android.content.Context
import android.content.SharedPreferences
import com.wangzan101.mika.core.search.DirectFetch
import com.wangzan101.mika.core.search.ExaSearch
import com.wangzan101.mika.core.search.FallbackFetch
import com.wangzan101.mika.core.search.JinaSearch
import com.wangzan101.mika.core.search.NaverSearch
import com.wangzan101.mika.core.search.OllamaFetch
import com.wangzan101.mika.core.search.OllamaSearch
import com.wangzan101.mika.core.search.SearxngSearch
import com.wangzan101.mika.core.search.WebFetch
import com.wangzan101.mika.core.search.WebSearch
import com.wangzan101.mika.core.search.WebSearchProvider
import com.wangzan101.mika.core.search.YouSearch
import java.util.Base64

/** 一家搜索服务自己的设置:地址(只有要填地址的那几家用)和密钥。 */
data class WebSearchEntry(val endpoint: String = "", val apiKey: String = "")

/** Whether Google Search grounding is available for the current main model. */
data class GroundingStatus(
    val available: Boolean = false,
    val providerName: String? = null,
)

/**
 * 网页搜索设置。默认关闭;只有用户明确选好服务商、填好它要的东西并启用后才创建服务。
 * 各家的地址和密钥分开存([entries]),切换服务商不会把一家的密钥发给另一家。
 */
data class WebSearchConfig(
    val enabled: Boolean = false,
    val provider: WebSearchProvider = WebSearchProvider.You,
    val entries: Map<WebSearchProvider, WebSearchEntry> = emptyMap(),
    val grounding: GroundingStatus = GroundingStatus(),
) {
    val current: WebSearchEntry get() = entries[provider] ?: WebSearchEntry()

    /**
     * 选中的那一家此刻的问题;能保存为 null。必须有密钥的那几家没填密钥一律不让保存(开没开都一样);
     * 地址只在启用时才查。
     */
    val problem: WebSearchProvider.Problem? get() = when {
        provider.keyRequired && current.apiKey.isBlank() -> WebSearchProvider.Problem.Key
        enabled -> provider.problem(current.endpoint, current.apiKey, grounding.available)
        else -> null
    }
}

class WebSearchSettings(
    private val prefs: SharedPreferences,
    private val cipher: KeyCipher = KeystoreKeyCipher("mika-web-search-key"),
    private val groundingStatus: () -> GroundingStatus = { GroundingStatus() },
    private val googleSearch: () -> WebSearch? = { null },
) {
    fun get(): WebSearchConfig {
        dropRetiredSecrets()
        val grounding = groundingStatus()
        val stored = WebSearchProvider.entries.associateWith { p ->
            WebSearchEntry(
                if (p.needsEndpoint) prefs.getString(endpointKey(p), null).orEmpty() else "",
                if (p.takesKey) decrypt(prefs.getString(apiKeyKey(p), null)) else "",
            )
        }
        val enabled = prefs.getBoolean(ENABLED, false)
        val savedWire = prefs.getString(PROVIDER, null)
        val saved = WebSearchProvider.of(savedWire)
        if (saved != null) return WebSearchConfig(enabled, saved, stored, grounding)
        // 한국향 포크: 저장된 제공자를 이 버전이 모르는 경우(원본에서 뺀 서비스의 검색을 켜 둔 설정). 검색을 켜 둔 채 다른 서비스로
        // 바꾸면 사용자가 고르지 않은 곳으로 검색어가 나가므로, 처음 설치했을 때의 선택으로 돌리고 꺼 둔다
        if (savedWire != null) {
            return WebSearchConfig(false, if (grounding.available) WebSearchProvider.Google else WebSearchProvider.You, stored, grounding)
        }
        // 升级前的设置:那时只有一个「搜索端点网址 + 可选密钥」。网址是 Exa、Jina 的官方接口时归到那一家、密钥跟过去
        // (原来的请求方式它们不认,这样升级后直接能用)。别的网址没有对应的服务商:归到 You.com 但先关掉、旧密钥不要,
        // 免得用户不知道就把搜索词改发给另一家、把给别家的密钥发出去。下次保存时写成新的样子,旧的两个键随之删掉。
        val legacyEndpoint = prefs.getString(LEGACY_ENDPOINT, null).orEmpty()
        val official = legacyOfficial(legacyEndpoint)
        return when {
            official != null -> WebSearchConfig(
                enabled,
                official,
                stored + (official to WebSearchEntry(apiKey = decrypt(prefs.getString(LEGACY_API_KEY, null)))),
                grounding,
            )
            legacyEndpoint.isNotBlank() -> WebSearchConfig(false, WebSearchProvider.You, stored, grounding)
            grounding.available -> WebSearchConfig(false, WebSearchProvider.Google, stored, grounding)
            else -> WebSearchConfig(enabled, WebSearchProvider.You, stored, grounding)
        }
    }

    /**
     * 한국향 포크: 뺀 검색 제공자용으로 저장돼 있던 키와 주소를 지운다. 이 버전에는 쓸 곳이 없는 비밀값이고, 그대로 두면 기기에 남아
     * 백업 파일에도 실린다. 사용자가 설정을 다시 저장하지 않아도 지워지도록 읽을 때 본다(지울 것이 없으면 아무것도 쓰지 않는다).
     */
    @Synchronized
    private fun dropRetiredSecrets() {
        val stale = RETIRED_KEYS.filter(prefs::contains)
        if (stale.isEmpty()) return
        val edit = prefs.edit()
        stale.forEach { edit.remove(it) }
        edit.apply()
    }

    @Synchronized
    fun set(config: WebSearchConfig) {
        require(config.problem == null) { "Invalid web search configuration: ${config.problem}" }
        val edit = prefs.edit().putBoolean(ENABLED, config.enabled).putString(PROVIDER, config.provider.wire)
            .remove(LEGACY_ENDPOINT).remove(LEGACY_API_KEY)
        // 한국향 포크: 뺀 서비스의 검색용으로 저장돼 있던 키는 쓸 곳이 없으니 지운다(읽을 때도 지운다, dropRetiredSecrets)
        RETIRED_KEYS.forEach { edit.remove(it) }
        for (p in WebSearchProvider.entries) {
            val entry = config.entries[p] ?: continue
            if (p.needsEndpoint) edit.putString(endpointKey(p), entry.endpoint.trim())
            if (p.takesKey) {
                val key = entry.apiKey.trim()
                if (key.isEmpty()) edit.remove(apiKeyKey(p))
                else edit.putString(apiKeyKey(p), Base64.getEncoder().encodeToString(cipher.encrypt(key.toByteArray(Charsets.UTF_8))))
            }
        }
        check(edit.commit()) { "Cannot save web search settings" }
    }

    /** 每次任务重读设置;关闭、没填好或配置损坏时返回 null,任务只会走浏览器。 */
    fun service(): WebSearch? {
        val config = get()
        if (!config.enabled || config.problem != null) return null
        val entry = config.current
        return when (config.provider) {
            WebSearchProvider.Google -> if (config.grounding.available) googleSearch() else null
            WebSearchProvider.You -> YouSearch(entry.apiKey)
            WebSearchProvider.Jina -> JinaSearch(entry.apiKey)
            WebSearchProvider.Exa -> ExaSearch(entry.apiKey)
            WebSearchProvider.SearXNG -> SearxngSearch(checkNotNull(WebSearch.parseEndpoint(entry.endpoint)))
            WebSearchProvider.Ollama -> OllamaSearch(entry.apiKey)
            WebSearchProvider.Naver -> NaverSearch(entry.apiKey)
        }
    }

    /**
     * web_fetch 用的读网页:一直能直接取;网页搜索开着且选的是 Ollama 时,先经 Ollama(同一个密钥)取,没取到再直接取。
     * 每次任务重读设置。
     */
    fun fetch(): WebFetch {
        val config = get()
        val direct = DirectFetch()
        if (!config.enabled || config.problem != null || config.provider != WebSearchProvider.Ollama) return direct
        return FallbackFetch(OllamaFetch(config.current.apiKey), direct)
    }

    /** 升级前填的网址是不是 Exa、Jina 的官方接口。 */
    private fun legacyOfficial(endpoint: String): WebSearchProvider? = when (WebSearch.parseEndpoint(endpoint)?.host) {
        "api.exa.ai" -> WebSearchProvider.Exa
        "s.jina.ai" -> WebSearchProvider.Jina
        else -> null
    }

    private fun decrypt(encoded: String?): String = encoded?.let {
        runCatching { String(cipher.decrypt(Base64.getDecoder().decode(it)), Charsets.UTF_8) }.getOrDefault("")
    }.orEmpty()

    companion object {
        private const val PREFS = "web_search"
        private const val ENABLED = "enabled"
        private const val PROVIDER = "provider"
        // 升级前只有一个端点网址和一个密钥;只在迁移时读,保存时删掉
        private const val LEGACY_ENDPOINT = "endpoint"
        private const val LEGACY_API_KEY = "api_key_encrypted"
        /** 한국향 포크: 원본에는 있었고 이 포크에서 뺀 검색 제공자의 저장 이름. */
        private val RETIRED_WIRES = listOf("deepseek")
        private val RETIRED_KEYS = RETIRED_WIRES.flatMap { listOf("api_key_encrypted_$it", "endpoint_$it") }

        private fun endpointKey(p: WebSearchProvider) = "endpoint_${p.wire}"
        private fun apiKeyKey(p: WebSearchProvider) = "api_key_encrypted_${p.wire}"

        fun get(context: Context): WebSearchSettings {
            val app = context.applicationContext
            val providers = { (app as? ProviderStore.Owner)?.providers }
            return WebSearchSettings(
                app.getSharedPreferences(PREFS, Context.MODE_PRIVATE),
                groundingStatus = { providers()?.groundingStatus() ?: GroundingStatus() },
                googleSearch = { providers()?.googleGroundingSearch() },
            )
        }
    }
}
