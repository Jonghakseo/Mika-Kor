package com.wangzan101.mika.core.learn.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 한국향 포크: 기억에 저장하려는 내용에 사용자가 하지 않은 세부 정보가 끼어드는 것을 막는 장치([UserUtterances])가
 * 한국어 내용에서 지금 무엇을 잡고 무엇을 못 잡는지 적어 둔다. 장치의 코드는 바꾸지 않았다.
 */
class UserUtterancesKoreanTest {
    private fun said(vararg texts: String) = UserUtterances().apply { texts.forEach(::add) }

    /** 화면에서 옮겨 적은 주소·전화번호: 번지, 동·호수, 번호의 숫자가 사용자의 말에 없어서 걸린다. */
    @Test fun numbersTheUserNeverSaidAreCaught() {
        val u = said("내 주소랑 전화번호 기억해 줘")
        val address = u.unsupportedSpecifics("주소: 서울시 서초구 서초동 123-45 래미안 101동 1203호", "내 주소랑 전화번호 기억해 줘")
        assertTrue(address.toString(), address.containsAll(listOf("101", "1203")))
        assertEquals(listOf("01012345678"), u.unsupportedSpecifics("전화번호: 010-1234-5678", "내 주소랑 전화번호 기억해 줘"))
        // 영문 이름·아이디도 걸린다
        assertEquals(listOf("gildong.hong"), u.unsupportedSpecifics("카카오톡 아이디는 gildong.hong", "내 주소랑 전화번호 기억해 줘"))
    }

    /** 사용자가 직접 말한 것은 통과한다. */
    @Test fun whatTheUserSaidPasses() {
        val line = "내 주소는 서울시 서초구 서초동 123-45 래미안 101동 1203호야, 기억해 줘"
        assertTrue(said(line).unsupportedSpecifics("주소: 서울시 서초구 서초동 123-45 래미안 101동 1203호", line).isEmpty())
        assertTrue(said("내 번호 010-1234-5678 기억해").unsupportedSpecifics("전화번호: 010 1234 5678", "내 번호 010-1234-5678 기억해").isEmpty())
    }

    /**
     * 알려진 한계를 적어 둔 것이다(바람직한 동작이라는 뜻이 아니다). 숫자가 없는 한국어 지명과 이름은 세부 정보로 보지 않아서,
     * 사용자가 말하지 않았어도 통과한다. 지명 규칙은 한자 지명만 안다. 이 한계를 고치면 아래 단언을 뒤집는다.
     */
    @Test fun knownGapKoreanPlaceNamesWithoutNumbersAreNotCaught() {
        val u = said("내가 사는 곳 기억해 줘")
        assertTrue(u.unsupportedSpecifics("사용자는 서초동 래미안에 산다", "내가 사는 곳 기억해 줘").isEmpty())
        assertTrue(u.unsupportedSpecifics("사용자의 동생 이름은 홍길동", "내가 사는 곳 기억해 줘").isEmpty())
    }
}
