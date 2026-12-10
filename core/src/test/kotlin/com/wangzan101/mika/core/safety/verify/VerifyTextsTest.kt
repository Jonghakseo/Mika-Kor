package com.wangzan101.mika.core.safety.verify

import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelError
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.StopReason
import com.wangzan101.mika.core.model.ToolSpec
import com.wangzan101.mika.core.agent.FakeModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 답을 확인하는 단계에서 core가 스스로 만드는 문구([VerifyTexts]).
 * 앱이 화면 언어의 문구를 넣어 두면 검증기가 그것으로 사유를 적고, 넣지 않았으면 원본의 중국어다.
 */
class VerifyTextsTest {
    private val criteria = Criteria(listOf("回答包含当前电量百分比且来自屏幕"), "read", fallback = false)
    private val answer = "电量 86%\n依据: 「86%」"

    private fun reply(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)

    private fun evidence(fresh: String = "当前 App:com.android.settings\n电池\n86%\n正在充电", protected: Boolean = false) =
        Evidence(freshOf(fresh), null, ledgerOf(emptyList()), listOf("第1步 phone_launch_app(com.android.settings) 生效"), protected)

    @After fun uninstall() {
        VerifyTexts.localized = null
    }

    @Test fun withoutInstalledTextsTheWordingIsTheOriginalChinese() {
        assertEquals("正在核实结果", VerifyTexts.text(VerifyText.Checking))
        assertEquals("未确认:89、屏上没有价格", VerifyTexts.text(VerifyText.Unconfirmed(listOf("89", "屏上没有价格"))))
        assertEquals("结果页受系统防截屏保护,看不到画面,没法核实", VerifyTexts.text(VerifyText.Protected))
        assertEquals("核查超时", VerifyTexts.text(VerifyText.TimedOut))
        assertEquals("核查器的回复无法解析", VerifyTexts.text(VerifyText.Unparsed))
        assertEquals("核查器出错:boom", VerifyTexts.text(VerifyText.Error(IllegalStateException("boom"))))
        assertEquals("核查器出错:IllegalStateException", VerifyTexts.text(VerifyText.Error(IllegalStateException())))
        assertEquals(Verifier.NOT_EVERY_CRITERION, VerifyTexts.text(VerifyText.NotEveryCriterion))
        assertEquals(Verifier.FAIL_WITHOUT_REASON, VerifyTexts.text(VerifyText.FailWithoutReason))
        assertEquals(Verifier.FOLLOW_UP_UNCLEAR, VerifyTexts.text(VerifyText.FollowUpUnclear))
        assertEquals(Verifier.NOT_IN_READS, VerifyTexts.text(VerifyText.NotInReads))
        assertEquals(Verifier.TRUNCATED, VerifyTexts.text(VerifyText.Truncated))
    }

    /** 검증기가 사유를 붙이는 길마다, 넣어 둔 문구가 쓰이는지 본다. */
    @Test fun theVerifierWritesItsOwnReasonsWithTheInstalledTexts() = runTest {
        VerifyTexts.localized = { "L:$it" }

        val protected = Verifier(FakeModel(), null).verify("查余额", criteria, "余额 10 元\n依据: 「10 元」", evidence(fresh = "", protected = true))
        assertEquals("L:Protected", protected.reason)

        // 읽을 수 없는 답이 오면 JSON만 달라고 한 번 더 묻는다. 두 번 다 읽을 수 없어야 이 사유다
        val garbage = Verifier(FakeModel(reply("我觉得没问题"), repeatLast = true), null).verify("查电量", criteria, answer, evidence())
        assertEquals("L:Unparsed", garbage.reason)

        val failing = ModelError.Server(500)
        val error = Verifier(FakeModel(failing), null).verify("查电量", criteria, answer, evidence())
        assertEquals("L:${VerifyText.Error(failing)}", error.reason)

        val slow = object : ChatModel {
            override val capabilities = Capabilities(toolCalls = false, vision = false, contextTokens = 8_000, reasoning = false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                delay(Verifier.TIMEOUT_MS + 1_000)
                return reply("{}")
            }
        }
        assertEquals("L:TimedOut", Verifier(slow, null).verify("查电量", criteria, answer, evidence()).reason)

        val passWithoutChecks = """{"checks": [], "verdict": "pass", "reason": "都对"}"""
        assertEquals("L:NotEveryCriterion", Verifier(FakeModel(reply(passWithoutChecks)), null).verify("查电量", criteria, answer, evidence()).reason)

        val failWithoutReason = """{"checks": [{"criterion": "a", "status": "met", "quote": "86%"}], "verdict": "fail", "reason": ""}"""
        assertEquals("L:FailWithoutReason", Verifier(FakeModel(reply(failWithoutReason)), null).verify("查电量", criteria, answer, evidence()).reason)

        val fail = """{"checks": [{"criterion": "第二个呢", "status": "unmet", "quote": null}], "verdict": "fail", "reason": "屏上没有电量"}"""
        val followUp = Verifier(FakeModel(reply(fail)), null)
            .verify("第二个呢", Criteria(listOf("第二个呢"), "read", fallback = true), answer, evidence(), earlierGoals = listOf("查前两个视频的播放量"))
        assertEquals("L:FollowUpUnclear", followUp.reason)

        // 통과라고 했지만 인용한 글자가 읽은 화면에 없다
        val quoteOffScreen = """{"checks": [{"criterion": "c", "status": "met", "quote": "86%"}], "verdict": "pass", "reason": ""}"""
        val notInReads = Verifier(FakeModel(reply(quoteOffScreen)), null).verify("t", criteria, "好了\n依据:", evidence(fresh = "搜索"))
        assertEquals(Verdict.CannotVerify, notInReads.verdict)
        assertEquals("L:NotInReads", notInReads.reason)

        // 통과라고 했지만 답이 화면에서 잘린 글자(…으로 끝남)에 기대고 있다
        val jobs = Criteria(listOf("回答给出岗位要求"), "read", fallback = false)
        val passOnCutText = """{"checks": [{"criterion": "回答给出岗位要求", "status": "met", "quote": "Kotlin + Jetpack…"}], "verdict": "pass", "reason": "有"}"""
        val truncated = Verifier(FakeModel(reply(passOnCutText)), null).verify(
            "岗位要求是什么", jobs, "要求「Kotlin + Jetpack…」\n依据: 列表第一条「Kotlin + Jetpack…」",
            evidence(fresh = "当前 App:com.example.jobs\nAndroid 工程师 · Kotlin + Jetpack…\n薪资 25-40K"),
        )
        assertEquals(Verdict.CannotVerify, truncated.verdict)
        assertEquals("L:Truncated", truncated.reason)
    }

    /** 확인 모델이 직접 쓴 사유는 바꾸지 않는다. */
    @Test fun theCheckersOwnWordsAreKept() = runTest {
        VerifyTexts.localized = { "L:$it" }
        val fail = """{"checks": [{"criterion": "回答包含当前电量百分比且来自屏幕", "status": "unmet", "quote": null}], "verdict": "fail", "reason": "화면에 배터리 잔량이 없어요"}"""
        val v = Verifier(FakeModel(reply(fail)), null).verify("查电量", criteria, answer, evidence())
        assertEquals(Verdict.Fail, v.verdict)
        assertEquals("화면에 배터리 잔량이 없어요", v.reason)
        assertTrue(v.unmet.toString(), v.unmet.isNotEmpty())
    }
}
