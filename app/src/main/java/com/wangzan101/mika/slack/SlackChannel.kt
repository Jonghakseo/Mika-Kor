// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.slack

import android.util.Log
import com.wangzan101.mika.channel.ChannelGroupMentions
import com.wangzan101.mika.channel.ChannelInbox
import com.wangzan101.mika.channel.ChannelPlaceholders
import com.wangzan101.mika.channel.PendingChannelMessage
import com.wangzan101.mika.core.agent.AttachmentLines
import com.wangzan101.mika.core.cap.slack.SLACK_MENTION
import com.wangzan101.mika.core.cap.slack.SlackApi
import com.wangzan101.mika.core.cap.slack.SlackMessage
import com.wangzan101.mika.core.run.Channel
import com.wangzan101.mika.core.run.ChannelInputSink
import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.core.run.Delivery
import com.wangzan101.mika.core.run.SendOutcome
import com.wangzan101.mika.core.run.sendOutcomeOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Slack channel: in DMs it only takes messages the owner sends in their DM with the app; in channels it only takes messages that @Mika (app_mention), and only when the group chat switch allows it
 * ([SlackStore.groups]). Inbox rules (question IDs, stop, images that can't be received) go through the shared [ChannelInbox], the same as WeChat, Telegram and Discord.
 */
class SlackChannel(
    private val api: SlackApi,
    private val store: SlackStore,
    private val images: SlackImages,
    private val imageDownloadLimit: () -> Long,
    private val imageFailureText: () -> String,
    activeAsk: (String) -> Delivery.Ask? = { null },
    reportImageFailure: (suspend (ChannelPeer, Delivery.Notice) -> Unit)? = null,
) : Channel {

    override val id: String = ID
    override val supportsImages: Boolean = true
    override val confirms: Boolean = false
    @Volatile private var sink: ChannelInputSink? = null
    private val inboxLock = Mutex()
    private val placeholders = ChannelPlaceholders<String>()
    private val inbox = ChannelInbox(ID, activeAsk) { peer, notice ->
        reportImageFailure?.invoke(peer, notice) ?: send(peer, notice)
    }

    override fun isAlive(peer: ChannelPeer): Boolean = store.accepts(peer)

    override fun start(sink: ChannelInputSink): AutoCloseable {
        this.sink = sink
        return AutoCloseable { if (this.sink === sink) this.sink = null }
    }

    override fun acknowledge(messageId: String) = store.acknowledge(messageId)

    override suspend fun send(peer: ChannelPeer, delivery: Delivery): SendOutcome {
        if (!store.accepts(peer)) return SendOutcome.Failed
        val account = store.current() ?: return SendOutcome.Failed

        return withContext(Dispatchers.IO) {
            try {
                val threadTs = peer.replyReference ?: store.lastThread(peer)
                when (delivery) {
                    is Delivery.Image -> {
                        if (!images.verify(peer, delivery)) {
                            Log.w(TAG, "Skipping unverified outbound Slack image: ${delivery.uri}")
                            return@withContext SendOutcome.Failed
                        }
                        // Reading the image locally failed: it was certainly not sent
                        val bytes = try { images.read(peer, delivery) } catch (e: CancellationException) { throw e }
                        catch (e: Exception) {
                            Log.w(TAG, "Failed to read outbound Slack image", e)
                            return@withContext SendOutcome.Failed
                        }
                        val fileName = delivery.name.ifBlank { delivery.uri.substringAfterLast('/') }.ifBlank { "image.jpg" }
                        // Lands in the same place as the text: images of a turn in a channel are also attached to the thread
                        api.uploadImage(account.botToken, targetOf(peer), bytes, fileName, threadTs = threadTs)
                    }

                    is Delivery.Result -> sendText(account, peer, delivery.text, threadTs)
                    is Delivery.Ask -> sendText(account, peer, delivery.text, threadTs)
                    is Delivery.Progress -> sendText(account, peer, delivery.text, threadTs)
                    is Delivery.Notice -> placeholders.sent(delivery, sendText(account, peer, delivery.text, threadTs))
                }
                placeholders.retire(delivery) { api.deleteMessage(account.botToken, targetOf(peer), it) }
                SendOutcome.Delivered
            } catch (e: Exception) {
                sendOutcomeOf(e).also { Log.w(TAG, "Slack delivery send $it", e) }
            }
        }
    }

    private suspend fun sendText(account: SlackAccount, peer: ChannelPeer, text: String, threadTs: String?): String? {
        val body = text.trim()
        if (body.isEmpty()) return null
        return api.postMessage(account.botToken, targetOf(peer), body, threadTs)
    }

    /** Which Slack conversation to send to: a turn in a group goes back to that channel (in the thread of the @Mika message), a private chat goes back to the DM. */
    private fun targetOf(peer: ChannelPeer): String = peer.group ?: peer.threadId

    /**
     * Who sent this message and where, and the task to do (in a channel, the part left after removing @Mika). A DM must be from the owner;
     * in a channel it must @ Mika, the switch must allow it, and it must carry something (a bare @ does not count). Null when none of this applies, and nothing is done for the message.
     */
    private fun addressed(message: SlackMessage, account: SlackAccount): Pair<ChannelPeer, String>? = when (message.channelType) {
        "im" -> ChannelPeer(ID, message.userId, message.channelId) to message.text.trim()
        SLACK_MENTION -> ChannelGroupMentions.extractUserIdMention(message.text, account.botUserId)
            ?.takeUnless { ChannelGroupMentions.isBareMention(it, hasAttachments = message.files.isNotEmpty(), quotesMessage = false) }
            ?.let { body ->
                val reply = message.threadTs?.takeIf { it.isNotBlank() } ?: message.ts.takeIf { it.isNotBlank() }
                store.groups.peer(ID, message.userId, message.channelId)?.copy(replyReference = reply)?.let { it to body }
            }
        else -> null
    }

    /** Only verify and persist to disk; the Socket acknowledges only after this returns successfully. Downloading and delivery are left to the inbox coroutine. */
    internal fun stageIncoming(message: SlackMessage, account: SlackAccount) {
        if (message.userId == account.botUserId) return
        val (peer, text) = addressed(message, account) ?: return
        if (store.current() != account || !store.accepts(peer)) return
        if (isPairingCommand(text)) return
        checkNotNull(sink) { "Slack inbox is not registered" }
        store.stage(SlackIncoming(message, inbox.inputAskId(peer.threadId)), peer, account)
    }

    /**
     * After reconnecting, catch up on owner messages missed while offline: fetch the DM history after the last received message, through the same entry point as live messages
     * ([stageIncoming]), deduplicated by ts. Only messages outside threads (Slack's history API does not include replies inside threads).
     */
    internal suspend fun catchUp(account: SlackAccount, after: String? = store.catchUpCursor()) {
        if (after == null) return
        for (message in api.historyAfter(account.botToken, account.dmChannelId, after)) stageIncoming(message, account)
    }

    /** After connecting, first redeliver unacknowledged messages, then handle events whose attachments haven't been downloaded yet; on a network switch the two inbox coroutines run one after the other. */
    internal suspend fun drainIncoming(account: SlackAccount, replayPending: Boolean = false) = inboxLock.withLock {
        val input = sink ?: return@withLock
        if (replayPending) {
            for (pending in store.pending()) {
                if (!current(account, input)) return@withLock
                if (store.accepts(pending.peer)) dispatch(pending, input)
                else store.acknowledge(pending.messageId)
            }
        }
        for (incoming in store.incoming()) {
            if (!current(account, input)) return@withLock
            finishIncoming(incoming, account, input)
        }
    }

    private suspend fun finishIncoming(incoming: SlackIncoming, account: SlackAccount, input: ChannelInputSink) {
        val message = incoming.message
        val (peer, text) = addressed(message, account)?.takeIf { store.accepts(it.first) } ?: run {
            store.discard(incoming, account)
            return
        }
        val askId = incoming.askId
        val hasImages = message.files.any { it.isImage() }
        val pending = if (inbox.isUnsupported(text, hasImages, otherAttachments = message.files.any { !it.isImage() })) {
            PendingChannelMessage(message.eventId, peer, inbox.unsupportedText(), noticeOnly = true)
        } else if (!hasImages) {
            PendingChannelMessage(
                message.eventId, peer, text,
                // Replying in a thread is like quoting that thread's message
                replyToAskId = inbox.textReplyTo(askId, text, quotesMessage = message.threadTs != null),
                requireMatchingAsk = false,
            )
        } else {
            try {
                val saved = images.saveIncoming(account.botToken, message, peer, imageDownloadLimit())
                if (saved.isEmpty()) throw IOException("No Slack image could be saved")
                if (askId != null && inbox.inputAskId(peer.threadId) != askId) {
                    // The question changed while receiving the images: this message is no longer the answer to that question; only acknowledge it
                    store.discard(incoming, account)
                    return
                }
                PendingChannelMessage(
                    message.eventId, peer, AttachmentLines.composeBytes(text, saved.map { it.workspacePath to it.bytes }),
                    replyToAskId = askId,
                    requireMatchingAsk = askId != null,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                PendingChannelMessage(message.eventId, peer, imageFailureText(), noticeOnly = true)
            }
        }
        if (current(account, input) && store.prepare(incoming, pending, account)) {
            dispatch(pending, input)
        }
    }

    private fun current(account: SlackAccount, input: ChannelInputSink): Boolean =
        sink === input && store.current() == account

    private suspend fun dispatch(pending: PendingChannelMessage, input: ChannelInputSink) =
        inbox.dispatch(pending, input, acknowledge = { store.acknowledge(pending.messageId) })

    private fun isPairingCommand(text: String): Boolean {
        val lower = text.trim().lowercase()
        return lower.startsWith("!pair ") || lower.startsWith("/pair ")
    }

    companion object {
        const val ID = "slack"
        private const val TAG = "SlackChannel"
    }
}
