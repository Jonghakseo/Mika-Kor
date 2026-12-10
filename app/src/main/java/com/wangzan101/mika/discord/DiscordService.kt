// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.discord

import com.wangzan101.mika.R
import com.wangzan101.mika.channel.ChannelKeepAliveService

/** Only keeps the long-lived Discord gateway connection alive; tasks still run in TaskService. For start/stop rules see [ChannelKeepAliveService]. */
class DiscordService : ChannelKeepAliveService() {
    override val channelId = DiscordChannel.ID
    override val notificationId = NOTIFICATION_ID
    override val turnOffAction = ACTION_TURN_OFF
    override val titleRes = R.string.discord_title
    override val bodyRes = R.string.discord_notif_body
    override val turnOffRes = R.string.discord_notif_turn_off

    companion object {
        const val ACTION_TURN_OFF = "com.wangzan101.mika.discord.TURN_OFF"
        /** Kept apart from McpService (30_001), ChatGptSignInService (30_002), WechatService (30_003) and TelegramService (30_004). */
        internal const val NOTIFICATION_ID = 30_005
    }
}
