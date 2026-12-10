// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.run

import com.wangzan101.mika.core.action.ConfirmChoice
import kotlinx.serialization.Serializable

/**
 * One party in a channel. Direct message: [peerId] is the other party, and [threadId] is this conversation.
 * A turn where Mika is @-mentioned in a group: [group] is the id of the group (channel), where the reply goes; [peerId] is the speaker; [threadId] is split by "group + speaker",
 * so each person's tasks, questions and stops live in their own conversation, and other people's messages cannot answer, stop or cancel someone else's. [group] is null in direct messages.
 */
@Serializable
data class ChannelPeer(
    val channelId: String,
    val peerId: String,
    val threadId: String,
    val group: String? = null,
    /**
     * The reply position fixed when a group message triggers a task: the Slack message ts or the Discord original message id. It belongs only to this one reply and is not part of "who the other party is":
     * places that remember the party long-term and reuse it later (scheduled plans etc.) store [withoutReplyReference], otherwise every later reply would go back under that original message.
     */
    val replyReference: String? = null,
) {
    /** Keeps only "who the other party is and in which conversation": used to remember this party long-term, or to compare whether two are the same party. */
    fun withoutReplyReference(): ChannelPeer = if (replyReference == null) this else copy(replyReference = null)
}

sealed interface Delivery {
    val id: String
    val threadId: String

    data class Ask(
        override val id: String, override val threadId: String, val askId: String,
        val kind: Kind, val text: String,
    ) : Delivery {
        enum class Kind { Input, Confirm, Takeover }
    }

    data class Result(
        override val id: String, override val threadId: String, val text: String,
        val restored: Boolean = false, val title: String = "Mika 任务结果",
    ) : Delivery
    /** A file explicitly exported by this task; hosts resolve the opaque URI, never a model-supplied path. */
    data class Image(
        override val id: String, override val threadId: String,
        val uri: String, val name: String, val size: Long, val sha256: String? = null,
    ) : Delivery
    data class Progress(override val id: String, override val threadId: String, val text: String) : Delivery
    data class Notice(override val id: String, override val threadId: String, val text: String) : Delivery
}

/**
 * Delivery IDs that belong to a task: registration acknowledgement `accepted:<task>`, result `result:<task>` (`condition:<task>` when the condition was not met),
 * questions in the channel `ask:<task>:<number>`. Channels use them to match several messages of the same task, instead of guessing by conversation.
 */
object RunDeliveryIds {
    fun accepted(runKey: String) = "accepted:$runKey"
    fun result(runKey: String) = "result:$runKey"
    fun condition(runKey: String) = "condition:$runKey"
    fun ask(runKey: String, id: String) = "ask:$runKey:$id"

    /** The ID of the task this delivery belongs to; null when it doesn't belong to a task (or the ID is not in one of the forms above). */
    fun runKey(delivery: Delivery): String? {
        val prefixes = when (delivery) {
            is Delivery.Notice -> listOf("accepted:")
            is Delivery.Result -> listOf("result:", "condition:")
            is Delivery.Ask -> listOf("ask:")
            is Delivery.Image, is Delivery.Progress -> return null
        }
        val prefix = prefixes.firstOrNull { delivery.id.startsWith(it) } ?: return null
        return delivery.id.removePrefix(prefix).substringBefore(':').ifEmpty { null }
    }

    /** Registration acknowledgement (the task's "Thinking" placeholder). */
    fun isAccepted(delivery: Delivery) = delivery is Delivery.Notice && runKey(delivery) != null
}

sealed interface ChannelInput {
    val peer: ChannelPeer
    data class Text(
        override val peer: ChannelPeer, val messageId: String, val text: String, val replyToAskId: String? = null,
        val requireMatchingAsk: Boolean = false,
    ) : ChannelInput
    data class Confirm(override val peer: ChannelPeer, val askId: String, val choice: ConfirmChoice) : ChannelInput
    data class Stop(override val peer: ChannelPeer, val runId: RunId) : ChannelInput
}

fun interface ChannelInputSink { suspend fun receive(input: ChannelInput) }

enum class SendOutcome { Delivered, Failed, Uncertain }

/** The channel's server explicitly said "not accepted" (API error, authentication failure): the message definitely was not sent. Each channel's API exceptions implement this. */
interface ChannelRejection

/**
 * Which outcome an exception thrown while sending counts as, shared by all channels: an explicit server rejection ([ChannelRejection]) is a failure;
 * other IO exceptions (network down, timeout, error reading the response, unexpected HTTP status) can't tell whether the other side got it, so they are uncertain; the rest (local errors) are failures.
 * Cancellation is rethrown as usual.
 */
fun sendOutcomeOf(e: Throwable): SendOutcome = when (e) {
    is kotlinx.coroutines.CancellationException -> throw e
    is ChannelRejection -> SendOutcome.Failed
    is java.io.IOException -> SendOutcome.Uncertain
    else -> SendOutcome.Failed
}

/** The channel handles sending and receiving; it does not decide who the owner is or who can approve. */
interface Channel {
    val id: String
    val supportsImages: Boolean get() = false
    /** Can answer payment confirmations in this channel (only payments are asked about, and approval happens only on the phone). */
    val confirms: Boolean
    fun isAlive(peer: ChannelPeer): Boolean = true
    fun start(sink: ChannelInputSink): AutoCloseable
    /** Acknowledge after the inbound message has been persisted as a task; channels without a pending ledger need not implement it. */
    fun acknowledge(messageId: String) = Unit
    suspend fun send(peer: ChannelPeer, delivery: Delivery): SendOutcome
}

/** Pairing is not ownership; only a bound peer can send messages to a Run. */
interface OwnerIdentity {
    fun isOwner(peer: ChannelPeer): Boolean
}

class MemoryOwnerIdentity : OwnerIdentity {
    private val owners = mutableSetOf<Pair<String, String>>()
    @Synchronized fun bind(peer: ChannelPeer) { owners += peer.channelId to peer.peerId }
    @Synchronized fun unbind(peer: ChannelPeer) { owners -= peer.channelId to peer.peerId }
    @Synchronized override fun isOwner(peer: ChannelPeer): Boolean = peer.channelId to peer.peerId in owners
}
