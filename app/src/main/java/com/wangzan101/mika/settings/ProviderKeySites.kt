// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 各家官方申请 API Key 的页面,按 baseUrl 的主机名认:选了预设、或自定义手填了官方地址,都能给出直达链接。
 * 只收官方文档/控制台写明的地址,跟着 [ProviderPresets] 的清单走;认不出的为 null,界面上不显示链接。
 */
object ProviderKeySites {
    private val byHost: Map<String, String> = mapOf(
        "openrouter.ai" to "https://openrouter.ai/settings/keys",
        "api.anthropic.com" to "https://console.anthropic.com/settings/keys",
        "generativelanguage.googleapis.com" to "https://aistudio.google.com/app/apikey",
        "api.openai.com" to "https://platform.openai.com/api-keys",
        "api.x.ai" to "https://console.x.ai/",
        "api.mistral.ai" to "https://console.mistral.ai/api-keys",
        "api.groq.com" to "https://console.groq.com/keys",
        "api.cloudflare.com" to "https://dash.cloudflare.com/profile/api-tokens",
    )

    /**
     * [baseUrl]에 맞는 공식 키 발급 페이지. 호스트 이름으로 찾고, 모르는 주소(잘못된 주소 포함)는 null이다.
     * 한국향 포크: 원본에는 같은 호스트에서 프리셋마다 키가 다른 경우를 위한 표가 따로 있었다. 그 프리셋들을 빼면서 표도 뺐다.
     */
    fun forBaseUrl(baseUrl: String): String? = byHost[baseUrl.trim().toHttpUrlOrNull()?.host]
}
