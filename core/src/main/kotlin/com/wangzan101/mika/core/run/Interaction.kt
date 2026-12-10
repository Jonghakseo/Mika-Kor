// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.run

/** Questions are sent from AgentLoop and delivered by the current channel; answers still come back only through RunInbox. */
interface Interaction {
    suspend fun publish(ask: Delivery.Ask): DeliveryState
    fun resolved(askId: String)
}

/** Today the UI and notifications are shown by subscribing to app state, so publishing counts as visible. */
object LocalInteraction : Interaction {
    override suspend fun publish(ask: Delivery.Ask) = DeliveryState.Delivered
    override fun resolved(askId: String) = Unit
}

class ChannelInteraction(
    private val outbox: Outbox,
    private val channel: Channel,
    private val peer: ChannelPeer,
    /** The task that asks ([RunDeliveryIds]); with it, the channel can match the question to this task's other messages. */
    private val runKey: String? = null,
) : Interaction {
    override suspend fun publish(ask: Delivery.Ask): DeliveryState =
        outbox.deliver(channel, peer, if (runKey == null) ask else ask.copy(id = RunDeliveryIds.ask(runKey, ask.id))).state
    override fun resolved(askId: String) = Unit
}
