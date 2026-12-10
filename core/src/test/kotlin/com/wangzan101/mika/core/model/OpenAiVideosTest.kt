// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The declarations for the OpenAI video API (Videos API) checked against the official docs: seconds 4/8/12, size WIDTHxHEIGHT. */
class OpenAiVideosTest {
    @Test fun servesOnlyTheOfficialOpenAiAddress() {
        assertTrue(OpenAiVideos.serves("https://api.openai.com/v1"))
        assertTrue(OpenAiVideos.serves(" https://api.openai.com/v1/ "))
        // Most "OpenAI-compatible" addresses ending in /v1 have no /videos: not recognized
        assertFalse(OpenAiVideos.serves("https://relay.example.com/v1/"))
        assertFalse(OpenAiVideos.serves("https://api.moonshot.cn/v1"))
        assertFalse(OpenAiVideos.serves("https://api.openai.com.evil.example/v1"))
        assertFalse(OpenAiVideos.serves("http://api.openai.com/v1"))
        assertFalse(OpenAiVideos.serves("https://api.deepseek.com"))
        assertFalse(OpenAiVideos.serves("https://relay.example.com/api/v3"))
        assertFalse(OpenAiVideos.serves("not a url"))
        // 한국향 포크: 원본은 여기서 중국 서비스의 공식 주소가 그 서비스의 백엔드로 가는 것을 봤다. 그 백엔드를 뺐으므로 어느 백엔드에도 걸리지 않는다
        assertFalse(OpenAiVideos.serves("https://ark.cn-beijing.volces.com/api/v3"))
        assertNull(VideoBackends.forBaseUrl("https://ark.cn-beijing.volces.com/api/v3"))
        assertEquals(listOf(OpenAiVideos), VideoBackends.all)
        assertSame(OpenAiVideos, VideoBackends.of("openai-videos"))
    }

    @Test fun secondsSnapToTheDocumentedValues() {
        assertEquals(listOf(4, 4, 8, 8, 12, 12), listOf(1, 5, 6, 9, 10, 30).map(OpenAiVideos::seconds))
    }

    @Test fun sizesFollowAspectAndResolution() {
        assertEquals("1280x720", OpenAiVideos.size("16:9", "720p"))
        assertEquals("720x1280", OpenAiVideos.size("9:16", "720p"))
        assertEquals("1792x1024", OpenAiVideos.size("16:9", "1080p"))
        assertEquals(setOf("720p"), OpenAiVideos.capabilities("sora-2").resolutions)
        assertEquals(setOf("720p", "1080p"), OpenAiVideos.capabilities("sora-2-pro").resolutions)
        assertEquals(4..12, OpenAiVideos.capabilities("sora-2").durations)
    }
}
