package com.wangzan101.mika.cap.phone.a11y

import org.junit.Assert.assertEquals
import org.junit.Test

/** 화면 글자를 읽을 때 어느 인식 모델을 돌릴지: 한국어를 쓰는 기기인지, 중국어를 쓰는 기기인지로 정한다. */
class OcrScriptsTest {
    private fun pick(languages: List<String>, countries: List<String> = emptyList(), timeZone: String = "UTC") =
        OcrScripts.forDevice(languages, countries, timeZone)

    @Test fun koreanDeviceReadsHangulAndLatin() {
        assertEquals(listOf(OcrScript.Korean, OcrScript.Latin), pick(listOf("ko", "en"), listOf("KR", "US"), "Asia/Seoul"))
        // 언어만 한국어여도(해외 체류) 한국어를 읽는다
        assertEquals(listOf(OcrScript.Korean, OcrScript.Latin), pick(listOf("ko"), listOf("KR"), "America/New_York"))
    }

    /** 휴대폰 언어가 영어여도 한국에서 쓰면 화면의 글자는 한글이다: 지역이나 시간대로 안다. */
    @Test fun englishPhoneInKoreaStillReadsHangul() {
        assertEquals(listOf(OcrScript.Korean, OcrScript.Latin), pick(listOf("en"), listOf("KR")))
        assertEquals(listOf(OcrScript.Korean, OcrScript.Latin), pick(listOf("en"), listOf("US"), "Asia/Seoul"))
    }

    /** 한국어를 쓰지 않는 기기는 원본과 같다: 중국어와 라틴 두 모델. */
    @Test fun otherDevicesKeepTheUpstreamPair() {
        assertEquals(listOf(OcrScript.Chinese, OcrScript.Latin), pick(listOf("zh"), listOf("CN"), "Asia/Shanghai"))
        assertEquals(listOf(OcrScript.Chinese, OcrScript.Latin), pick(listOf("en"), listOf("US"), "America/New_York"))
        assertEquals(listOf(OcrScript.Chinese, OcrScript.Latin), pick(listOf("ja"), listOf("JP"), "Asia/Tokyo"))
        assertEquals(listOf(OcrScript.Chinese, OcrScript.Latin), pick(emptyList()))
    }

    /** 한국어와 중국어를 다 쓰는 기기에서만 세 모델을 돌린다. 한국어만 쓰는 기기에서 중국어 모델을 돌리면 한글 줄이 틀린 한자로 한 번 더 나온다. */
    @Test fun bothLanguagesRunBothModels() {
        assertEquals(listOf(OcrScript.Korean, OcrScript.Chinese, OcrScript.Latin), pick(listOf("ko", "zh")))
        assertEquals(listOf(OcrScript.Korean, OcrScript.Chinese, OcrScript.Latin), pick(listOf("zh"), listOf("CN"), "Asia/Seoul"))
    }

    @Test fun languageAndCountryCodesAreCaseInsensitive() {
        assertEquals(listOf(OcrScript.Korean, OcrScript.Latin), pick(listOf("KO")))
        assertEquals(listOf(OcrScript.Korean, OcrScript.Latin), pick(listOf("en"), listOf("kr")))
    }
}
