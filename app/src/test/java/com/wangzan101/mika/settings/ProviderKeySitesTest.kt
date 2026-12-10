// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProviderKeySitesTest {

    @Test
    fun `已知服务商按主机名给出官方 Key 申请页`() {
        assertEquals("https://console.mistral.ai/api-keys", ProviderKeySites.forBaseUrl("https://api.mistral.ai/v1"))
        assertEquals("https://platform.openai.com/api-keys", ProviderKeySites.forBaseUrl("https://api.openai.com/v1"))
        assertEquals("https://aistudio.google.com/app/apikey", ProviderKeySites.forBaseUrl("https://generativelanguage.googleapis.com"))
        assertEquals("https://console.anthropic.com/settings/keys", ProviderKeySites.forBaseUrl("https://api.anthropic.com"))
        assertEquals("https://console.groq.com/keys", ProviderKeySites.forBaseUrl("https://api.groq.com/openai/v1"))
    }

    @Test
    fun `同一主机路径不同也认`() {
        // When the custom form has the official address typed in with a path different from the preset, it is still recognized by host
        assertEquals("https://console.mistral.ai/api-keys", ProviderKeySites.forBaseUrl("https://api.mistral.ai"))
        assertEquals("https://console.groq.com/keys", ProviderKeySites.forBaseUrl("https://api.groq.com/"))
    }

    /** 한국향 포크: 프리셋에서 뺀 중국 서비스의 주소에는 키 발급 링크를 주지 않는다(원본에는 여기에 그 서비스들의 테스트가 있었다). */
    @Test
    fun `뺀 서비스의 주소에는 링크를 주지 않는다`() {
        // 뺀 프리셋의 주소 14개 모두, 그리고 끝에 경로나 빗금이 붙은 꼴
        for (url in REMOVED_PRESET_URLS + listOf("https://api.deepseek.com/v1", "https://ark.cn-beijing.volces.com/api/coding/v3/")) {
            assertNull(url, ProviderKeySites.forBaseUrl(url))
        }
    }

    @Test
    fun `认不出的地址不给链接`() {
        assertNull(ProviderKeySites.forBaseUrl("https://llm.example.com/v1"))
        assertNull(ProviderKeySites.forBaseUrl("http://127.0.0.1:11434/v1"))
        assertNull(ProviderKeySites.forBaseUrl(""))
        assertNull(ProviderKeySites.forBaseUrl("not a url"))
    }

    @Test
    fun `每个云服务商预设都能认出申请页`() {
        // Presets whose official key page isn't confirmed yet: explicitly exempt; once confirmed, add the mapping and remove them from here
        val unmapped = setOf("OpenDesign Go", "OpenCode Go")
        // Self-hosted (local address) and custom (empty address) are excluded; the mapping follows the preset list, and a missing one fails
        val missing = ProviderPresets.all
            .filter { !it.selfHosted && it.baseUrl.isNotEmpty() }
            .filter { it.label !in unmapped }
            .filter { ProviderKeySites.forBaseUrl(it.baseUrl) == null }
            .map { it.label }
        assertEquals("以下预设缺官方 Key 申请页映射: $missing", emptyList<String>(), missing)
    }
}
