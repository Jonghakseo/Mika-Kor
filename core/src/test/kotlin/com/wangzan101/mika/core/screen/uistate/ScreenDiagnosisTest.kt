// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.uistate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenDiagnosisTest {
    private fun facts(
        hasWindow: Boolean = true, readable: Int = 10, changing: Boolean = false, black: List<Boolean> = listOf(false, false),
        texts: List<String> = listOf("设置", "WLAN"), password: Boolean = false,
    ) = ScreenFacts("com.x", hasWindow, readable, changing, black, texts, password)

    @Test fun normalScreen() {
        val c = ScreenDiagnosis.classify(facts())
        assertEquals(ScreenState.NORMAL, c.state); assertFalse(c.needsHuman)
    }

    @Test fun blankWithoutWindowOrElements() {
        assertEquals(ScreenState.BLANK, ScreenDiagnosis.classify(facts(hasWindow = false, readable = 0, black = emptyList())).state)
        val c = ScreenDiagnosis.classify(facts(readable = 0, texts = emptyList()))
        assertEquals(ScreenState.BLANK, c.state); assertFalse(c.needsHuman)
    }

    @Test fun unreadableWindowIsNotNoWindow() {
        val none = ScreenFacts(null, false, 0, false, emptyList(), emptyList(), false, anyWindow = false)
        assertEquals(ScreenDiagnosis.NO_WINDOW, ScreenDiagnosis.classify(none).cause)
        assertEquals(ScreenDiagnosis.UNREADABLE_WINDOW, ScreenDiagnosis.classify(none.copy(anyWindow = true)).cause)
    }

    @Test fun persistentBlackFramesAreUnavailableWithoutClaimingSecureWindow() {
        val readable = ScreenDiagnosis.classify(facts(black = listOf(true, true)))
        assertEquals(ScreenState.CAPTURE_UNAVAILABLE, readable.state)
        assertFalse("readable controls remain a usable fallback", readable.needsHuman)
        assertTrue(readable.cause.orEmpty().contains("cannot be distinguished"))

        val empty = ScreenDiagnosis.classify(facts(readable = 0, black = listOf(true, true), texts = emptyList()))
        assertEquals(ScreenState.CAPTURE_UNAVAILABLE, empty.state)
        assertTrue(empty.needsHuman)
        assertEquals(ScreenDiagnosis.DISPLAY_CAPTURE, empty.takeoverReason)
        assertEquals("payment", ScreenDiagnosis.classify(facts(black = listOf(true, true), texts = listOf("确认支付"))).takeoverReason)
        assertEquals("captcha", ScreenDiagnosis.classify(facts(black = listOf(true, true), texts = listOf("安全验证"))).takeoverReason)
        assertEquals("login", ScreenDiagnosis.classify(facts(black = listOf(true, true), password = true)).takeoverReason)
        // A black screen with no window is just blank
        assertEquals(ScreenState.BLANK, ScreenDiagnosis.classify(facts(hasWindow = false, readable = 0, black = listOf(true, true))).state)
        // When the root node can't be read but the system still has an app window/foreground task, it likewise must not fall back to "no app" or keep retrying.
        val unreadable = ScreenFacts(null, false, 0, false, listOf(true, true), emptyList(), false,
            anyWindow = true, foregroundApp = "com.x")
        val unavailable = ScreenDiagnosis.classify(unreadable)
        assertEquals(ScreenState.CAPTURE_UNAVAILABLE, unavailable.state)
        assertEquals("com.x", unavailable.currentApp)
        assertTrue(unavailable.needsHuman)
    }

    @Test fun oneBlackFrameIsNotPersistentCaptureFailure() {
        assertEquals(ScreenState.NORMAL, ScreenDiagnosis.classify(facts(black = listOf(true))).state)
        assertEquals(ScreenState.NORMAL, ScreenDiagnosis.classify(facts(black = listOf(false, true))).state)
    }

    @Test fun blackWhileChangingIsLoading() {
        val c = ScreenDiagnosis.classify(facts(changing = true, black = listOf(true, true)))
        assertEquals(ScreenState.LOADING, c.state); assertFalse(c.needsHuman)
    }

    @Test fun animationWithReadableContentIsUsable() {
        val c = ScreenDiagnosis.classify(facts(changing = true))
        assertEquals(ScreenState.NORMAL, c.state); assertFalse(c.needsHuman)
    }

    @Test fun changingWithoutReadableContentStillLoads() {
        assertEquals(ScreenState.LOADING, ScreenDiagnosis.classify(facts(changing = true, readable = 0)).state)
        assertEquals(ScreenState.LOADING, ScreenDiagnosis.classify(facts(changing = true, hasWindow = false)).state)
    }

    @Test fun animationDoesNotBypassHumanOnlyPages() {
        assertEquals(ScreenState.NEEDS_HUMAN, ScreenDiagnosis.classify(facts(changing = true, password = true)).state)
    }

    @Test fun humanOnlyPages() {
        assertEquals("captcha", ScreenDiagnosis.classify(facts(texts = listOf("请拖动滑块完成安全验证"))).takeoverReason)
        assertEquals("payment", ScreenDiagnosis.classify(facts(texts = listOf("请输入支付密码"))).takeoverReason)
        assertEquals("login", ScreenDiagnosis.classify(facts(password = true)).takeoverReason)
        assertEquals("login", ScreenDiagnosis.classify(facts(texts = listOf("手机号", "获取验证码"))).takeoverReason)
        assertTrue(ScreenDiagnosis.classify(facts(texts = listOf("Verify you are human"))).needsHuman)
        // The word "密码" (password) on an ordinary settings page doesn't count
        assertFalse(ScreenDiagnosis.classify(facts(texts = listOf("密码与安全", "隐私"))).needsHuman)
    }

    @Test fun koreanHumanOnlyPages() {
        fun reason(vararg texts: String) = ScreenDiagnosis.classify(facts(texts = texts.toList())).takeoverReason
        assertEquals("captcha", reason("자동입력 방지 문자를 입력해 주세요"))
        assertEquals("captcha", reason("보안문자 입력"))
        assertEquals("captcha", reason("로봇이 아닙니다."))
        assertEquals("payment", reason("총 결제금액", "12,300원 결제하기"))
        assertEquals("payment", reason("결제 비밀번호 6자리를 입력해 주세요"))
        assertEquals("login", reason("휴대폰 번호", "인증번호 받기"))
        assertEquals("login", reason("인증번호 입력", "인증번호 재전송"))
        assertEquals("결제하기", ScreenDiagnosis.paymentText(listOf("12,300원 결제하기")))
    }

    @Test fun koreanMenusStatusesAndMessageListsAreNormal() {
        fun normal(vararg texts: String) = assertEquals(texts.joinToString(), ScreenState.NORMAL, ScreenDiagnosis.classify(facts(texts = texts.toList())).state)
        // 메뉴와 상태: 결제라는 말이 있어도 결제 화면이 아니다
        normal("주문내역", "결제수단 관리", "결제 완료")
        // 문자 목록에 보이는 인증번호 문자는 사람에게 넘길 화면이 아니다
        normal("[Web발신] [네이버] 인증번호 [123456]를 입력해 주세요.")
        normal("보안 및 개인정보 보호", "비밀번호 변경", "문자 메시지")
        assertNull(ScreenDiagnosis.paymentText(listOf("결제수단", "결제내역", "결제 완료")))
    }
}
