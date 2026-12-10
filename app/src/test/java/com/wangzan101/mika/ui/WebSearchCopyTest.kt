// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.ui

import com.wangzan101.mika.core.search.WebSearchProvider
import com.wangzan101.mika.i18n.ChineseTexts
import com.wangzan101.mika.i18n.ResFileTexts
import com.wangzan101.mika.i18n.UiText
import com.wangzan101.mika.settings.GroundingStatus
import com.wangzan101.mika.settings.WebSearchConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import com.wangzan101.mika.settings.ui.WebSearchCopy

class WebSearchCopyTest {
    @get:Rule val texts = ChineseTexts()

    @Test fun googleSearchCopyReflectsGroundingAvailabilityAndPricing() {
        val prev = UiText.source
        UiText.source = ResFileTexts.english
        try {
            assertEquals("Google Search", WebSearchCopy.name(WebSearchProvider.Google))
            val note = WebSearchCopy.note(WebSearchProvider.Google)
            assertTrue(note.contains("5,000 free grounded prompts/month"))
            assertTrue(note.contains("\$14/1,000 queries"))

            val withProvider = GroundingStatus(available = false, providerName = "LM Studio")
            assertTrue(
                WebSearchCopy.problem(
                    WebSearchProvider.Google,
                    WebSearchProvider.Problem.UnsupportedProvider,
                    withProvider,
                ).contains("LM Studio"),
            )

            val noModel = GroundingStatus(available = false, providerName = null)
            assertTrue(
                WebSearchCopy.problem(
                    WebSearchProvider.Google,
                    WebSearchProvider.Problem.UnsupportedProvider,
                    noModel,
                ).contains("Settings"),
            )

            assertEquals(
                "Unavailable",
                WebSearchCopy.value(
                    WebSearchConfig(
                        enabled = true,
                        provider = WebSearchProvider.Google,
                        grounding = withProvider,
                    ),
                ),
            )
            assertEquals(
                "Google Search",
                WebSearchCopy.value(
                    WebSearchConfig(
                        enabled = true,
                        provider = WebSearchProvider.Google,
                        grounding = GroundingStatus(available = true, providerName = "Gemini"),
                    ),
                ),
            )
        } finally {
            UiText.source = prev
        }
    }

    @Test fun naverCopyNamesTheServiceAndTheKeyFormat() {
        val prev = UiText.source
        UiText.source = ResFileTexts.english
        try {
            assertEquals("Naver", WebSearchCopy.name(WebSearchProvider.Naver))
            assertTrue(WebSearchCopy.note(WebSearchProvider.Naver).contains("ClientID:ClientSecret"))
            assertEquals("https://developers.naver.com/apps/#/register", WebSearchCopy.keyPage(WebSearchProvider.Naver))
            // 키가 꼭 있어야 하는 서비스의 라벨을 쓴다
            assertEquals(WebSearchCopy.keyLabel(WebSearchProvider.Exa), WebSearchCopy.keyLabel(WebSearchProvider.Naver))
            // Google에는 여전히 키 발급 주소가 없다
            assertEquals(null, WebSearchCopy.keyPage(WebSearchProvider.Google))
        } finally {
            UiText.source = prev
        }
    }
}
