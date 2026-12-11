// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.telegram

import android.util.Log
import com.wangzan101.mika.channel.ChannelGroupMentions
import com.wangzan101.mika.channel.ChannelInbox
import com.wangzan101.mika.channel.ChannelPlaceholders
import com.wangzan101.mika.core.agent.AttachmentLines
import com.wangzan101.mika.core.cap.telegram.TelegramAccount
import com.wangzan101.mika.core.cap.telegram.TelegramApi
import com.wangzan101.mika.core.cap.telegram.TelegramMessage
import com.wangzan101.mika.core.cap.telegram.TelegramUpdate
import com.wangzan101.mika.core.run.Channel
import com.wangzan101.mika.core.run.ChannelInputSink
import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.core.run.Delivery
import com.wangzan101.mika.core.run.SendOutcome
import com.wangzan101.mika.core.run.sendOutcomeOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Telegram Bot API channel adapter implementing [Channel]. Private chats accept only the paired owner;
 * groups accept messages that @mention (or reply to) the bot when the group switches allow it
 * ([TelegramStore.groups]). Supports image send/receive + quoted replies, and delegates routing
 * and task execution to the shared [com.wangzan101.mika.core.run.ChannelGateway].
 */
class TelegramChannel(
    private val store: TelegramStore,
    private val api: TelegramApi,
    private val activeAsk: (String) -> Delivery.Ask? = { null },
    private val log: (String) -> Unit = { Log.i(TAG, it) },
    private val imageFiles: TelegramImageFiles? = null,
    private val imageFailureText: () -> String = { "The images could not be received. No task was started. Please resend fewer or smaller images." },
    private val reportImageFailure: (suspend (ChannelPeer, Delivery.Notice) -> Unit)? = null,
) : Channel {
    override val id = ID
    override val confirms = false
    override val supportsImages = true
    @Volatile private var sink: ChannelInputSink? = null
    private val pollLock = Mutex()
    private val placeholders = ChannelPlaceholders<Long>()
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
        if (peer.channelId != id || !isAlive(peer)) return SendOutcome.Failed
        val account = store.account() ?: return SendOutcome.Failed
        if (delivery is Delivery.Image) return sendImage(account, peer, delivery)
        val text = when (delivery) {
            is Delivery.Ask -> delivery.text
            is Delivery.Result -> delivery.text
            is Delivery.Notice -> delivery.text
            is Delivery.Progress -> delivery.text
            is Delivery.Image -> error("handled above")
        }
        return withContext(Dispatchers.IO) {
            val started = System.nanoTime()
            val outcome = try {
                if (!store.accepts(peer, account)) return@withContext SendOutcome.Failed
                val chat = chatOf(peer, account)
                if (delivery is Delivery.Progress) {
                    runCatching { api.sendChatAction(account.botToken, chat, "typing") }
                }
                val sentId = api.sendMessage(account.botToken, chat, text)
                placeholders.sent(delivery, sentId)
                placeholders.retire(delivery) { api.deleteMessage(account.botToken, chat, it) }
                SendOutcome.Delivered
            } catch (e: Exception) {
                sendOutcomeOf(e)
            }
            log("${delivery::class.simpleName} send $outcome in ${(System.nanoTime() - started) / 1_000_000} ms")
            outcome
        }
    }

    private suspend fun sendImage(account: TelegramAccount, peer: ChannelPeer, delivery: Delivery.Image): SendOutcome =
        withContext(Dispatchers.IO) {
            val files = imageFiles ?: return@withContext SendOutcome.Failed
            val bytes = try {
                if (!store.accepts(peer, account)) return@withContext SendOutcome.Failed
                files.read(delivery)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return@withContext SendOutcome.Failed
            }
            if (!store.accepts(peer, account)) return@withContext SendOutcome.Failed
            try {
                api.sendPhoto(account.botToken, chatOf(peer, account), bytes, "mika-image.png")
                SendOutcome.Delivered
            } catch (e: Exception) {
                sendOutcomeOf(e)
            }
        }

    suspend fun pollOnce(): List<TelegramUpdate>? = pollLock.withLock {
        val input = sink ?: return@withLock null
        val account = store.account()?.takeIf { store.enabled() } ?: return@withLock null
        store.pending().forEach { pending ->
            if (!current(account, input)) return@withLock null
            if (!store.accepts(pending.peer, account)) {
                // The group chat switch is off and this party currently doesn't receive: acknowledge and drop it, as Discord and Slack do. If kept, every poll would return early here and not even direct messages would be received
                store.acknowledge(pending.messageId, account)
                return@forEach
            }
            dispatchPending(pending, account, input)
        }
        val updates = receiveUpdates(account, input) ?: return@withLock null
        if (store.account() != account || sink !== input || !store.enabled()) return@withLock null

        var nextOffset = store.offset()
        val albums = mutableMapOf<Pair<Long, String>, MutableList<TelegramMessage>>()
        for (update in updates) {
            if (update.updateId + 1 > nextOffset) nextOffset = update.updateId + 1
            val message = update.message ?: continue
            val groupId = message.mediaGroupId ?: continue
            albums.getOrPut(message.chat.id to groupId) { mutableListOf() } += message
        }
        val processedAlbums = mutableSetOf<Pair<Long, String>>()
        for (update in updates) {
            val message = update.message ?: continue
            val groupId = message.mediaGroupId
            val parts = if (groupId == null) {
                listOf(message)
            } else {
                // The pictures of one album are several messages; handle them together as one
                val key = message.chat.id to groupId
                if (!processedAlbums.add(key)) continue
                albums.getValue(key).sortedBy { it.messageId }
            }
            if (!processIncoming(parts, account, input)) return@withLock null
        }
        if (nextOffset > store.offset() && current(account, input)) {
            store.saveOffset(nextOffset, account)
        }
        updates
    }

    /**
     * Fetches one round of updates. The pictures of an album (several images picked and sent together) are several messages and may arrive in two batches; when the last one of this batch belongs to an album,
     * wait a moment and fetch again, merging in the rest of the same album, so the task still gets it as one message.
     */
    private suspend fun receiveUpdates(account: TelegramAccount, input: ChannelInputSink): List<TelegramUpdate>? {
        val offset = store.offset()
        var updates = api.getUpdatesCancellable(account.botToken, offset)
        if (!current(account, input)) return null
        val tail = updates.lastOrNull()?.message ?: return updates
        val groupId = tail.mediaGroupId ?: return updates
        repeat(ALBUM_SETTLE_ROUNDS) {
            delay(ALBUM_SETTLE_MS)
            if (!current(account, input)) return null
            // Refetch with the same offset: do not confirm early the updates not yet handed to a task; the ones sent again are deduplicated by update_id
            val more = api.getUpdatesCancellable(account.botToken, offset)
            if (!current(account, input)) return null
            val known = updates.mapTo(mutableSetOf()) { it.updateId }
            val fresh = more.filter { known.add(it.updateId) }
            if (fresh.isEmpty()) return updates
            updates = updates + fresh
            val grew = fresh.any { update ->
                val message = update.message
                message != null && message.mediaGroupId == groupId && message.chat.id == tail.chat.id
            }
            if (!grew) return updates
        }
        return updates
    }

    /**
     * One message, or one album ([parts] are the messages of the same album): the whole group is recorded once and starts only one task.
     * Returns false when the receiving state changed and this round goes no further (the incoming updates are not confirmed and are picked up next time).
     */
    private suspend fun processIncoming(
        parts: List<TelegramMessage>,
        account: TelegramAccount,
        input: ChannelInputSink,
    ): Boolean {
        val first = parts.first()
        val sender = first.from ?: return true
        if (sender.isBot) return true
        val userText = parts.firstNotNullOfOrNull { part -> part.userText().takeIf { it.isNotBlank() } }.orEmpty()
        val quotedText = parts.firstNotNullOfOrNull { part ->
            part.replyToMessage?.userText()?.takeIf { it.isNotBlank() }
        }
        val quotesMessage = parts.any { it.replyToMessage != null }
        val peer: ChannelPeer
        val body: String
        when (first.chat.type) {
            "private" -> {
                if (sender.id != account.ownerUserId) return true
                peer = store.messagePeer(account) ?: return false
                body = userText
            }
            "group", "supergroup" -> {
                // In groups, only messages that @Mika or reply to Mika are accepted; other messages are not persisted and get no reply
                body = ChannelGroupMentions.extractTelegramGroupText(userText, account.botUsername,
                    isReplyToBot = parts.any { it.replyToMessage?.from?.id == account.botId }) ?: return true
                if (ChannelGroupMentions.isBareMention(body,
                        hasAttachments = parts.any { directImageOf(it) != null || it.hasNonImageAttachment() },
                        quotesMessage = quotesMessage)) return true
                peer = store.groups.peer(ID, sender.id.toString(), first.chat.id.toString()) ?: return true
            }
            else -> return true
        }

        val messageId = "tg-${first.chat.id}-${first.messageId}"
        if (store.hasMessage(messageId)) return true
        if (!current(account, input)) return false
        val alsoHandled = parts.drop(1).map { "tg-${it.chat.id}-${it.messageId}" }

        val rawText = composePromptText(body, quotedText)
        val askId = inbox.inputAskId(peer.threadId)
        val directImages = parts.mapNotNull { directImageOf(it) }
        val unsupported = inbox.isUnsupported(rawText,
            hasImages = directImages.isNotEmpty(), otherAttachments = parts.any { it.hasNonImageAttachment() })
        val images = if (unsupported) emptyList() else resolveImages(parts, directImages, peer, account)

        if (unsupported) {
            store.journal(
                messageId, peer, inbox.unsupportedText(), noticeOnly = true,
                expectedAccount = account, alsoHandled = alsoHandled,
            )
        } else if (images.isEmpty()) {
            if (rawText.isBlank()) return true
            // Skip bare `/start` pairing echoes once already paired.
            if (TelegramApi.extractStartPayload(rawText) != null || rawText == "/start") return true
            val replyTo = inbox.textReplyTo(askId, rawText, quotesMessage = quotesMessage)
            store.journal(
                messageId, peer, rawText, replyTo,
                expectedAccount = account,
                requireMatchingAsk = false,
                sourceImages = emptyList(),
                alsoHandled = alsoHandled,
            )
        } else {
            try {
                val files = imageFiles ?: throw IOException("Image storage unavailable")
                files.receive(account.botToken, peer, images) { stored ->
                    if (!current(account, input)) return@receive false
                    if (askId != null && inbox.inputAskId(peer.threadId) != askId) {
                        store.acknowledge(messageId, account, alsoHandled)
                        return@receive false
                    }
                    val composed = AttachmentLines.composeBytes(rawText, stored.map { it.path to it.bytes })
                    store.journal(
                        messageId, peer, composed, askId,
                        expectedAccount = account,
                        requireMatchingAsk = askId != null,
                        sourceImages = if (directImages.isEmpty()) emptyList() else stored,
                        alsoHandled = alsoHandled,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (!current(account, input)) return false
                store.journal(
                    messageId, peer, imageFailureText(), noticeOnly = true,
                    expectedAccount = account, alsoHandled = alsoHandled,
                )
            }
        }
        if (!current(account, input)) return false
        store.pending().firstOrNull { it.messageId == messageId }?.let { dispatchPending(it, account, input) }
        return true
    }

    /** [body] is the part after the group @Mika is removed; when it quotes another message, that text is appended after it. */
    private fun composePromptText(body: String, quoted: String?): String =
        if (quoted.isNullOrBlank()) body else if (body.isBlank()) quoted else "$body\n\n[Quoted: $quoted]"

    private fun resolveImages(
        parts: List<TelegramMessage>,
        direct: List<TelegramImageSource>,
        peer: ChannelPeer,
        account: TelegramAccount,
    ): List<TelegramImageSource> {
        if (direct.isNotEmpty()) return direct
        val replied = parts.firstNotNullOfOrNull { it.replyToMessage } ?: return emptyList()
        directImageOf(replied)?.let { return listOf(it) }
        val repliedId = "tg-${replied.chat.id}-${replied.messageId}"
        return store.sourceImages(peer, account, repliedId).orEmpty()
    }

    private fun directImageOf(message: TelegramMessage): DownloadTelegramImage? {
        val largest = message.photo?.maxByOrNull { it.width * it.height }
        if (largest != null) return DownloadTelegramImage(largest.fileId, "jpg")
        val doc = message.document ?: return null
        val mime = doc.mimeType.orEmpty().lowercase()
        if (!mime.startsWith("image/")) return null
        val ext = mime.substringAfter("image/").substringBefore(';').ifBlank { "jpg" }
        return DownloadTelegramImage(doc.fileId, if (ext == "jpeg") "jpg" else ext)
    }

    /** A turn from a group goes back to the group; a private chat goes back to the owner's private chat. */
    private fun chatOf(peer: ChannelPeer, account: TelegramAccount): Long = peer.group?.toLong() ?: account.ownerChatId

    private fun current(account: TelegramAccount, input: ChannelInputSink) =
        store.account() == account && sink === input && store.enabled()

    private suspend fun dispatchPending(pending: PendingTelegramMessage, account: TelegramAccount, input: ChannelInputSink) {
        if (!current(account, input) || !store.accepts(pending.peer, account)) return
        inbox.dispatch(pending, input, acknowledge = { if (current(account, input)) store.acknowledge(pending.messageId, account) })
    }

    companion object {
        const val ID = "telegram"
        private const val TAG = "MikaTelegram"
        /** How long to wait after the last picture of an album before checking for the rest: the messages of an album arrive almost together, but may be split across two batches. */
        private const val ALBUM_SETTLE_MS = 500L
        /** At most this many more checks: do not hold up this round too long when the rest never comes. */
        private const val ALBUM_SETTLE_ROUNDS = 3
    }
}
