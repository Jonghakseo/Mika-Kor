package com.wangzan101.mika.cap.phone.a11y

/** 화면 글자를 읽는 인식 모델. 셋 다 APK에 들어 있고 기기에서 돈다. */
internal enum class OcrScript { Korean, Chinese, Latin }

/**
 * 한 번 읽을 때 돌릴 인식 모델을 고른다(한국향 포크에서 추가).
 *
 * 원본은 언제나 중국어와 라틴 두 모델을 돌린다. 중국어 모델은 한글을 읽지 못해서 한국어 화면의 글자가 나오지 않거나 틀린 한자로 나온다.
 * 여기서는 한국어를 쓰는 기기에서 한국어와 라틴을 돌린다. 한국어 모델과 중국어 모델을 함께 돌리면 서로 상대 글자를 틀리게 읽은 줄이
 * 한 번씩 더 나오므로, 중국어 모델은 중국어도 쓰는 기기에서만 더한다. 한국어를 쓰지 않는 기기는 원본과 같다.
 */
internal object OcrScripts {
    private const val KOREA_TIME_ZONE = "Asia/Seoul"

    /**
     * [languages]는 기기와 앱에 설정된 언어 코드(ko, en, zh…), [countries]는 그 언어들의 지역 코드(KR, US…), [timeZone]은 기기의 시간대다.
     * 휴대폰 언어가 영어여도 한국에서 쓰면 화면의 글자는 한글이라서, 지역이 한국이거나 시간대가 서울이면 한국어를 쓰는 기기로 본다.
     */
    fun forDevice(languages: Collection<String>, countries: Collection<String>, timeZone: String): List<OcrScript> {
        val korean = languages.any { it.equals("ko", ignoreCase = true) } || countries.any { it.equals("KR", ignoreCase = true) } ||
            timeZone == KOREA_TIME_ZONE
        val chinese = languages.any { it.equals("zh", ignoreCase = true) } || !korean
        return listOfNotNull(OcrScript.Korean.takeIf { korean }, OcrScript.Chinese.takeIf { chinese }, OcrScript.Latin)
    }
}
