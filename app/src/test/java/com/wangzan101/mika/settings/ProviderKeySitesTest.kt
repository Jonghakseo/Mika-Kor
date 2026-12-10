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
        // 自定义表单里手填了官方地址、路径和预设不一样,也按主机认出来
        assertEquals("https://console.mistral.ai/api-keys", ProviderKeySites.forBaseUrl("https://api.mistral.ai"))
        assertEquals("https://console.groq.com/keys", ProviderKeySites.forBaseUrl("https://api.groq.com/"))
    }

    /** 한국향 포크: 프리셋에서 뺀 중국 서비스의 주소에는 키 발급 링크를 주지 않는다(원본에는 여기에 그 서비스들의 테스트가 있었다). */
    @Test
    fun `뺀 서비스의 주소에는 링크를 주지 않는다`() {
        for (url in listOf("https://api.deepseek.com", "https://api.deepseek.com/v1", "https://dashscope.aliyuncs.com/compatible-mode/v1",
            "https://api.moonshot.cn/v1", "https://open.bigmodel.cn/api/paas/v4", "https://api.siliconflow.cn/v1",
            "https://ark.cn-beijing.volces.com/api/v3", "https://ark.cn-beijing.volces.com/api/coding/v3/", "https://ark.cn-beijing.volces.com/api/plan/v3",
            "https://api.minimax.cn/v1", "https://api.stepfun.com/v1", "https://tokenhub.tencentmaas.com/v1", "https://qianfan.baidubce.com/v2")) {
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
        // 官方 Key 申请页暂未确认的预设:显式豁免,确认了就把映射补上、从这里去掉
        val unmapped = setOf("OpenDesign Go", "OpenCode Go")
        // 自建(本机地址)和自定义(空地址)不在内;映射表跟着预设清单走,漏了就失败
        val missing = ProviderPresets.all
            .filter { !it.selfHosted && it.baseUrl.isNotEmpty() }
            .filter { it.label !in unmapped }
            .filter { ProviderKeySites.forBaseUrl(it.baseUrl) == null }
            .map { it.label }
        assertEquals("以下预设缺官方 Key 申请页映射: $missing", emptyList<String>(), missing)
    }
}
