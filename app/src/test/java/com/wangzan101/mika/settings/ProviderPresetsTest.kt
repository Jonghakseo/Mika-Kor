// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings

import com.wangzan101.mika.i18n.ChineseTexts
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.settings.ui.models.AddForm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ProviderPresetsTest {
    @get:Rule val texts = ChineseTexts()

    private fun preset(label: String) = ProviderPresets.all.single { it.label == label }

    /** Addresses and names are unique (presets are recognized by address); cloud ones all use https, plain http only for ones running on your own machine. */
    @Test fun urlsAreUniqueAndOnlySelfHostedUsePlainHttp() {
        val withUrl = ProviderPresets.all.filter { it.baseUrl.isNotEmpty() }
        assertEquals(withUrl.size, withUrl.map { it.baseUrl }.distinct().size)
        assertEquals(ProviderPresets.all.size, ProviderPresets.all.map { it.label }.distinct().size)
        withUrl.forEach { p ->
            if (p.selfHosted) assertTrue(p.label, p.baseUrl.startsWith("http://127.0.0.1:"))
            else assertTrue(p.label, p.baseUrl.startsWith("https://"))
            assertEquals(p, ProviderPresets.forBaseUrl(p.baseUrl))
        }
    }

    /** Self-run services: address editable, key optional, name still the preset's; cloud presets' address can't be edited and a key is required. */
    @Test fun selfHostedPresetsHaveEditableUrlAndOptionalKey() {
        val ollama = AddForm.of(preset("Ollama")).copy(baseUrl = "http://192.168.1.20:11434/v1")
        assertTrue(ollama.urlEditable)
        assertFalse(ollama.keyRequired)
        assertTrue("不填 Key 也能测试", ollama.canTest)
        assertEquals("Ollama", ollama.providerName)
        val openAi = AddForm.of(preset("OpenAI"))
        assertFalse(openAi.urlEditable)
        assertTrue(openAi.keyRequired)
        assertFalse(openAi.canTest)
        assertTrue(openAi.copy(apiKey = "sk").canTest)
    }

    /** A matching host name identifies the provider (path ignored); self-run services and unrecognized addresses don't count. */
    @Test fun presetByHost() {
        assertEquals("Gemini", ProviderPresets.forHost("https://generativelanguage.googleapis.com")?.label)
        assertEquals("Gemini", ProviderPresets.forHost(" https://generativelanguage.googleapis.com/v1beta/openai/ ")?.label)
        assertEquals("Anthropic", ProviderPresets.forHost("https://api.anthropic.com/v1")?.label)
        assertEquals("OpenAI", ProviderPresets.forHost("https://api.openai.com")?.label)
        assertEquals("Mistral", ProviderPresets.forHost("https://api.mistral.ai/v1/chat/completions")?.label)
        assertEquals("Groq", ProviderPresets.forHost("https://api.groq.com")?.label)
        assertNull(ProviderPresets.forHost("https://models.example.com/v1"))
        assertNull(ProviderPresets.forHost("http://127.0.0.1:11434/v1"))
        assertNull(ProviderPresets.forHost("not a url"))
        // Every preset that has an address and isn't self-run recognizes itself
        ProviderPresets.all.filter { it.baseUrl.isNotEmpty() && !it.selfHosted }.forEach {
            assertEquals(it.label, ProviderPresets.forHost(it.baseUrl)?.label)
        }
    }

    /**
     * 한국향 포크: 원본의 중국 서비스 프리셋은 뺐다. 목록에 남은 것이 무엇인지 고정해 두고,
     * 뺀 서비스의 주소가 프리셋으로 잡히지 않는지 본다. 그 주소들은 「사용자 지정」으로만 넣을 수 있다.
     */
    @Test fun chineseProvidersAreNotPresets() {
        assertEquals(
            listOf("OpenAI", "Anthropic", "Gemini", "OpenRouter", "xAI", "Mistral", "Groq", "Cloudflare Workers AI",
                "OpenDesign Go", "OpenCode Go", "Ollama", "LM Studio", ProviderPresets.custom.label),
            ProviderPresets.all.map { it.label },
        )
        assertEquals(14, REMOVED_PRESET_URLS.size)
        for (url in REMOVED_PRESET_URLS) {
            assertNull(url, ProviderPresets.forBaseUrl(url))
            assertNull(url, ProviderPresets.forHost(url))
        }
        // 프리셋 이름에 한자가 없다(「사용자 지정」의 내부 이름은 화면에 나오지 않는다)
        ProviderPresets.all.filter { it != ProviderPresets.custom }.forEach { p ->
            assertFalse(p.label, Regex("[\\u4e00-\\u9fff]").containsMatchIn(p.label))
        }
    }

    /** 추론 단계를 프리셋에 적어 둔 서비스는 지금 없다(원본에서는 DeepSeek 하나였다). 다시 적게 되면 ReasoningSettingsTest도 같이 본다. */
    @Test fun noPresetDeclaresReasoningLevels() {
        ProviderPresets.all.forEach { p -> assertEquals(p.label, emptyList<String>(), p.reasoningLevels) }
    }

    @Test fun openDesignGoUsesTheCompatibleEndpointAndRequiresTheUsersKey() {
        val go = preset("OpenDesign Go")
        assertEquals(ProviderConfig.Kind.OpenAiCompat, go.kind)
        assertEquals("https://amr-link.open-design.ai/v1", go.baseUrl)
        assertTrue(go.familyTokens.isEmpty())
        assertEquals(go, ProviderPresets.forHost("https://amr-link.open-design.ai/v1/models"))
        val form = AddForm.of(go)
        assertTrue(form.keyRequired)
        assertFalse(form.canTest)
        assertTrue(form.copy(apiKey = "test-key").canTest)
    }

    /** The Cloudflare Workers AI preset requires the user to replace {account_id}, the address is editable, and the actual endpoint can be matched by the template. */
    @Test fun cloudflarePresetRequiresAccountIdAndHasEditableUrl() {
        val cf = preset("Cloudflare Workers AI")
        assertEquals(ProviderConfig.Kind.OpenAiCompat, cf.kind)
        assertTrue(cf.capabilities.vision)
        assertTrue(cf.familyTokens.contains("llama-3.3"))
        assertTrue(cf.urlEditable)

        val form = AddForm.of(cf)
        assertTrue(cf.urlEditable)
        assertTrue(form.isCloudflare)
        assertFalse("Cloudflare 单独展示 Account ID 输入项，隐藏原始 URL 输入框", form.urlEditable)
        assertTrue(form.keyRequired)
        assertEquals(tr(com.wangzan101.mika.R.string.model_url_account_id), form.urlProblem)
        assertFalse(form.canTest)

        val filledForm = form.copy(
            baseUrl = "https://api.cloudflare.com/client/v4/accounts/test_account_id_123/ai/v1",
            apiKey = "test_key",
        )
        assertNull(filledForm.urlProblem)
        assertTrue(filledForm.canTest)

        assertEquals(cf, ProviderPresets.forBaseUrl("https://api.cloudflare.com/client/v4/accounts/test_account_id_123/ai/v1"))
        assertEquals(cf, ProviderPresets.forHost("https://api.cloudflare.com/client/v4/accounts/test_account_id_123/ai/v1"))
    }

    @Test fun forBaseUrlNormalizesHostCaseAndDefaultPortAndRejectsQueryOrFragment() {
        val go = preset("OpenCode Go")
        assertEquals(go, ProviderPresets.forBaseUrl("HTTPS://OPENCODE.AI:443/zen/go/v1/"))
        assertEquals("Mistral", ProviderPresets.forBaseUrl("https://api.mistral.ai/v1")?.label)
        assertNull(ProviderPresets.forBaseUrl("https://api.mistral.ai/v1?x=1"))
        assertNull(ProviderPresets.forBaseUrl("https://api.mistral.ai/v1#x"))
    }

    /**
     * 같은 호스트에 프리셋이 여럿이면 경로가 더 많이 겹치는 것을 고르고, 겹침이 같으면 목록의 앞쪽을 고른다.
     * 한국향 포크의 목록에는 호스트가 겹치는 프리셋이 없어서(원본에서는 뺀 서비스들이 그랬다) 가짜 목록으로 본다.
     */
    @Test fun presetsSharingAHostArePickedByPathOverlap() {
        fun preset(label: String, url: String, selfHosted: Boolean = false) =
            ProviderPreset(label, ProviderConfig.Kind.OpenAiCompat, url, ProviderPresets.custom.capabilities, selfHosted = selfHosted)
        val payg = preset("PayG", "https://shared.example/api/v3")
        val coding = preset("Coding", "https://shared.example/api/coding/v3")
        val plan = preset("Plan", "https://shared.example/api/plan/v3")
        val other = preset("Other", "https://other.example/v1")
        val presets = listOf(payg, coding, plan, other, preset("Local", "http://shared.example/v1", selfHosted = true), ProviderPresets.custom)
        assertEquals(coding, ProviderPresets.forHost("https://shared.example/api/coding/v3/", presets))
        assertEquals(plan, ProviderPresets.forHost("https://shared.example/api/plan/v3/chat/completions", presets))
        assertEquals(payg, ProviderPresets.forHost("https://shared.example/api/v3", presets))
        // 겹침이 같으면(루트 주소) 목록의 앞쪽
        assertEquals(payg, ProviderPresets.forHost("https://shared.example", presets))
        assertEquals(coding, ProviderPresets.forHost("https://shared.example", listOf(coding, payg, plan)))
        // 직접 띄운 서비스의 프리셋은 경로가 더 겹쳐도 고르지 않는다
        assertEquals(payg, ProviderPresets.forHost("https://shared.example/v1", presets))
        assertEquals(other, ProviderPresets.forHost("https://other.example/anything", presets))
        assertNull(ProviderPresets.forHost("https://unknown.example/api/v3", presets))
        // 앱의 프리셋 목록으로는 이 주소들이 잡히지 않는다
        assertNull(ProviderPresets.forHost("https://shared.example/api/v3"))
    }
}

/**
 * 한국향 포크: 원본의 프리셋 가운데 이 포크에서 뺀 14개의 주소. 프리셋, 키 발급 링크, 잔액 경로가 이 주소들을 알아보지 않는지 볼 때 같이 쓴다.
 */
internal val REMOVED_PRESET_URLS = listOf(
    "https://api.deepseek.com",
    "https://dashscope.aliyuncs.com/compatible-mode/v1",
    "https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1",
    "https://api.moonshot.cn/v1",
    "https://open.bigmodel.cn/api/paas/v4",
    "https://open.bigmodel.cn/api/coding/paas/v4",
    "https://api.siliconflow.cn/v1",
    "https://ark.cn-beijing.volces.com/api/v3",
    "https://ark.cn-beijing.volces.com/api/coding/v3",
    "https://ark.cn-beijing.volces.com/api/plan/v3",
    "https://api.minimax.cn/v1",
    "https://api.stepfun.com/v1",
    "https://tokenhub.tencentmaas.com/v1",
    "https://qianfan.baidubce.com/v2",
)
