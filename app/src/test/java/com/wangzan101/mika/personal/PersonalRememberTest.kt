package com.wangzan101.mika.personal

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Personal 화면의 기억 도구: 사용자가 기억하라고 분명히 말했을 때만 저장한다. 한국어 말씨도 알아본다. */
class PersonalRememberTest {
    @Test fun explicitRequestsInChineseEnglishAndKorean() {
        for (quote in listOf("记住我喜欢靠窗的座位", "帮我记一下这个地址", "Remember that I prefer window seats",
            "이거 기억해 줘", "창가 자리 좋아한다는 거 기억해 둬", "내 생일은 삼월이라고 기억해 주세요", "이 주소 저장해 줘", "잊지 마, 나는 고수를 못 먹어"))
            assertTrue(quote, personalAsksToRemember(quote))
    }

    @Test fun ordinaryTalkAndQuestionsAreNotRequests() {
        for (quote in listOf("창가 자리로 예매해 줘", "어제 뭐 했는지 기억나?", "그건 기억하지 마", "기억이 안 나네", "今天天气怎么样", "book a window seat"))
            assertFalse(quote, personalAsksToRemember(quote))
    }
}
