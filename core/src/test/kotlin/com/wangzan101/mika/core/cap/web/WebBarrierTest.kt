// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.web

import com.wangzan101.mika.core.tool.execute
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.screen.uistate.ScreenDiagnosis
import com.wangzan101.mika.core.screen.uistate.ScreenFacts
import com.wangzan101.mika.core.screen.uistate.ScreenState
import com.wangzan101.mika.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.wangzan101.mika.core.assembly.toolDispatcher

class WebBarrierTest {
    private fun facts(
        texts: List<String> = listOf("商品列表", "加入购物车"),
        status: Int? = 200,
        frames: List<String> = emptyList(),
        host: String = "shop.example.com",
        password: Boolean = false,
    ) = WebFacts(
        ScreenFacts("shop.example.com", true, texts.size, false, emptyList(), texts, password),
        status, frames, host,
    )

    @Test fun status429WithTextIsRiskControl() {
        val c = WebBarrier.classify(facts(listOf("Too Many Requests", "请稍后再试"), 429))
        assertEquals(ScreenState.NEEDS_HUMAN, c.state); assertTrue(c.needsHuman)
        assertEquals("access_blocked", c.takeoverReason)
        assertEquals("access_blocked", WebBarrier.classify(facts(listOf("访问过于频繁,请稍后"), 503)).takeoverReason)
        assertEquals("access_blocked", WebBarrier.classify(facts(listOf("Access blocked"), 403)).takeoverReason)
    }

    @Test fun status403AloneIsNotRiskControl() {
        val c = WebBarrier.classify(facts(listOf("Forbidden"), 403))
        assertEquals(ScreenState.NORMAL, c.state); assertFalse(c.needsHuman)
        // Having such words while the status is normal does not count either
        assertEquals(ScreenState.NORMAL, WebBarrier.classify(facts(listOf("账号异常处理指南"), 200)).state)
    }

    @Test fun captchaFrameHostIsCaptcha() {
        for (u in listOf("https://www.google.com/recaptcha/api2/anchor?k=x", "https://www.recaptcha.net/recaptcha/api2/bframe",
                "https://newassets.hcaptcha.com/captcha/v1/x", "https://challenges.cloudflare.com/cdn-cgi/challenge-platform/x",
                "https://static.geetest.com/x", "https://client-api.arkoselabs.com/fc/x")) {
            val c = WebBarrier.classify(facts(frames = listOf("https://ads.example.net/slot", u)))
            assertEquals(u, "captcha", c.takeoverReason); assertTrue(c.needsHuman)
        }
        // Other frames on google.com (maps, video) do not count
        assertEquals(ScreenState.NORMAL, WebBarrier.classify(facts(frames = listOf("https://www.google.com/maps/embed?pb=1"))).state)
        assertEquals(ScreenState.NORMAL, WebBarrier.classify(facts(frames = listOf("https://player.video.example.org/v/1"))).state)
        // Same-origin frames do not count (only cross-origin ones are checked)
        assertEquals(ScreenState.NORMAL, WebBarrier.classify(facts(frames = listOf("https://hcaptcha.com/x"), host = "www.hcaptcha.com")).state)
        assertEquals("captcha", WebBarrier.classify(facts(listOf("请完成安全验证"))).takeoverReason)
    }

    @Test fun unsupportedBrowserNeedsNoHuman() {
        for (t in listOf("请在浏览器中打开", "当前浏览器不支持", "请下载 App 继续", "请下载App继续使用", "Your browser is not supported")) {
            val c = WebBarrier.classify(facts(listOf(t)))
            assertEquals(t, ScreenState.NORMAL, c.state); assertFalse(c.needsHuman)
            assertEquals(ScreenDiagnosis.UNSUPPORTED_BROWSER, c.takeoverReason)
            assertTrue(c.cause!!.contains("switch route"))
        }
        // Merely mentioning a browser or downloading the app does not count as a refusal
        for (t in listOf("Open in browser", "下载 App 领红包", "请下载 App")) assertEquals(t, null, WebBarrier.classify(facts(listOf(t))).takeoverReason)
    }

    @Test fun fallsBackToScreenDiagnosisForPasswordField() {
        val c = WebBarrier.classify(facts(listOf("登录", "用户名"), password = true))
        assertEquals(ScreenState.NEEDS_HUMAN, c.state); assertEquals("login", c.takeoverReason)
    }

    @Test fun screenDiagnosisNeedsHumanWinsFirst() {
        // A 429 rate-limit page that also has a password field: judged as sign-in first, by the same rules
        val c = WebBarrier.classify(facts(listOf("Too many requests"), 429, password = true))
        assertEquals("login", c.takeoverReason)
        assertEquals("captcha", WebBarrier.classify(facts(listOf("请完成安全验证", "请在浏览器中打开"))).takeoverReason)
    }

    @Test fun normalPageNormal() {
        val c = WebBarrier.classify(facts())
        assertEquals(ScreenState.NORMAL, c.state); assertFalse(c.needsHuman); assertNull(c.takeoverReason)
        assertEquals("shop.example.com", c.currentApp)
    }

    @Test fun riskControlInterstitialNeedsHuman() {
        for (t in listOf(
            listOf("安全提示", "当前网络环境存在异常，请稍后再试"),
            listOf("访问异常", "返回首页"),
            listOf("您的操作过于频繁"),
            listOf("安全提示", "请完成下方验证后继续访问"),
            listOf("Security check", "We need to verify this request"),
            listOf("Our systems have detected unusual traffic from your computer network"),
        )) {
            val c = WebBarrier.classify(facts(t))
            assertEquals("$t", ScreenState.NEEDS_HUMAN, c.state); assertTrue(c.needsHuman)
            assertTrue("$t", c.takeoverReason == "access_blocked" || c.takeoverReason == "captcha")
        }
        assertEquals("access_blocked", WebBarrier.classify(facts(listOf("安全提示", "访问存在异常"))).takeoverReason)
        // Only a title, no words about something being wrong: does not count
        assertEquals(ScreenState.NORMAL, WebBarrier.classify(facts(listOf("安全提示", "请勿向陌生人转账"))).state)
        // A page with a lot of text (an article about this kind of problem) does not count
        val article = listOf("网络环境异常怎么办") + List(60) { "第 $it 段正文,讲解常见原因和处理办法。" }
        assertEquals(ScreenState.NORMAL, WebBarrier.classify(facts(article)).state)
    }

    @Test fun apiRiskReadsTopLevelMessage() {
        assertEquals("您的环境存在异常", WebBarrier.apiRisk("""{"code":37,"message":"您的环境存在异常","zpData":{}}"""))
        assertEquals("Too Many Requests", WebBarrier.apiRisk("""{"error":"Too Many Requests"}"""))
        assertEquals("访问过于频繁", WebBarrier.apiRisk("""{"ret":1,"msg":"访问过于频繁"}"""))
        // Successful ones, non-JSON ones, and ones that only mention it in the data: none of them count
        assertNull(WebBarrier.apiRisk("""{"code":0,"message":"Success","data":{"list":[]}}"""))
        assertNull(WebBarrier.apiRisk("""{"code":0,"data":{"title":"访问异常排查指南"}}"""))
        assertNull(WebBarrier.apiRisk("<html>访问异常</html>"))
        assertNull(WebBarrier.apiRisk("[1,2]"))
        assertNull(WebBarrier.apiRisk(null))
    }

    @Test fun checkScreenHintsSwitchingRoute() = runTest {
        val web = FakeWebPort().apply { check = WebBarrier.classify(facts(listOf("请在浏览器中打开"))) }
        val t = toolDispatcher(FakeScreen(), web = web)
        t.execute(Part.ToolCall("c1", "web_navigate", """{"url":"https://shop.example.com/"}"""))
        val r = t.execute(Part.ToolCall("c2", "web_diagnose", "{}")).content
        assertEquals("unsupported_browser", r["takeoverReason"]!!.jsonPrimitive.content)
        assertEquals("false", r["needsHuman"]!!.jsonPrimitive.content)
        assertEquals("This site refuses this embedded browser. Switch route once: open the app if it is installed, otherwise end_not_done.", r["hint"]!!.jsonPrimitive.content)
    }

    @Test fun koreanRiskControlPages() {
        // 상태 코드와 함께 나오는 차단 문구
        assertEquals("access_blocked", WebBarrier.classify(facts(listOf("접근이 제한되었습니다"), 403)).takeoverReason)
        assertEquals("access_blocked", WebBarrier.classify(facts(listOf("요청이 너무 많습니다"), 429)).takeoverReason)
        // 점검·일시 오류 안내는 차단이 아니다
        assertEquals(ScreenState.NORMAL, WebBarrier.classify(facts(listOf("서비스 점검 중입니다", "잠시 후 다시 이용해 주세요"), 503)).state)
        // 상태가 정상이어도 글자가 적은 차단 안내 화면은 차단으로 본다
        for (t in listOf(
            listOf("비정상적인 접근이 감지되었습니다", "메인으로"),
            listOf("회원님의 네트워크에서 비정상적인 검색 요청이 감지되어 이용이 일시적으로 제한되었습니다"),
            listOf("보안 확인", "로봇이 아닌지 확인하고 있습니다"),
        )) {
            val c = WebBarrier.classify(facts(t))
            assertEquals("$t", ScreenState.NEEDS_HUMAN, c.state)
            assertTrue("$t", c.takeoverReason == "access_blocked" || c.takeoverReason == "captcha")
        }
        // 제목만 있고 차단을 뜻하는 말이 없으면 아니다
        assertEquals(ScreenState.NORMAL, WebBarrier.classify(facts(listOf("보안 알림", "모르는 사람에게 송금하지 마세요"))).state)
        // 글이 긴 화면(이런 문제를 설명하는 글)은 아니다
        val article = listOf("비정상적인 접근 오류가 뜰 때 해결 방법") + List(60) { "$it 번째 문단. 흔한 원인과 해결 방법을 설명합니다." }
        assertEquals(ScreenState.NORMAL, WebBarrier.classify(facts(article)).state)
    }

    @Test fun koreanUnsupportedBrowserAndApiRisk() {
        for (t in listOf("지원하지 않는 브라우저입니다", "이 콘텐츠는 앱에서만 이용 가능합니다", "앱에서만 확인할 수 있어요")) {
            val c = WebBarrier.classify(facts(listOf(t)))
            assertEquals(t, ScreenDiagnosis.UNSUPPORTED_BROWSER, c.takeoverReason); assertFalse(c.needsHuman)
        }
        // 앱을 권하는 배너는 거부가 아니다
        for (t in listOf("앱에서 열기", "앱 다운로드하고 쿠폰 받기", "앱으로 보기")) assertEquals(t, null, WebBarrier.classify(facts(listOf(t))).takeoverReason)
        assertEquals("비정상적인 접근입니다.", WebBarrier.apiRisk("""{"code":"E403","message":"비정상적인 접근입니다."}"""))
        assertNull(WebBarrier.apiRisk("""{"code":0,"message":"성공","data":{"title":"비정상적인 접근 안내"}}"""))
    }
}
