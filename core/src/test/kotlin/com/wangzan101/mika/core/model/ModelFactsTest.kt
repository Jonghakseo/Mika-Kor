// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class ModelFactsTest {
    // 한국향 포크: 원본은 이 테스트들을 중국 서비스의 항목으로 썼다. 그 항목을 내장 목록에서 빼면서 남은 서비스의 항목으로 바꿨다
    @Test fun fillsOnlyWhatTheListLeftOut() {
        // 내장 목록에는 이 모델이 이미지를 본다고 되어 있다. 서비스가 준 목록이 아니라고 했으면 그쪽을 따른다
        val filled = ModelFacts.fill("https://api.mistral.ai/v1/", ListedModel("mistral-large-latest", vision = false))
        assertEquals(1_048_576, filled.contextTokens)
        assertEquals(true, filled.toolCalls)
        // 服务商列表说了的照用列表的
        assertEquals(false, filled.vision)
    }

    /** 내장 목록에서 뺀 서비스의 주소는 이제 아무것도 채우지 않는다(사용자 지정으로 넣어 쓰면 서비스가 준 목록만 쓴다). */
    @Test fun removedProvidersAreNotFilledFromTheBundledCatalog() {
        for (url in listOf("https://api.deepseek.com", "https://dashscope.aliyuncs.com/compatible-mode/v1", "https://ark.cn-beijing.volces.com/api/v3")) {
            val listed = ListedModel("deepseek-flash")
            assertSame(url, listed, ModelFacts.fill(url, listed))
            assertNull(url, ModelFacts.outputTokens(url, "deepseek-flash"))
        }
    }

    @Test fun vendorPrefixAndUnknownModels() {
        assertEquals(1_000_000, ModelFacts.fill("https://api.anthropic.com", ListedModel("anthropic/claude-fable-5")).contextTokens)
        val unknown = ListedModel("not-a-real-model")
        assertSame(unknown, ModelFacts.fill("https://api.mistral.ai/v1", unknown))
        val elsewhere = ListedModel("mistral-large-latest")
        assertSame(elsewhere, ModelFacts.fill("https://example.com/v1", elsewhere))
    }
}
