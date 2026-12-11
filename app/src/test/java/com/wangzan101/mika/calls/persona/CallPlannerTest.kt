// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.calls.persona

import com.wangzan101.mika.voice.cascade.PlannedTurn
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallPlannerTest {
    private val plan = """네, 여기 있습니다: {"purpose":"네, 다름이 아니라 금요일 저녁에 자리 예약하려고요.","replies":[
        {"id":"yes","when":"상대가 자리가 있다고 한다","say":"잘됐네요, 감사합니다! 안녕히 계세요."},
        {"id":"full","when":"상대가 자리가 다 찼다고 한다","say":"아, 그럼 일곱 시 반 이후는요?"}]}"""
    private val faq = """{"faq":[{"id":"diet","when":"상대가 못 먹는 음식이 있는지 묻는다","say":"못 먹는 음식은 없어요."}]}"""

    private fun planner(
        cfg: CallPersonaConfig = CallPersonaConfig(enabled = true, ownerName = "김 대표님"),
        chat: suspend (String, String) -> String? = { system, _ -> if ("상시 문답" in system) faq else plan },
        decide: suspend (Map<String, String>, String, Map<String, String>) -> Pair<String, Double>?,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        seen: MutableList<Map<String, String>> = mutableListOf(),
        states: MutableList<Map<String, String>> = mutableListOf(),
        users: MutableList<String> = mutableListOf(),
    ) = CallPlanner(cfg, "금요일 저녁 여섯 시 반, 세 명 예약", "On this kind of call the other party often asks about: food restrictions.",
        { system, user -> users += user; chat(system, user) },
        { state, intro, options -> seen += options; states += state; decide(state, intro, options) }, threshold = 0.85, dispatcher = dispatcher)

    @Test
    fun answeredOpeningPlaysThePreparedPurpose() = runTest {
        val p = planner(decide = { _, _, _ -> "go" to 0.95 }, dispatcher = StandardTestDispatcher(testScheduler))
        assertTrue(p.prep())
        p.said("안녕하세요, AI 전화 비서 Mika입니다. 지금 통화 가능하실까요?")
        assertEquals(PlannedTurn.Say("네, 다름이 아니라 금요일 저녁에 자리 예약하려고요."), p.turn("네, 말씀하세요"))
        p.close()
    }

    @Test
    fun planningInputsAndDecisionStateAreKorean() = runTest {
        val states = mutableListOf<Map<String, String>>()
        val users = mutableListOf<String>()
        val p = planner(decide = { _, _, _ -> "go" to 0.95 }, dispatcher = StandardTestDispatcher(testScheduler), states = states, users = users)
        p.prep()
        assertTrue(users.all { it.startsWith("작업:\n") && "김 대표님의 정보:\n" in it && "food restrictions" in it })
        p.said("안녕하세요")
        p.turn("여보세요")
        assertEquals(setOf("최근 대화", "상대가 방금 한 말"), states.last().keys)
        assertTrue("우리: 안녕하세요" in states.last().getValue("최근 대화"))
        assertTrue("상대: 여보세요" in states.last().getValue("최근 대화"))
        p.close()
    }

    @Test
    fun openingWithoutAPlanOrADoubtfulChoiceGoesLive() = runTest {
        val unprepared = planner(decide = { _, _, _ -> "go" to 0.99 }, dispatcher = StandardTestDispatcher(testScheduler))
        assertEquals(PlannedTurn.Live("네네, 알겠습니다."), unprepared.turn("여보세요"))
        val doubtful = planner(decide = { _, _, _ -> "go" to 0.6 }, dispatcher = StandardTestDispatcher(testScheduler))
        doubtful.prep()
        assertTrue(doubtful.turn("여보세요") is PlannedTurn.Live)
        unprepared.close(); doubtful.close()
    }

    @Test
    fun picksPreparedRepliesFaqAndKitLines() = runTest {
        var pick = "r_full"
        val seen = mutableListOf<Map<String, String>>()
        val p = planner(decide = { _, _, _ -> pick to 0.9 }, dispatcher = StandardTestDispatcher(testScheduler), seen = seen)
        p.prep()
        pick = "go"; p.turn("네, 말씀하세요")
        p.said("네, 다름이 아니라 금요일 저녁에 자리 예약하려고요.")
        pick = "r_full"
        assertEquals(PlannedTurn.Say("아, 그럼 일곱 시 반 이후는요?"), p.turn("여섯 시 반은 다 찼어요"))
        pick = "f_diet"
        assertEquals(PlannedTurn.Say("못 먹는 음식은 없어요."), p.turn("못 드시는 음식 있으세요?"))
        pick = "k_who"
        assertEquals(PlannedTurn.Say("저는 김 대표님의 AI 비서예요. 김 대표님 대신 전화드렸어요."), p.turn("어디세요?"))
        val options = seen.last()
        assertTrue(options.keys.containsAll(listOf("noise", "ack", "r_yes", "r_full", "f_diet", "k_hear", "k_wait", "k_who", "repeat", "ask", "other")))
        assertEquals("상대가 자리가 다 찼다고 한다", options["r_full"])
        p.close()
    }

    @Test
    fun quietLiveAndRepeatChoices() = runTest {
        var pick = "go"
        val p = planner(decide = { _, _, _ -> pick to 0.9 }, dispatcher = StandardTestDispatcher(testScheduler))
        p.prep()
        p.turn("네, 말씀하세요")
        p.said("네, 다름이 아니라 금요일 저녁에 자리 예약하려고요.")
        pick = "ack"; assertEquals(PlannedTurn.Quiet, p.turn("네"))
        pick = "noise"; assertEquals(PlannedTurn.Quiet, p.turn("엄마 TV 소리 좀 줄여 줘"))
        pick = "ask"; assertEquals(PlannedTurn.Live("음, 잠시만요."), p.turn("차 가지고 오세요?"))
        pick = "other"; assertEquals(PlannedTurn.Live("네네, 알겠습니다."), p.turn("저희 오늘 공사 중이에요"))
        pick = "repeat"; assertEquals(PlannedTurn.Say("네, 다름이 아니라 금요일 저녁에 자리 예약하려고요."), p.turn("네? 다시 말씀해 주세요"))
        p.close()
    }

    @Test
    fun focusOffLeavesOutTheNoiseOption() = runTest {
        val seen = mutableListOf<Map<String, String>>()
        val p = planner(CallPersonaConfig(enabled = true, focus = false), decide = { _, _, _ -> "other" to 0.9 },
            dispatcher = StandardTestDispatcher(testScheduler), seen = seen)
        p.turn("여보세요")
        p.turn("안녕하세요")
        assertFalse("noise" in seen.last())
        p.close()
    }

    @Test
    fun ownerLinesWithoutAnOwnerNameAreNotScripted() = runTest {
        val seen = mutableListOf<Map<String, String>>()
        val p = planner(CallPersonaConfig(enabled = true), decide = { _, _, _ -> "k_who" to 0.99 },
            dispatcher = StandardTestDispatcher(testScheduler), seen = seen)
        p.turn("여보세요")
        assertTrue(p.turn("누구세요?") is PlannedTurn.Live)
        assertFalse("k_who" in seen.last())
        p.close()
    }

    @Test
    fun slowDecisionGoesLive() = runTest {
        val p = planner(decide = { _, _, _ -> delay(10_000); "r_full" to 0.99 }, dispatcher = StandardTestDispatcher(testScheduler))
        p.prep()
        p.turn("여보세요")
        assertEquals(PlannedTurn.Live("네네, 알겠습니다."), p.turn("다 찼어요"))
        p.close()
    }

    @Test
    fun badPlanJsonKeepsTheCallLive() = runTest {
        val p = planner(chat = { _, _ -> "죄송하지만 쓸 수 없습니다" }, decide = { _, _, _ -> "go" to 0.99 },
            dispatcher = StandardTestDispatcher(testScheduler))
        assertFalse(p.prep())
        assertTrue(p.turn("여보세요") is PlannedTurn.Live)
        p.close()
    }

    @Test
    fun preparedLinesAreOfferedForSynthesis() = runTest {
        val p = planner(decide = { _, _, _ -> null }, dispatcher = StandardTestDispatcher(testScheduler))
        val offered = mutableListOf<String>()
        p.bind { offered += it }
        assertTrue("네네, 알겠습니다." in offered && "네네, 잘 들려요." in offered)
        p.prep()
        assertTrue(offered.containsAll(listOf("네, 다름이 아니라 금요일 저녁에 자리 예약하려고요.", "아, 그럼 일곱 시 반 이후는요?", "못 먹는 음식은 없어요.")))
        p.close()
    }

    @Test
    fun lineIdsAreSanitizedAndUnique() {
        val json = CallPlanner.parseJson("""{"replies":[{"id":"a b","when":"x","say":"1"},{"id":"a b","when":"y","say":"2"},{"id":"c","when":"","say":"3"}]}""")
        val lines = CallPlanner.lines(json?.get("replies"), "r_")
        assertEquals(listOf("r_a_b", "r_a_b_"), lines.map { it.id })
    }
}
