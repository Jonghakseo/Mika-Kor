// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.channel

import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.core.workspace.AtomicFiles
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Three switches for @Mika in group chats and server channels, all off by default (only the owner's direct messages are received).
 * - [allowGroupMentions]: reply when @Mika is mentioned in a group (owner only);
 * - [allowAnyone]: also reply when others @Mika in a group;
 * - [allowNonOwnerPhoneTasks]: others can also have Mika do things with the phone. When off, others can only chat and can't reach the owner's phone or data.
 */
@Serializable
data class ChannelGroupPolicy(
    val allowGroupMentions: Boolean = false,
    val allowAnyone: Boolean = false,
    val allowNonOwnerPhoneTasks: Boolean = false,
) {
    /** Whether this @Mika message in a group is accepted. */
    fun allowsGroupMessage(isOwner: Boolean): Boolean =
        allowGroupMentions && (isOwner || allowAnyone)

    /** Whether this person in the group can have Mika do things with the phone and the owner's data; if not, chat only. */
    fun allowsPhoneTasks(isOwner: Boolean): Boolean =
        isOwner || (allowGroupMentions && allowAnyone && allowNonOwnerPhoneTasks)

    /** When an upper switch is off, the ones below it are turned off too. */
    fun normalized(): ChannelGroupPolicy = when {
        !allowGroupMentions -> ChannelGroupPolicy()
        !allowAnyone -> copy(allowNonOwnerPhoneTasks = false)
        else -> this
    }
}

/**
 * One channel's group switches and identity judgment in groups, shared by Telegram, Discord and Slack. The switches are stored in [file] under the channel directory;
 * if they can't be read, all are treated as off. [ownerId] is the bound owner's user id on this platform.
 */
class ChannelGroups(private val file: File, private val ownerId: () -> String?) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val _policy = MutableStateFlow(read())
    val policy: StateFlow<ChannelGroupPolicy> = _policy.asStateFlow()

    @Synchronized fun set(next: ChannelGroupPolicy) {
        val value = next.normalized()
        file.parentFile?.mkdirs()
        AtomicFiles.write(file, json.encodeToString(ChannelGroupPolicy.serializer(), value), durable = true)
        _policy.value = value
    }

    @Synchronized fun clear() {
        file.delete()
        _policy.value = ChannelGroupPolicy()
    }

    /** Whether this party is the owner: a direct message always counts (each channel checks the owner of a direct message itself); in a group, check whether the sender is the bound person. */
    fun isOwner(peer: ChannelPeer): Boolean = peer.group == null || peer.peerId == ownerId()

    /** Whether this party in a group is still accepted now (the switches may be turned off at any time). Direct messages are not handled here and return false. */
    fun accepts(peer: ChannelPeer): Boolean = peer.group != null && _policy.value.allowsGroupMessage(isOwner(peer))

    /** Whether it can do things with the phone and the owner's data; a direct message (the owner) always can. */
    fun allowsPhoneTasks(peer: ChannelPeer): Boolean = peer.group == null || _policy.value.allowsPhoneTasks(isOwner(peer))

    /** The party for [senderId] mentioning @Mika in [groupId]; null when the switches do not allow receiving it. */
    fun peer(channelId: String, senderId: String, groupId: String): ChannelPeer? =
        groupPeer(channelId, senderId, groupId).takeIf(::accepts)

    private fun read(): ChannelGroupPolicy = runCatching {
        if (!file.isFile) ChannelGroupPolicy()
        else json.decodeFromString(ChannelGroupPolicy.serializer(), file.readText()).normalized()
    }.getOrDefault(ChannelGroupPolicy())
}

/** The party for one person mentioning @Mika in a group: replies go to the group, and conversations are split by "group + sender" (see [ChannelPeer]). */
fun groupPeer(channelId: String, senderId: String, groupId: String): ChannelPeer =
    ChannelPeer(channelId, senderId, "$channelId-group_${groupId}_$senderId", group = groupId)

/** Recognize group messages that call Mika; what remains after removing the @ mark is the actual request. */
object ChannelGroupMentions {
    /**
     * A bare @ in a group with nothing else: no text after removing the mark, no image or file, and no quoted message.
     * This is not a request, and every channel simply ignores it: nothing persisted to disk, no reply, not even "not supported yet".
     */
    fun isBareMention(body: String, hasAttachments: Boolean, quotesMessage: Boolean): Boolean =
        body.isBlank() && !hasAttachments && !quotesMessage

    /**
     * Discord and Slack `<@bot-id>` (Discord also has `<@!id>`): null when the bot was not mentioned;
     * when it was, remove the mark and return the rest of the text; an empty string when it was only a bare @ or only carried an image.
     */
    fun extractUserIdMention(text: String, botUserId: String?): String? {
        val id = botUserId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val plainTag = "<@$id>"
        val nickTag = "<@!$id>"
        if (!text.contains(plainTag) && !text.contains(nickTag)) return null
        return collapseWhitespace(text.replace(plainTag, " ").replace(nickTag, " "))
    }

    /**
     * A Telegram group's `@bot_username`, or a reply to the bot's message: null when it is neither;
     * otherwise return the text after removing the @ (may be an empty string).
     */
    fun extractTelegramGroupText(text: String, botUsername: String?, isReplyToBot: Boolean): String? {
        val username = botUsername?.trim()?.removePrefix("@")?.takeIf { it.isNotEmpty() }
        if (username != null) {
            val target = "@$username"
            var pos = 0
            var matched = false
            val out = StringBuilder(text.length)
            while (pos < text.length) {
                val idx = text.indexOf(target, startIndex = pos, ignoreCase = true)
                if (idx < 0) {
                    out.append(text, pos, text.length)
                    break
                }
                val end = idx + target.length
                val beforeOk = idx == 0 || !isIdentChar(text[idx - 1])
                val afterOk = end == text.length || !isIdentChar(text[end])
                if (beforeOk && afterOk) {
                    matched = true
                    out.append(text, pos, idx)
                    out.append(' ')
                    pos = end
                } else {
                    out.append(text, pos, idx + 1)
                    pos = idx + 1
                }
            }
            if (matched) return collapseWhitespace(out.toString())
        }
        return if (isReplyToBot) text.trim() else null
    }

    private fun isIdentChar(c: Char): Boolean =
        c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '_'

    /** Consecutive spaces and tabs inside a line (preceded by non-whitespace); the indentation at the start of a line is not included. */
    private val innerSpaces = Regex("(?<=\\S)[ \\t]{2,}")

    /**
     * Tidy up whitespace after removing the mark: trim leading and trailing whitespace, and collapse consecutive spaces and tabs within a line of the body into one; line breaks stay, so a request written over several lines is not squashed into one.
     * Code blocks (between triple-backtick fences) and the indentation at the start of each line are left alone: code and stack traces pasted into a group rely on them for their meaning.
     */
    private fun collapseWhitespace(raw: String): String {
        val out = StringBuilder(raw.length)
        var inCode = false
        for (line in raw.split('\n')) {
            if (out.isNotEmpty()) out.append('\n')
            val fence = line.trimStart().startsWith("```")
            when {
                inCode -> {
                    out.append(line)
                    if (fence) inCode = false
                }
                fence -> {
                    inCode = true
                    out.append(line)
                }
                else -> out.append(innerSpaces.replace(line, " "))
            }
        }
        return out.toString().trim()
    }
}
