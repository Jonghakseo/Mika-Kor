// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.wechat

import com.wangzan101.mika.settings.ChatGptSignInService
import org.junit.Assert.assertEquals
import org.junit.Test

class WechatNotificationIdTest {
    /** A notification posted later with the same ID replaces the earlier one: foreground services that can be running at the same time each use their own ID. */
    @Test fun foregroundServicesUseTheirOwnIds() {
        val ids = mapOf(
            "WechatService" to WechatService.NOTIFICATION_ID,
            "ChatGptSignInService" to ChatGptSignInService.NOTIFICATION_ID,
            "TelegramService" to com.wangzan101.mika.telegram.TelegramService.NOTIFICATION_ID,
            "DiscordService" to com.wangzan101.mika.discord.DiscordService.NOTIFICATION_ID,
            "SlackService" to com.wangzan101.mika.slack.SlackService.NOTIFICATION_ID,
        )
        assertEquals(ids.toString(), ids.size, ids.values.toSet().size)
    }
}
