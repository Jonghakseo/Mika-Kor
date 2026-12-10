// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.channel

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 显式「发我微信」意图闸门:中英两套模式都命中,否定句排除,长句不按字数窗口截断。 */
class ChannelOwnerRequestTest {
    @Test fun chineseExplicitSendMatches() {
        assertTrue(explicitOwnerChannelRequest("把今天的新闻摘要发到我的微信"))
        assertTrue(explicitOwnerChannelRequest("查一下快递进度,结果发我微信"))
    }

    @Test fun englishExplicitSendMatches() {
        assertTrue(explicitOwnerChannelRequest("summarize my emails and send the result to my WeChat"))
    }

    @Test fun longSentenceStillMatches() {
        assertTrue(explicitOwnerChannelRequest("把结果发到我的微信,顺便订个闹钟明早八点提醒我带上伞出门"))
    }

    @Test fun negatedRequestsDoNotMatch() {
        assertFalse(explicitOwnerChannelRequest("不要把结果推送到我的微信"))
        assertFalse(explicitOwnerChannelRequest("don't send anything to my wechat"))
    }

    @Test fun readingWechatIsNotSending() {
        assertFalse(explicitOwnerChannelRequest("帮我看看微信里有什么新消息"))
    }

    @Test fun unrelatedGoalDoesNotMatch() {
        assertFalse(explicitOwnerChannelRequest("今天天气怎么样"))
    }

    @Test fun everyBoundChannelNameCounts() {
        assertTrue(explicitOwnerChannelRequest("把结果发到我的 Telegram"))
        assertTrue(explicitOwnerChannelRequest("整理完推送到我的Slack"))
        assertTrue(explicitOwnerChannelRequest("send the summary to my Discord"))
        assertFalse(explicitOwnerChannelRequest("打开 Slack 看看有没有新消息"))
    }

    /** 한국어: 「내 텔레그램으로 보내 줘」처럼 내 채널을 가리키고 보내라는 말이 있어야 한다. */
    @Test fun koreanExplicitRequests() {
        for (goal in listOf(
            "오늘 뉴스 요약해서 내 텔레그램으로 보내 줘", "택배 조회하고 결과는 제 슬랙에 올려 주세요", "결과를 내 Telegram으로 전송해 줘",
            "정리 끝나면 나한테 디스코드로 보내 줘", "회의록 요약해서 제 위챗으로 전달해 주세요", "내 슬랙에 결과 남겨 줘",
        )) assertTrue(goal, explicitOwnerChannelRequest(goal))
    }

    /** 한국어의 부정은 동사 뒤에 붙는다(보내지 마). 내 채널이 아니거나 보내라는 말이 없으면 아니다. */
    @Test fun koreanNegationsAndOtherRequests() {
        for (goal in listOf(
            "결과를 내 텔레그램으로 보내지 마", "내 슬랙에는 안 보내도 돼", "내 텔레그램으로 보낼 필요 없어", "내 디스코드로는 전송하지 말고 여기서 알려 줘",
            // 내 채널로 보내라는 말이 아니다
            "엄마한테 텔레그램으로 사진 보내 줘", "텔레그램에 새 메시지 왔는지 봐 줘", "내 텔레그램 알림 꺼 줘", "내 텔레그램 메시지 읽고 알려 줘",
            "슬랙 열어서 안 읽은 메시지 요약해 줘", "오늘 날씨 알려 줘",
        )) assertFalse(goal, explicitOwnerChannelRequest(goal))
    }
}
