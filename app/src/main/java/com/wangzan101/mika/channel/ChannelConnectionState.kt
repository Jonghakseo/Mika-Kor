// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.channel

/** Connection state of a remote channel (WeChat, Telegram, Discord, Slack), maintained by [ChannelLinkRuntime]; the settings page shows it. */
sealed interface ChannelConnectionState {
    data object Off : ChannelConnectionState
    /** Not bound, or the credentials were revoked/invalidated: it must be bound again before messages can be received. */
    data object NeedsBinding : ChannelConnectionState
    data object Connecting : ChannelConnectionState
    data object Connected : ChannelConnectionState
    data class Failed(val message: String) : ChannelConnectionState
}
