// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.channel

import com.wangzan101.mika.R
import com.wangzan101.mika.core.run.ChannelCommands
import com.wangzan101.mika.core.run.ChannelInput
import com.wangzan101.mika.core.run.ChannelInputSink
import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.core.run.Delivery
import com.wangzan101.mika.i18n.tr
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** A message recorded in a channel inbox but not yet acknowledged. The journals of all channels share this one record type. */
@Serializable
data class PendingChannelMessage(
    val messageId: String,
    val peer: ChannelPeer,
    val text: String,
    val replyToAskId: String? = null,
    /**
     * Only reply with a notice ([text] is the notice) and start no task: images not received, unsupported message type ([ChannelInbox.isUnsupported]).
     * A task must not start with a missing attachment. The journal keeps the old field name.
     */
    @SerialName("imageFailure") val noticeOnly: Boolean = false,
    /** Null identifies journal records written before image replies were marked explicitly. */
    val requireMatchingAsk: Boolean? = null,
)

/**
 * Common rules for receiving messages on remote channels; WeChat, Telegram and Discord all follow them:
 * - while a task is waiting for the user's answer, a new message carries that question's ID, so the gateway treats it as an answer and not as a new task;
 * - a bare "stop" that is not a quoted reply carries no ID, so it stops the whole thread;
 * - if the question changed between before and after receiving a message's images, the message is only acknowledged as received and not treated as an answer;
 * - a message whose images could not be received or whose type is unsupported ([isUnsupported]) only gets one [Delivery.Notice] reply and is then acknowledged, starting no task.
 *
 * Each channel hands a message here only after confirming it comes from the bound owner (or from a party in a group the group switches accept); other people's messages are still ignored in the channel.
 * In a group each sender has their own thread (see ChannelPeer.group); question IDs, stop and cancel apply only to that thread and can't touch anyone else's task.
 */
class ChannelInbox(
    private val channelId: String,
    private val activeAsk: (String) -> Delivery.Ask?,
    private val reportNotice: suspend (ChannelPeer, Delivery.Notice) -> Unit,
) {
    /** The ID of the question on this thread that is waiting for user input; confirmation questions do not count (remote channels do not do confirmations). */
    fun inputAskId(threadId: String): String? =
        activeAsk(threadId)?.takeIf { it.kind == Delivery.Ask.Kind.Input }?.askId

    /** The question ID a text-only message should carry. [quotesMessage]: whether the user quote-replied to some message. */
    fun textReplyTo(askId: String?, text: String, quotesMessage: Boolean): String? =
        askId.takeUnless { !quotesMessage && ChannelCommands.isStop(text) }

    /**
     * Messages Mika can't take: those with non-image attachments such as files, voice or video, or with neither text nor images (stickers, locations...).
     * [text] is the prompt body the channel assembled (including quotes); [hasImages] whether it has images; [otherAttachments] whether it has other attachments.
     */
    fun isUnsupported(text: String, hasImages: Boolean, otherAttachments: Boolean): Boolean =
        otherAttachments || (text.isBlank() && !hasImages)

    /** The line sent back to the owner for an unsupported message, in the app's current language. */
    fun unsupportedText(): String = tr(R.string.channel_unsupported_message)

    suspend fun dispatch(
        pending: PendingChannelMessage,
        sink: ChannelInputSink,
        acknowledge: () -> Unit,
        requireMatchingAsk: Boolean = pending.requireMatchingAsk ?: false,
    ) {
        if (pending.noticeOnly) {
            val notice = Delivery.Notice(
                "$channelId:notice:${pending.peer.threadId}:${pending.messageId}",
                pending.peer.threadId,
                pending.text,
            )
            reportNotice(pending.peer, notice)
            acknowledge()
        } else {
            sink.receive(ChannelInput.Text(pending.peer, pending.messageId, pending.text, pending.replyToAskId, requireMatchingAsk))
        }
    }
}
