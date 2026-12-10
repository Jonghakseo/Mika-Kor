// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.uistate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LimitNoticeTest {
    private fun el(name: String, editable: Boolean = false) =
        UiElement("@e1", "text", name, 0, 0, listOf(0, 0, 999, 60), null, false, editable, false)
    private fun screen(vararg names: String, dialog: String? = null) = ScreenSnapshot("s", "www.example.com", names.map { el(it) }, 1080, 2400,
        web = WebInfo("https://www.example.com/", "t", "1", 200, dialog = dialog?.let { PageDialog(PageDialog.ALERT, it) }))

    @Test fun newShortLimitTextsAreFound() {
        val before = screen("职位详情", "立即沟通")
        for (t in listOf("今日沟通次数已用完", "您今天的打招呼次数已达上限，明天再来", "操作过于频繁，请稍后再试", "您已达到沟通上限", "超过每日投递上限",
            "You've reached your daily limit", "Too many requests. Try again tomorrow.")) {
            assertEquals(t, t, LimitNotice.find(before, screen("职位详情", "立即沟通", t)))
        }
        // Text in a page dialog counts too
        assertEquals("今日次数已用完", LimitNotice.find(before, screen("职位详情", dialog = "今日次数已用完")))
        // When the screen before the action can't be read, everything on screen counts as newly appeared
        assertEquals("次数已达上限", LimitNotice.find(null, screen("次数已达上限")))
    }

    @Test fun oldLongOrUnrelatedTextsAreNot() {
        val faq = screen("帮助中心", "沟通次数已达上限怎么办?")
        assertNull(LimitNotice.find(faq, screen("帮助中心", "沟通次数已达上限怎么办?", "展开")))
        assertNull(LimitNotice.find(null, screen("已发送", "网络错误，请稍后再试", "继续沟通")))
        assertNull(LimitNotice.find(null, screen("为什么每天的沟通次数有上限?" + "说明".repeat(80) + "已达上限")))
        // Text typed in an input field doesn't count
        assertNull(LimitNotice.find(null, ScreenSnapshot("s", "x", listOf(el("明天再来", editable = true)), 1080, 2400)))
        assertNull(LimitNotice.find(screen("a"), null))
    }

    @Test fun koreanLimitTexts() {
        val before = screen("채용 공고", "지원하기")
        for (t in listOf("일일 지원 한도를 초과했습니다", "오늘 보낼 수 있는 횟수를 모두 사용했습니다", "일일 메시지 제한에 도달했습니다",
            "요청이 너무 많습니다. 내일 다시 시도해 주세요", "커뮤니티 보호를 위해 일부 활동이 제한됩니다")) {
            assertEquals(t, t, LimitNotice.find(before, screen("채용 공고", "지원하기", t)))
        }
        // 통신 오류 안내, 메뉴 이름은 한도 안내가 아니다
        assertNull(LimitNotice.find(before, screen("채용 공고", "지원하기", "네트워크 오류입니다. 잠시 후 다시 시도해 주세요")))
        assertNull(LimitNotice.find(before, screen("채용 공고", "지원하기", "한도 초과 시 안내", "이체한도 변경", "한도 조회")))
        // 동작 전부터 있던 글은 아니다
        val faq = screen("고객센터", "지원 횟수를 초과했습니다 라고 나와요")
        assertNull(LimitNotice.find(faq, screen("고객센터", "지원 횟수를 초과했습니다 라고 나와요", "펼치기")))
    }

    /** 한도·횟수라는 말이 있어도 이미 다 썼다는 말이 아니면 한도 안내가 아니다. */
    @Test fun koreanDescriptionsOfLimitsAreNotNotices() {
        val before = screen("요금제")
        for (t in listOf("횟수 제한 없이 다 사용하세요", "한도 소진 시 자동충전", "횟수 제한 없이 모두 사용 가능")) {
            assertNull(t, LimitNotice.find(before, screen("요금제", t)))
        }
        assertEquals("이번 달 한도가 모두 소진되었습니다", LimitNotice.find(before, screen("요금제", "이번 달 한도가 모두 소진되었습니다")))
    }
}
