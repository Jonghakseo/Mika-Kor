// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings

import com.wangzan101.mika.core.model.OpenAiVideos
import com.wangzan101.mika.core.model.VideoBackends
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 한국향 포크: 원본의 동영상 백엔드 가운데 중국 서비스의 것(Seedance)은 뺐고 OpenAI의 것만 남아 있다.
 * 원본의 이 테스트는 Seedance로 "동영상을 만들 수 있는 서비스만 고르게 하고, 저장된 선택이 지금의 서비스와 맞는지 대조하는" 규칙을 봤다.
 * 같은 규칙을 OpenAI 백엔드로 보고, 뺀 백엔드로 저장해 둔 선택이 쓰이지 않는 것을 더 본다.
 */
class VideoSelectionTest {
    private val openAi = Provider("oa", "OpenAI", ProviderConfig.Kind.OpenAiResponses, "https://api.openai.com/v1")
    private val groq = Provider("gq", "Groq", ProviderConfig.Kind.OpenAiCompat, "https://api.groq.com/openai/v1")
    private val relay = Provider("relay", "Relay", ProviderConfig.Kind.OpenAiCompat, "https://relay.example.com/v1")
    private val openAiHttp = Provider("oa-http", "OpenAI http", ProviderConfig.Kind.OpenAiResponses, "http://api.openai.com/v1")
    private val ark = Provider("ark", "Ark", ProviderConfig.Kind.OpenAiCompat, "https://ark.cn-beijing.volces.com/api/v3")

    @Test fun onlyProvidersThatDeclareVideoGenerationAreOffered() {
        val offered = VideoProviders.compatible(listOf(groq, openAi, relay, openAiHttp, ark))
        assertEquals(listOf("oa"), offered.map { it.provider.id })
        assertEquals(OpenAiVideos, offered.single().backend)
    }

    // 동영상 API가 실제로 있는 프리셋만 안내한다. /v1로 끝나는 다른 「OpenAI 호환」 프리셋은 해당하지 않는다
    @Test fun onlyPresetsWithAVideoApiAreNamed() {
        assertEquals(listOf("OpenAI"), VideoProviders.presetLabels())
        assertTrue(VideoProviders.supported)
    }

    @Test fun aCompatibleChoiceResolvesWithTheModelsDeclaredCapabilities() {
        val selection = VideoProviders.resolve(VideoChoice("oa", " sora-2-pro ", OpenAiVideos.id), listOf(openAi))
        selection as VideoSelection.Ready
        assertEquals("sora-2-pro", selection.model)
        assertEquals(4..12, selection.capabilities.durations)
        assertTrue("1080p" in selection.capabilities.resolutions)
    }

    @Test fun aChoiceWithoutAModelIsNotReady() {
        val selection = VideoProviders.resolve(VideoChoice("oa", "  ", OpenAiVideos.id), listOf(openAi))
        assertEquals(VideoSelection.NoModel(VideoProvider(openAi, OpenAiVideos)), selection)
    }

    @Test fun aRemovedProviderMakesTheChoiceStale() {
        assertEquals(
            VideoSelection.Stale(VideoSelection.Reason.ProviderRemoved),
            VideoProviders.resolve(VideoChoice("gone", "m", OpenAiVideos.id), listOf(openAi)),
        )
    }

    @Test fun aProviderWhoseAddressChangedIsNoLongerUsed() {
        // 같은 서비스 ID인데 주소가 중계 서버로 바뀌었다: 동영상 요청을 그쪽으로 보내면 안 된다
        val moved = openAi.copy(baseUrl = "https://relay.example.com/v1")
        assertEquals(
            VideoSelection.Stale(VideoSelection.Reason.NoLongerCompatible),
            VideoProviders.resolve(VideoChoice("oa", "sora-2", OpenAiVideos.id), listOf(moved)),
        )
    }

    @Test fun aChoiceSavedForANonVideoProviderIsStale() {
        // 예전 설정 화면은 모든 서비스를 보여 줬으므로, 동영상을 만들지 못하는 서비스가 저장돼 있을 수 있다
        assertEquals(
            VideoSelection.Stale(VideoSelection.Reason.NoLongerCompatible),
            VideoProviders.resolve(VideoChoice("gq", "m", OpenAiVideos.id), listOf(groq)),
        )
    }

    /** 원본 앱에서 뺀 백엔드(Seedance)로 저장해 둔 선택은 남아 있어도 쓰이지 않는다: 작업에서 동영상 도구가 만들어지지 않는다. */
    @Test fun aChoiceSavedForTheRemovedBackendIsNeverUsed() {
        assertNull(VideoBackends.of("ark-seedance"))
        assertNull(VideoBackends.forBaseUrl(ark.baseUrl))
        assertEquals(emptyList<VideoProvider>(), VideoProviders.compatible(listOf(ark)))
        for (model in listOf("doubao-seedance-2-0-260128", "  ")) {
            assertEquals(
                VideoSelection.Stale(VideoSelection.Reason.NoLongerCompatible),
                VideoProviders.resolve(VideoChoice("ark", model, "ark-seedance"), listOf(ark, openAi)),
            )
        }
        // 뺀 백엔드의 이름으로 저장된 선택이 OpenAI 서비스를 가리켜도 쓰이지 않는다
        assertEquals(
            VideoSelection.Stale(VideoSelection.Reason.NoLongerCompatible),
            VideoProviders.resolve(VideoChoice("oa", "sora-2", "ark-seedance"), listOf(openAi)),
        )
        assertEquals(VideoSelection.None, VideoProviders.resolve(null, listOf(ark)))
    }
}
