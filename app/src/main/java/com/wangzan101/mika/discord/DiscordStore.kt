// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.discord

import android.content.Context
import android.util.Log
import com.wangzan101.mika.channel.ChannelGroups
import com.wangzan101.mika.channel.PendingChannelMessage
import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.core.workspace.AtomicFiles
import com.wangzan101.mika.settings.KeyCipher
import com.wangzan101.mika.settings.KeystoreKeyCipher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.io.File

@Serializable
data class DiscordAccount(
    val botToken: String,
    val botUserId: String,
    val botUsername: String,
    val botDisplayName: String = "",
    val applicationId: String,
    val ownerUserId: String,
    val ownerUsername: String = "",
    val dmChannelId: String,
    val enabled: Boolean = true,
)

@Serializable
private data class DiscordState(
    /** The latest user message of each conversation: replies quote it, so the reply hangs under that message. */
    val recentSources: Map<String, String> = emptyMap(),
    val pending: List<PendingChannelMessage> = emptyList(),
    val acknowledgedMessages: List<String> = emptyList(),
    val dmHistoryCursor: String? = null,
)

@Serializable
private data class DiscordUnlockGrant(
    val allowed: Boolean = false,
    val ownerUserId: String = "",
    val dmChannelId: String = "",
)

/** Discord account (encrypted), inbox records (pending + acknowledged message ids) and remote unlock authorization. */
class DiscordStore internal constructor(
    private val dir: File,
    private val cipher: KeyCipher,
) {
    constructor(context: Context) : this(File(context.filesDir, "discord"), KeystoreKeyCipher("mika-discord-account"))

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val accountFile get() = File(dir, "account.enc")
    private val stateFile get() = File(dir, "state.json")
    private val unlockFile get() = File(dir, "unlock.json")

    private val _account = MutableStateFlow(readAccount())
    val account: StateFlow<DiscordAccount?> = _account.asStateFlow()

    private val _unlockAllowed = MutableStateFlow(readUnlock()?.allowed == true)
    val unlockAllowed: StateFlow<Boolean> = _unlockAllowed.asStateFlow()

    private var state = readState()

    /** Toggle for @Mika in groups; the owner is the bound user. */
    val groups = ChannelGroups(File(dir, "group_policy.json")) { _account.value?.ownerUserId }

    @Synchronized fun current(): DiscordAccount? = _account.value

    /** When the owner or bot changes, start over from an empty inbox; rebinding the same account keeps unhandled messages. */
    @Synchronized fun saveAccount(account: DiscordAccount) {
        val previous = _account.value
        if (previous == null || previous.ownerUserId != account.ownerUserId || previous.botUserId != account.botUserId) {
            writeState(DiscordState())
            setUnlockAllowed(false)
        }
        dir.mkdirs()
        val raw = json.encodeToString(DiscordAccount.serializer(), account).encodeToByteArray()
        AtomicFiles.write(accountFile, cipher.encrypt(raw), durable = true)
        _account.value = account
    }

    @Synchronized fun setEnabled(enabled: Boolean) {
        val current = _account.value ?: return
        if (current.enabled != enabled) saveAccount(current.copy(enabled = enabled))
    }

    @Synchronized fun isOwner(userId: String, channelId: String): Boolean {
        val acc = _account.value ?: return false
        return acc.ownerUserId == userId && acc.dmChannelId == channelId
    }

    /** Bound, turned on, and either the owner's DM conversation or the party in a group that the group chat toggle still allows. */
    @Synchronized fun accepts(peer: ChannelPeer): Boolean {
        val acc = _account.value ?: return false
        if (!acc.enabled || peer.channelId != DiscordChannel.ID) return false
        return if (peer.group != null) {
            groups.accepts(peer)
        } else {
            isOwner(peer.peerId, peer.threadId)
        }
    }

    @Synchronized fun setUnlockAllowed(allowed: Boolean) {
        dir.mkdirs()
        val acc = _account.value
        val grant = if (allowed && acc != null) {
            DiscordUnlockGrant(allowed = true, ownerUserId = acc.ownerUserId, dmChannelId = acc.dmChannelId)
        } else {
            DiscordUnlockGrant(allowed = false)
        }
        AtomicFiles.write(unlockFile, json.encodeToString(DiscordUnlockGrant.serializer(), grant), durable = true)
        _unlockAllowed.value = grant.allowed
    }

    @Synchronized fun canUnlock(peer: ChannelPeer?): Boolean {
        if (peer == null || !accepts(peer)) return false
        val grant = readUnlock()?.takeIf { it.allowed } ?: return false
        return peer.peerId == grant.ownerUserId && peer.threadId == grant.dmChannelId
    }

    @Synchronized fun hasMessage(messageId: String): Boolean =
        messageId in state.acknowledgedMessages || state.pending.any { it.messageId == messageId }

    @Synchronized fun rememberSource(peer: ChannelPeer, messageId: String) {
        writeState(state.copy(recentSources = state.recentSources + (peerKey(peer) to messageId)))
    }

    @Synchronized fun lastSource(peer: ChannelPeer): String? = state.recentSources[peerKey(peer)]

    @Synchronized fun journal(
        messageId: String,
        peer: ChannelPeer,
        text: String,
        replyToAskId: String? = null,
        noticeOnly: Boolean = false,
        requireMatchingAsk: Boolean? = null,
    ): PendingChannelMessage? {
        if (!accepts(peer) || hasMessage(messageId)) return null
        val entry = PendingChannelMessage(messageId, peer, text, replyToAskId, noticeOnly, requireMatchingAsk)
        val dmCursor = if (peer.group == null) latestMessageId(state.dmHistoryCursor, messageId) else state.dmHistoryCursor
        writeState(state.copy(pending = state.pending + entry, dmHistoryCursor = dmCursor))
        return entry
    }

    @Synchronized fun pending(): List<PendingChannelMessage> = state.pending

    /** The highest message ID already written to disk in the owner's DMs; channel messages do not advance the DM catch-up. */
    @Synchronized fun catchUpCursor(): String? = state.dmHistoryCursor

    @Synchronized fun acknowledge(messageId: String, privateMessage: Boolean = false) {
        val dmCursor = if (privateMessage) latestMessageId(state.dmHistoryCursor, messageId) else state.dmHistoryCursor
        if (dmCursor == state.dmHistoryCursor && messageId in state.acknowledgedMessages &&
            state.pending.none { it.messageId == messageId }) return
        writeState(
            state.copy(
                pending = state.pending.filterNot { it.messageId == messageId },
                dmHistoryCursor = dmCursor,
                acknowledgedMessages = (state.acknowledgedMessages.filterNot { it == messageId } + messageId)
                    .takeLast(MAX_ACKNOWLEDGED_MESSAGES),
            ),
        )
    }

    @Synchronized fun clear() {
        accountFile.delete()
        stateFile.delete()
        unlockFile.delete()
        state = DiscordState()
        _account.value = null
        _unlockAllowed.value = false
    }

    private fun readAccount(): DiscordAccount? = runCatching {
        if (!accountFile.isFile) return@runCatching null
        json.decodeFromString(DiscordAccount.serializer(), cipher.decrypt(accountFile.readBytes()).decodeToString())
    }.onFailure { Log.w(TAG, "Failed to read discord account", it) }.getOrNull()

    private fun readState(): DiscordState = runCatching {
        if (!stateFile.isFile) return@runCatching DiscordState()
        val raw = json.parseToJsonElement(stateFile.readText()).jsonObject
        val saved = json.decodeFromJsonElement(DiscordState.serializer(), raw)
        if ("dmHistoryCursor" in raw) return@runCatching saved
        val lastDm = _account.value?.let { saved.recentSources["${it.ownerUserId}:${it.dmChannelId}"] }
            ?.takeIf { it in saved.acknowledgedMessages }
        val privateIds = saved.pending.filter { it.peer.group == null }.map { it.messageId } + listOfNotNull(lastDm)
        // Older acknowledgement records have no source; when no DM written to disk is found, keep the old catch-up starting point to avoid replaying tasks.
        saved.copy(dmHistoryCursor = privateIds.maxWithOrNull(MESSAGE_ORDER)
            ?: (saved.acknowledgedMessages + saved.pending.map { it.messageId }).maxWithOrNull(MESSAGE_ORDER))
    }.getOrElse { DiscordState() }

    private fun writeState(next: DiscordState) {
        dir.mkdirs()
        AtomicFiles.write(stateFile, json.encodeToString(DiscordState.serializer(), next), durable = true)
        state = next
    }

    private fun readUnlock(): DiscordUnlockGrant? = runCatching {
        if (!unlockFile.isFile) return@runCatching null
        json.decodeFromString(DiscordUnlockGrant.serializer(), unlockFile.readText())
    }.getOrNull()

    private fun latestMessageId(previous: String?, next: String): String =
        if (previous == null || MESSAGE_ORDER.compare(next, previous) > 0) next else previous

    private fun peerKey(peer: ChannelPeer) = "${peer.peerId}:${peer.threadId}"

    companion object {
        private const val TAG = "DiscordStore"
        private val MESSAGE_ORDER = compareBy<String>({ it.length }, { it })
        internal const val MAX_ACKNOWLEDGED_MESSAGES = 512
    }
}
