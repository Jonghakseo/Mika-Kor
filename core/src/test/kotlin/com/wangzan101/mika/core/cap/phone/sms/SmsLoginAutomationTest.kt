// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.phone.sms

import com.wangzan101.mika.core.tool.FakeScreen
import com.wangzan101.mika.core.screen.uistate.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

class SmsLoginAutomationTest {
    private val app = "com.example.login"
    private fun profile() = SmsLoginProfile(app, "a".repeat(64), "10690001", "示例服务", "00000007788", "7788",
        "$app:id/account", "$app:id/otp", "$app:id/send", "$app:id/login", "$app:id/logged", "欢迎回来", "$app:id/who")
    private class Device : SmsLoginDevice {
        val events = mutableListOf<String>()
        val secret = "246810".toCharArray()
        var allowed = true
        var received = true
        var prepared = true
        var afterFill: () -> Unit = {}
        var submitBlock: (suspend () -> Unit)? = null
        var outcome = SmsLoginOutcome.Pending
        var afterSubmit = SmsLoginOutcome.Verified
        var resumed = false
        override suspend fun prepare(): Boolean { events += "account"; return prepared }
        override suspend fun receive(request: suspend () -> Boolean): CharArray? {
            events += "listen"; if (!request() || !received) return null
            events += "receive"; return secret
        }
        override suspend fun request(): Boolean { events += "request"; return true }
        override suspend fun fill(code: CharArray): Boolean { events += "fill"; afterFill(); return true }
        override suspend fun submit(code: CharArray): Boolean { events += "submit"; submitBlock?.invoke(); outcome = afterSubmit; return true }
        override suspend fun outcome(code: CharArray): SmsLoginOutcome = outcome
        override fun resumeVerified(code: CharArray) { resumed = true; events += "verified" }
    }
    @Test fun configuredLoginRunsWithoutAnyConfirmationAndWipesCodeAfterVerifiedAccount() = runTest {
        val d = Device()
        assertEquals(SmsLoginStatus.LOGGED_IN, SmsLoginAutomation(d) { d.allowed }.run())
        assertEquals(listOf("account", "listen", "request", "receive", "fill", "submit", "verified"), d.events)
        assertTrue(d.secret.all { it == '\u0000' })
    }
    @Test fun appAutoSubmissionIsVerifiedWithoutASecondClick() = runTest {
        val d = Device().apply { afterFill = { outcome = SmsLoginOutcome.Verified } }
        assertEquals(SmsLoginStatus.LOGGED_IN, SmsLoginAutomation(d) { true }.run())
        assertFalse(d.events.contains("submit"))
    }
    @Test fun wrongMessageOrExpiredWindowNeverFillsOrSubmits() = runTest {
        val p = profile()
        val window = SmsLoginWindow(p.scope, 10_000)
        assertNull(window.accept(p.sender, "【其他服务】账户7788登录验证码246810", 11_000, 11_000))
        assertNull(window.accept(p.sender, "【示例服务】账户7799登录验证码246810", 11_000, 11_000))
        assertNull(window.accept(p.sender, "【示例服务】账户7788支付验证码246810", 11_000, 11_000))
        assertNull(window.accept(p.sender, "【示例服务】账户7788登录验证码246810", 9_000, 11_000))
        val d = Device().apply { received = false }
        assertEquals(SmsLoginStatus.NOT_FILLED, SmsLoginAutomation(d) { true }.run())
        assertFalse("fill" in d.events); assertFalse("submit" in d.events)
    }
    @Test fun disabledOrRevokedAfterFillCannotSubmitAndNeverResumesObservation() = runTest {
        val d = Device().apply { afterFill = { allowed = false } }
        assertEquals(SmsLoginStatus.REVOKED, SmsLoginAutomation(d) { d.allowed }.run())
        assertFalse("submit" in d.events); assertFalse(d.resumed)
        assertTrue(d.secret.all { it == '\u0000' })
        val disabled = Device()
        assertEquals(SmsLoginStatus.REVOKED, SmsLoginAutomation(disabled) { false }.run())
        assertTrue(disabled.events.isEmpty())
    }
    @Test fun cancellationDuringSubmissionWipesAndDoesNotClaimSuccess() = runTest {
        val d = Device().apply { submitBlock = { awaitCancellation() } }
        val job = launch { SmsLoginAutomation(d) { true }.run() }
        runCurrent(); job.cancelAndJoin()
        assertFalse(d.resumed); assertTrue(d.secret.all { it == '\u0000' })
        assertEquals(1, d.events.count { it == "submit" })
    }
    @Test fun failedAndUnverifiedLoginDoNotResumeOrRetry() = runTest {
        for ((outcome, expected) in listOf(SmsLoginOutcome.Rejected to SmsLoginStatus.LOGIN_FAILED,
            SmsLoginOutcome.Pending to SmsLoginStatus.LOGIN_UNVERIFIED, SmsLoginOutcome.Unsafe to SmsLoginStatus.LOGIN_UNVERIFIED)) {
            val d = Device().apply { afterSubmit = outcome }
            assertEquals(expected, SmsLoginAutomation(d) { true }.run())
            assertFalse(d.resumed); assertEquals(1, d.events.count { it == "submit" })
            assertTrue(d.secret.all { it == '\u0000' })
        }
    }
    private fun element(id: String, text: String) = UiElement("@e1", "TextView", text, 0, 0, emptyList(), "$app:id/$id", false, false, false)
    private fun landing() = ScreenSnapshot("p1", app, listOf(element("logged", "欢迎回来"), element("who", "尾号7788")), 1080, 2400)
    @Test fun successRequiresRegisteredLandingExactAccountAndNoResidualCode() {
        val p = profile(); val code = "246810".toCharArray(); val s = landing()
        assertTrue(p.valid)
        assertEquals(SmsLoginOutcome.Verified, SmsLoginEvidence.outcome(p, s, code))
        assertEquals(SmsLoginOutcome.Pending, SmsLoginEvidence.outcome(p, s.copy(elements = listOf(element("logged", "欢迎回来"), element("who", "尾号7799"))), code))
        for (text in listOf("246810", "2 4 6 8 1 0", "２４６８１０"))
            assertEquals(SmsLoginOutcome.Pending, SmsLoginEvidence.outcome(p, s.copy(elements = s.elements + element("toast", text)), code))
        assertEquals(SmsLoginOutcome.Pending, SmsLoginEvidence.outcome(p, s.copy(elements = s.elements + element("otp", "")), code))
        assertEquals(SmsLoginOutcome.Unsafe, SmsLoginEvidence.outcome(p, s.copy(packageName = "com.other"), code))
        assertEquals(SmsLoginOutcome.Unsafe, SmsLoginEvidence.outcome(p, s.copy(elements = s.elements + element("pay", "支付确认")), code))
    }
    @Test fun verifiedLoginRestoresTextButNeverExposesResidualCodeOrImages() = runTest {
        val raw = landing().copy(elements = landing().elements + element("toast", "7788 246810 2 4 6 8 1 0 ２４６８１０"))
        val screen = SmsPrivateScreen(object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = raw
            override suspend fun screenshotPng(): ByteArray = error("image must stay local")
        })
        screen.begin(); assertTrue(screen.snapshot().protected)
        screen.resumeVerified("246810".toCharArray())
        assertFalse(screen.privateLogin)
        val safe = screen.snapshot()
        assertEquals(app, safe.packageName)
        assertTrue(safe.elements.any { it.name == "欢迎回来" })
        assertFalse(safe.toString().contains("246810")); assertFalse(safe.toString().contains("2 4 6 8 1 0"))
        assertNull(screen.screenshotPng())
        screen.close()
    }

    /** 한국어 화면: 인증번호를 요청하는 버튼과 로그인 버튼의 이름, 그리고 거절·위험 화면의 문구. */
    @Test fun koreanButtonsAndResultScreens() {
        for (name in listOf("인증번호 받기", "인증번호 요청", "인증번호 전송", "인증 요청", "인증번호 재전송", "인증번호 다시 받기", "获取验证码", "Send code", "Resend"))
            assertTrue(name, SmsLoginEvidence.requestsCode(name))
        for (name in listOf("인증번호", "인증번호 입력", "인증번호 확인", "로그인", "확인", "휴대폰 번호"))
            assertFalse(name, SmsLoginEvidence.requestsCode(name))
        for (name in listOf("로그인", " 로그인 ", "登录", "Sign in", "log in")) assertTrue(name, SmsLoginEvidence.logsIn(name))
        for (name in listOf("로그인 유지", "간편 로그인", "로그인하기 전에", "회원가입", "다음", "확인")) assertFalse(name, SmsLoginEvidence.logsIn(name))
        val p = profile(); val code = "246810".toCharArray(); val s = landing()
        for (text in listOf("인증번호가 일치하지 않습니다", "인증번호가 올바르지 않아요", "인증번호가 만료되었습니다", "인증 시간이 초과되었습니다", "로그인에 실패했습니다"))
            assertEquals(text, SmsLoginOutcome.Rejected, SmsLoginEvidence.outcome(p, s.copy(elements = s.elements + element("toast", text)), code))
        for (text in listOf("결제 확인", "송금하기", "계좌 이체", "비밀번호 재설정", "비밀번호 변경", "비밀번호 찾기", "본인인증이 필요합니다", "추가 인증"))
            assertEquals(text, SmsLoginOutcome.Unsafe, SmsLoginEvidence.outcome(p, s.copy(elements = s.elements + element("more", text)), code))
        // 로그인한 뒤의 평범한 화면 글자는 그대로 성공이다
        assertEquals(SmsLoginOutcome.Verified, SmsLoginEvidence.outcome(p, s.copy(elements = s.elements + element("menu", "주문 내역")), code))
    }

    /**
     * 한국향 포크(5차 리뷰 반영): 인증번호를 넣은 직후에는 로그인 화면 자체를 놓고 판정한다. 한국 앱의 로그인 화면에는
     * 「비밀번호 찾기」「비밀번호 재설정」 링크나 「본인인증」 안내, 인증번호의 남은 시간 안내가 흔히 있다.
     * 그런 글자 때문에 로그인 버튼을 누르기도 전에 끝내면 안 된다.
     */
    @Test fun koreanLoginScreenWithItsUsualLinksAndHintsIsStillPending() {
        val p = profile(); val code = "246810".toCharArray()
        fun loginScreen(vararg extra: String) = ScreenSnapshot("p1", app,
            listOf(element("account", "010 0000 7788"), element("otp", "246810"), element("login", "로그인")) +
                extra.mapIndexed { i, text -> element("extra$i", text) }, 1080, 2400)
        assertEquals(SmsLoginOutcome.Pending, SmsLoginEvidence.outcome(p, loginScreen(), code))
        for (text in listOf("아이디 찾기", "비밀번호 찾기", "아이디/비밀번호 찾기", "비밀번호 재설정", "휴대폰 본인인증", "본인인증 후 이용할 수 있어요",
            "인증번호 만료 시간 3분", "인증번호 유효시간 02:59", "인증 시간 초과 시 재전송을 눌러 주세요", "로그인 실패 시 고객센터로 문의하세요"))
            assertEquals(text, SmsLoginOutcome.Pending, SmsLoginEvidence.outcome(p, loginScreen(text), code))
        // 돈이 움직이는 말은 로그인 화면에 있어도 위험으로 본다(원본이 「支付」「转账」을 다루는 것과 같다)
        for (text in listOf("결제를 계속하려면 로그인하세요", "송금하기", "계좌 이체"))
            assertEquals(text, SmsLoginOutcome.Unsafe, SmsLoginEvidence.outcome(p, loginScreen(text), code))
        // 로그인 버튼을 누른 뒤 같은 화면에 뜬 거절 문구는 거절이다
        for (text in listOf("인증번호가 일치하지 않습니다", "인증번호가 만료되었습니다", "인증 시간이 초과되었습니다", "로그인에 실패했습니다"))
            assertEquals(text, SmsLoginOutcome.Rejected, SmsLoginEvidence.outcome(p, loginScreen(text), code))
    }
}
