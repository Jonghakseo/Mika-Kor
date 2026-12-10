// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.slack

import com.wangzan101.mika.R
import com.wangzan101.mika.channel.ChannelKeepAliveService

/** Only keeps the Slack Socket Mode long connection alive; tasks still run in TaskService. For the start/stop rules see [ChannelKeepAliveService]. */
class SlackService : ChannelKeepAliveService() {
    override val channelId = SlackChannel.ID
    override val notificationId = NOTIFICATION_ID
    override val turnOffAction = ACTION_TURN_OFF
    override val titleRes = R.string.slack_title
    override val bodyRes = R.string.slack_notif_body
    override val turnOffRes = R.string.slack_notif_turn_off

    companion object {
        const val ACTION_TURN_OFF = "com.wangzan101.mika.slack.TURN_OFF"
        /** Kept apart from McpService (30_001), ChatGptSignInService (30_002), WechatService (30_003), TelegramService (30_004) and DiscordService (30_005). */
        internal const val NOTIFICATION_ID = 30_006
    }
}
