// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.wechat

import com.wangzan101.mika.R
import com.wangzan101.mika.channel.ChannelKeepAliveService

/** Only keeps the WeChat long poll alive; task execution is still managed by TaskService. Start/stop rules: see [ChannelKeepAliveService]. */
class WechatService : ChannelKeepAliveService() {
    override val channelId = WechatChannel.ID
    override val notificationId = NOTIFICATION_ID
    override val turnOffAction = ACTION_TURN_OFF
    override val titleRes = R.string.wechat_notif_title
    override val bodyRes = R.string.wechat_notif_body
    override val turnOffRes = R.string.wechat_turn_off

    companion object {
        const val ACTION_TURN_OFF = "com.wangzan101.mika.wechat.TURN_OFF"
        /** Kept apart from the foreground notifications of [com.wangzan101.mika.mcp.McpService] (30_001) and [com.wangzan101.mika.settings.ChatGptSignInService] (30_002): they may be on at the same time. */
        internal const val NOTIFICATION_ID = 30_003
    }
}
