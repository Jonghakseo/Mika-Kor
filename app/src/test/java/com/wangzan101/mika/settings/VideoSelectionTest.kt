// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings

import com.wangzan101.mika.core.model.VideoBackends
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 한국향 포크: 원본의 하나뿐이던 동영상 백엔드(중국 서비스의 것)를 빼서 지금은 등록된 백엔드가 없다.
 * 원본의 이 테스트는 그 백엔드로 "동영상을 만들 수 있는 서비스만 고르게 하고, 저장된 선택이 지금의 서비스와 맞는지 대조하는" 규칙을 봤다.
 * 지금은 어느 서비스도 동영상용으로 제시되지 않고, 예전에 저장된 선택이 쓰이지 않는다는 것만 볼 수 있다.
 * 백엔드를 다시 등록하면 원본의 테스트(호환되는 서비스만 제시, 모델별 능력, 모델을 비운 선택)를 되살려야 한다.
 */
class VideoSelectionTest {
    private val ark = Provider("ark", "Ark", ProviderConfig.Kind.OpenAiCompat, "https://ark.cn-beijing.volces.com/api/v3")
    private val openAi = Provider("oa", "OpenAI", ProviderConfig.Kind.OpenAiResponses, "https://api.openai.com/v1")
    private val gemini = Provider("gm", "Gemini", ProviderConfig.Kind.Gemini, "https://generativelanguage.googleapis.com")

    @Test fun noVideoBackendIsRegistered() {
        assertTrue(VideoBackends.all.isEmpty())
        assertFalse(VideoProviders.supported)
        assertEquals(null, VideoBackends.of("ark-seedance"))
        assertEquals(null, VideoBackends.forBaseUrl(ark.baseUrl))
    }

    /** 원본에서 동영상을 만들 수 있던 주소를 사용자 지정으로 넣어도, 다른 서비스와 마찬가지로 동영상용으로 제시되지 않는다. */
    @Test fun noProviderIsOfferedForVideo() {
        assertEquals(emptyList<VideoProvider>(), VideoProviders.compatible(listOf(ark, openAi, gemini)))
        assertEquals(emptyList<String>(), VideoProviders.presetLabels())
    }

    /** 원본 앱에서 저장해 둔 선택은 남아 있어도 쓰이지 않는다: 작업에서 동영상 도구가 만들어지지 않는다. */
    @Test fun aChoiceSavedByTheOriginalAppIsNeverUsed() {
        assertEquals(
            VideoSelection.Stale(VideoSelection.Reason.NoLongerCompatible),
            VideoProviders.resolve(VideoChoice("ark", "doubao-seedance-2-0-260128", "ark-seedance"), listOf(ark)),
        )
        assertEquals(
            VideoSelection.Stale(VideoSelection.Reason.NoLongerCompatible),
            VideoProviders.resolve(VideoChoice("ark", "  ", "ark-seedance"), listOf(ark)),
        )
        assertEquals(
            VideoSelection.Stale(VideoSelection.Reason.ProviderRemoved),
            VideoProviders.resolve(VideoChoice("gone", "m", "ark-seedance"), listOf(ark)),
        )
        assertEquals(VideoSelection.None, VideoProviders.resolve(null, listOf(ark)))
    }
}
