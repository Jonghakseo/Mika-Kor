// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.a11y

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClickFallbackTest {
    private val w = 1080
    private val h = 2400

    @Test fun picksSmallestClickableTargetContainingPoint() {
        val card = ClickFallback.Candidate("card", 0, 200, 1080, 600, label = "Repository card")
        val star = ClickFallback.Candidate("star", 900, 240, 1040, 360, label = "Star")
        assertEquals("star", ClickFallback.pickTarget(960, 300, w, h, listOf(card, star)))
    }

    @Test fun rejectsLargeContainerScrollableAndWebView() {
        val fullScreen = ClickFallback.Candidate("root", 0, 0, 1080, 2200, label = "Container")
        val tallPane = ClickFallback.Candidate("tall", 0, 0, 500, 1300, label = "HalfHeight")
        val list = ClickFallback.Candidate("list", 0, 200, 1080, 500, scrollable = true)
        val web = ClickFallback.Candidate("web", 0, 200, 1080, 500, webView = true)
        assertNull(ClickFallback.pickTarget(200, 300, w, h, listOf(fullScreen, tallPane, list, web)))
    }

    @Test fun outwardButtonsAreNotRetriedOnSecondChannel() {
        assertTrue(ClickFallback.mayBeOutward("发送", null))
        assertTrue(ClickFallback.mayBeOutward("立即支付", null))
        assertTrue(ClickFallback.mayBeOutward("删除", null))
        assertTrue(ClickFallback.mayBeOutward("确认", null))
        assertTrue(ClickFallback.mayBeOutward("Submit", null))
        assertTrue(ClickFallback.mayBeOutward(null, "com.app:id/btn_send"))
        assertTrue(ClickFallback.mayBeOutward(null, "com.app:id/confirmButton"))

        assertFalse(ClickFallback.mayBeOutward("搜索", "com.github.android:id/search"))
        assertFalse(ClickFallback.mayBeOutward("Repositories", null))
        assertFalse(ClickFallback.mayBeOutward("设置", "com.app:id/settings_tab"))

        // 可点控件的名字长也照样认:点之前的不可逆判定不看总长,没名字的容器拿的是子节点的字连起来的
        assertTrue(ClickFallback.mayBeOutward("Send message to Alice Johnson", null))
        assertTrue(ClickFallback.mayBeOutward("立即支付 ¥1,299.00 (含运费¥12.00)", null))
        // 不可点的长正文不拦;开关词按包含比,长的不查
        assertFalse(ClickFallback.mayBeOutward("Post-processing runs on every frame before it is shown", null, clickable = false))
        assertFalse(ClickFallback.mayBeOutward("关注我们的公众号,每周推送最新的开源项目和工具教程", null))

        val sendBtn = ClickFallback.Candidate("send", 800, 2100, 1040, 2220, label = "发送")
        assertNull(ClickFallback.pickTarget(900, 2160, w, h, listOf(sendBtn)))
    }

    /** 开关类按钮点第二次会把刚打开的状态关回去(自绘图标在画面上又看不出变化),只能靠名字拦。 */
    @Test fun statefulTogglesAreNotRetriedOnSecondChannel() {
        assertTrue(ClickFallback.mayBeOutward("收藏", null))
        assertTrue(ClickFallback.mayBeOutward("已关注", null))
        assertTrue(ClickFallback.mayBeOutward("点赞(12)", null))
        assertTrue(ClickFallback.mayBeOutward("静音", null))
        assertTrue(ClickFallback.mayBeOutward("接听", null))
        assertTrue(ClickFallback.mayBeOutward("Follow", null))
        assertTrue(ClickFallback.mayBeOutward(null, "com.app:id/btn_follow"))
        assertTrue(ClickFallback.mayBeOutward(null, "com.app:id/likeButton"))

        assertFalse(ClickFallback.mayBeOutward("刷新", "com.app:id/refresh"))
        assertFalse(ClickFallback.mayBeOutward("Repositories", null))
    }

    @Test fun koreanConfirmAndToggleButtonsAreNotRetried() {
        for (label in listOf("확인", "완료", "허용", "동의", "네", "좋아요", "좋아요 12", "게시물 좋아요", "팔로우", "팔로잉", "구독", "구독중",
            "찜", "찜하기", "찜 (3)", "즐겨찾기", "음소거", "통화 종료")) {
            assertTrue(label, ClickFallback.mayBeOutward(label, null))
        }
    }

    @Test fun koreanOrdinaryLabelsAreRetried() {
        // 음식 이름의 찜, 메뉴 이름에 든 구독·확인, 문장은 개폐 버튼이 아니다
        for (label in listOf("안동찜닭", "갈비찜", "구독 혜택 안내", "확인 필요 항목", "새로고침", "설정", "더보기", "분위기가 좋아요라는 후기가 많아요")) {
            assertFalse(label, ClickFallback.mayBeOutward(label, null))
        }
    }
}
