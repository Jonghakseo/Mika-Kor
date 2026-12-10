package com.wangzan101.mika.memory.ui

import com.wangzan101.mika.core.learn.memory.TaskMemoryRecorder
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.i18n.ResFileTexts
import com.wangzan101.mika.i18n.UiText
import com.wangzan101.mika.i18n.UiTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * 기억 화면의 작업 요약 한 줄([TaskMemoryCopy]). 저장된 결론은 「결과 낱말：내용」 꼴이고 낱말은 core가 정해 둔 중국어다.
 * 화면에 낼 때 낱말을 화면 언어로 바꾼다. 낱말은 core의 기록기가 실제로 만든 것으로 넣어, 원본이 낱말을 바꾸면 여기서 드러나게 한다.
 */
class TaskMemoryCopyTest {
    private val han = Regex("[\\u4e00-\\u9fff]")

    private fun act(step: Int, kind: String, label: String, target: String? = null) =
        RunEvent.Activity(step * 100L, step, kind, label, target = target)

    /** 작업 하나를 기록기에 넣어 얻은 결론. [end]는 작업의 마지막 이벤트다. */
    private fun stored(end: RunEvent): String {
        val events: List<RunEvent> = listOf(act(1, "launch", "open", target = "com.coupang.mobile"), act(2, "click", "tap"), end)
        return TaskMemoryRecorder.record("쿠팡에서 휴지 주문", events, 0L, "id")!!.conclusion
    }

    private val judged = listOf("done", "partial", "not_possible")
    private val ended = listOf("succeeded", "unverified", "failed", "cancelled", "error")

    @Test fun koreanScreenShowsTheOutcomeWordInKorean() = withTexts(ResFileTexts.korean) {
        assertEquals("완료: 주문을 넣었어요", TaskMemoryCopy.conclusion(stored(RunEvent.OutcomeJudged(500L, "done", "주문을 넣었어요"))))
        assertEquals("일부만 완료: 결제는 하지 않았어요", TaskMemoryCopy.conclusion(stored(RunEvent.OutcomeJudged(500L, "partial", "결제는 하지 않았어요"))))
        assertEquals("완료: 59,800원이에요", TaskMemoryCopy.conclusion(stored(RunEvent.TaskEnded(500L, "succeeded", "59,800원이에요"))))
        assertEquals("완료, 확인은 못 했어요: 59,800원이에요", TaskMemoryCopy.conclusion(stored(RunEvent.TaskEnded(500L, "unverified", "59,800원이에요"))))
        assertEquals("취소됨", TaskMemoryCopy.conclusion(stored(RunEvent.TaskEnded(500L, "cancelled", ""))))
        // 결과 낱말 여덟 가지 모두: 한자가 남지 않는다
        for (outcome in judged) {
            val shown = TaskMemoryCopy.conclusion(stored(RunEvent.OutcomeJudged(500L, outcome, "사유")))
            assertFalse("$outcome: $shown", han.containsMatchIn(shown))
        }
        for (outcome in ended) {
            val shown = TaskMemoryCopy.conclusion(stored(RunEvent.TaskEnded(500L, outcome, "사유")))
            assertFalse("$outcome: $shown", han.containsMatchIn(shown))
        }
    }

    /** 낱말만 저장된 요약(알림을 읽은 작업은 내용을 남기지 않는다)과 낱말이 없는 요약. */
    @Test fun wordOnlyAndUnknownConclusions() = withTexts(ResFileTexts.korean) {
        assertEquals("완료", TaskMemoryCopy.conclusion(TaskMemoryRecorder.outcome(listOf(RunEvent.TaskEnded(1L, "succeeded", "답")))))
        assertEquals("끝내지 못했어요", TaskMemoryCopy.conclusion(TaskMemoryRecorder.outcome(listOf(RunEvent.OutcomeJudged(1L, "not_possible", "사유")))))
        // 정해 둔 낱말로 시작하지 않으면 저장된 그대로다
        assertEquals("메모: 완료", TaskMemoryCopy.conclusion("메모: 완료"))
        assertEquals("", TaskMemoryCopy.conclusion(""))
        // 내용에 같은 구분 글자가 또 있어도 첫 낱말만 바꾼다
        assertEquals("완료: 가격：59,800원", TaskMemoryCopy.conclusion("完成：가격：59,800원"))
    }

    /** 중국어 화면은 저장된 그대로다. */
    @Test fun chineseScreenShowsWhatIsStored() = withTexts(ResFileTexts.chinese) {
        for (outcome in ended) {
            val s = stored(RunEvent.TaskEnded(500L, outcome, "没找到按钮"))
            assertEquals(s, TaskMemoryCopy.conclusion(s))
        }
        assertEquals("失败：没找到按钮", TaskMemoryCopy.conclusion(stored(RunEvent.TaskEnded(500L, "failed", "没找到按钮"))))
    }

    private fun withTexts(texts: UiTexts, block: () -> Unit) {
        val previous = UiText.source
        UiText.source = texts
        try {
            block()
        } finally {
            UiText.source = previous
        }
    }
}
