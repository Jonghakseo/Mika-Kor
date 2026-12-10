// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings

import com.wangzan101.mika.core.model.chatgpt.ChatGptAuth
import com.wangzan101.mika.core.model.usage.AllowanceSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AllowanceRouteTest {
    @Test fun everyBuiltInConnectionHasAnAllowanceRouteOrLocalExplanation() {
        // 한국향 포크: 잔액을 직접 물어볼 수 있는 서비스는 OpenRouter만 남았다(원본의 중국 서비스 세 곳은 뺐다)
        val sources = mapOf("OpenRouter" to AllowanceSource.OpenRouter)
        for (preset in ProviderPresets.all.filter { it.baseUrl.isNotEmpty() }) {
            val route = AllowanceRoute.forProvider(Provider("p", preset.label, preset.kind, preset.baseUrl))
            assertEquals(preset.label, sources[preset.label], route.source)
            if (preset.selfHosted) assertTrue(preset.label, route.selfHosted)
            else assertNotNull(preset.label, route.dashboard)
        }
    }

    @Test fun openDesignGoOpensItsDashboardWithoutAnAutomaticKeyQuery() {
        val go = route("https://amr-link.open-design.ai/v1")
        assertEquals("https://open-design.ai/cloud/dashboard", go.dashboard)
        assertNull(go.source)
        assertEquals(AllowanceRoute(), route("https://amr-link.open-design.ai.example.test/v1"))
    }

    @Test fun onlyRecognizedOfficialAddressesCanUseTheSavedKey() {
        assertEquals(AllowanceSource.OpenRouter, route("https://openrouter.ai/api/v1/").source)
        for (url in listOf(
            "https://openrouter.ai.example.test/api/v1", "https://openrouter.ai/api/v1/other", "http://openrouter.ai/api/v1",
            "https://openrouter.ai:8443/api/v1", "https://proxy@openrouter.ai/api/v1", "https://openrouter.ai/api/v1?proxy=1",
            "https://openrouter.ai/api/v1#proxy", "https://openrouter.ai/proxy", "http://127.0.0.1:8080/v1",
        )) {
            assertEquals(url, AllowanceRoute(), route(url))
        }
        assertTrue(route("http://192.168.1.10:11434/v1", name = "Ollama").selfHosted)
    }

    /** 한국향 포크: 프리셋에서 뺀 서비스의 공식 주소를 사용자 지정으로 넣어도, 저장된 키로 잔액을 묻거나 사용량 페이지를 띄우지 않는다. */
    @Test fun removedProvidersHaveNoAllowanceRoute() {
        for (url in listOf("https://api.deepseek.com", "https://api.deepseek.com/v1", "https://api.moonshot.cn/v1", "https://api.siliconflow.cn/v1",
            "https://dashscope.aliyuncs.com/compatible-mode/v1", "https://ark.cn-beijing.volces.com/api/v3")) {
            assertEquals(url, AllowanceRoute(), route(url))
        }
    }

    @Test fun accountLoginSelectsTheCorrectUsagePageAndSharesOnlyTheOpenRouterKeyQuery() {
        val chatGpt = route("https://api.openai.com/v1", kind = ProviderConfig.Kind.ChatGpt)
        assertEquals(ChatGptAuth.USAGE_URL, chatGpt.dashboard)
        assertNull(chatGpt.source)
        assertNotEquals(chatGpt.dashboard, route("https://api.openai.com/v1").dashboard)

        val grok = route("https://api.x.ai/v1", kind = ProviderConfig.Kind.Xai)
        assertNull(grok.source)
        assertNotEquals(grok.dashboard, route("https://api.x.ai/v1").dashboard)

        val openRouter = Provider("p", "OpenRouter", ProviderConfig.Kind.OpenAiCompat, "https://openrouter.ai/api/v1")
        assertEquals(AllowanceRoute.forProvider(openRouter),
            AllowanceRoute.forProvider(openRouter.copy(signIn = ProviderStore.OPENROUTER_SIGN_IN)))
    }

    private fun route(url: String, name: String = "Example", kind: ProviderConfig.Kind = ProviderConfig.Kind.OpenAiCompat) =
        AllowanceRoute.forProvider(Provider("p", name, kind, url))
}
