// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ModelFactsTest {
    // 한국향 포크: 원본은 이 테스트들을 중국 서비스의 항목으로 썼다. 그 항목을 내장 목록에서 빼면서 남은 서비스의 항목으로 바꿨다
    @Test fun fillsOnlyWhatTheListLeftOut() {
        // 내장 목록에는 이 모델이 이미지를 본다고 되어 있다. 서비스가 준 목록이 아니라고 했으면 그쪽을 따른다
        val filled = ModelFacts.fill("https://api.mistral.ai/v1/", ListedModel("mistral-large-latest", vision = false))
        assertEquals(1_048_576, filled.contextTokens)
        assertEquals(true, filled.toolCalls)
        // What the provider list states is taken from the list
        assertEquals(false, filled.vision)
    }

    /**
     * 내장 목록에서 뺀 서비스의 주소는 이제 아무것도 채우지 않는다(사용자 지정으로 넣어 쓰면 서비스가 준 목록만 쓴다).
     * 원본의 내장 목록에 있던 열한 묶음을 모두 보고, 모델 이름은 원본에서 그 묶음에 실제로 있던 것을 쓴다
     * (원래부터 없던 이름으로 보면 빼기 전에도 통과한다).
     */
    @Test fun removedProvidersAreNotFilledFromTheBundledCatalog() {
        val removed = listOf(
            "https://api.deepseek.com" to "deepseek-flash",
            "https://dashscope.aliyuncs.com/compatible-mode/v1" to "deepseek-r1",
            "https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1" to "deepseek-v4-flash-0731",
            "https://api.moonshot.cn/v1" to "kimi-k2.6",
            "https://open.bigmodel.cn/api/paas/v4" to "glm-4.5",
            "https://open.bigmodel.cn/api/coding/paas/v4" to "glm-4.5",
            "https://api.siliconflow.cn/v1" to "deepseek-ai/deepseek-ocr",
            "https://ark.cn-beijing.volces.com/api/v3" to "deepseek-v4-1-flash-260910",
            "https://api.minimax.cn/v1" to "minimax-m2",
            "https://api.stepfun.com/v1" to "step-3.5-flash",
            "https://tokenhub.tencentmaas.com/v1" to "deepseek-v4-pro",
        )
        val stillFilled = removed.filter { (url, id) ->
            val listed = ListedModel(id)
            ModelFacts.fill(url, listed) !== listed || ModelFacts.outputTokens(url, id) != null
        }
        assertEquals(emptyList<Pair<String, String>>(), stillFilled)
    }

    /** 내장 목록에 들어 있는 서비스는 남긴 아홉 곳뿐이다. 목록을 다시 만들 때 뺀 서비스가 돌아오면 여기서 걸린다. */
    @Test fun theBundledCatalogListsOnlyTheRemainingProviders() {
        val text = checkNotNull(javaClass.getResourceAsStream("/models/catalog.json")).use { it.readBytes().toString(Charsets.UTF_8) }
        val providers = Json.parseToJsonElement(text).jsonObject.getValue("providers").jsonObject.keys
        assertEquals(
            setOf(
                "https://api.anthropic.com", "https://api.cloudflare.com/client/v4/accounts/{account_id}/ai/v1",
                "https://api.groq.com/openai/v1", "https://api.mistral.ai/v1", "https://api.openai.com/v1", "https://api.x.ai/v1",
                "https://generativelanguage.googleapis.com", "https://opencode.ai/zen/go/v1", "https://openrouter.ai/api/v1",
            ),
            providers,
        )
    }

    @Test fun vendorPrefixAndUnknownModels() {
        assertEquals(1_000_000, ModelFacts.fill("https://api.anthropic.com", ListedModel("anthropic/claude-fable-5")).contextTokens)
        val unknown = ListedModel("not-a-real-model")
        assertSame(unknown, ModelFacts.fill("https://api.mistral.ai/v1", unknown))
        val elsewhere = ListedModel("mistral-large-latest")
        assertSame(elsewhere, ModelFacts.fill("https://example.com/v1", elsewhere))
    }
}
