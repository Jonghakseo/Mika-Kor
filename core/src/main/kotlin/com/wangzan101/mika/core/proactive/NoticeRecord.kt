// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.proactive

/**
 * The local record of one notification. All text comes from the app that posted the notification (anyone can send the user a message) and is treated only as data:
 * links are not parsed, nothing is taken as an instruction, formatting is not rendered. Cleaned by [NoticeFilter.sanitize] before it enters [NoticeInbox].
 *
 * [key] is the notification key the system gives (it contains the app's own tag, which may hold any characters); [postedAtMs] is the post time the system recorded,
 * not the display time the app filled in itself. The fields after that are notification traits used for filtering.
 */
data class NoticeRecord(
    val key: String,
    val packageName: String,
    val postedAtMs: Long,
    val title: String,
    val text: String,
    val messages: List<NoticeMessage> = emptyList(),
    /** A notification with conversation style (MessagingStyle). */
    val conversation: Boolean = false,
    val ongoing: Boolean = false,
    val groupSummary: Boolean = false,
    val foregroundService: Boolean = false,
    val clearable: Boolean = true,
    val category: String? = null,
    /**
     * Who said this: only set when the notification itself writes "who" in the body, and it is not the same as the conversation name (someone in a group).
     * Split out by [NoticeShapes] according to how the app writes it; null when it can't be split out, for private chats, and for notifications that are not chats. For conversation-style notifications: when there is a conversation name, it is the speaker the system wrote in the title
     * (of the latest message received); for the sender of each message see [messages].
     */
    val sender: String? = null,
    /** Whether this is a group chat (true) or a private chat with one person (false); null when it can't be told or it is not a chat. Also decided by [NoticeShapes]. */
    val group: Boolean? = null,
    /**
     * The conversation name (group name) the system gives separately in a conversation-style notification. When it is there, the system writes [title] as "conversation name: speaker"; the speaker changes with every message,
     * so it can't be used to identify the conversation. [NoticeShapes] replaces [title] with it; null without conversation style and for private chats.
     */
    val conversationTitle: String? = null,
    /**
     * A conversation-style group chat for which the system gave no conversation name: the system then writes [title] as the speaker of the latest message, not the conversation's name.
     * Identifying the conversation by it would make each person in the group a separate "conversation", and would also merge it with a private chat of the same name; so contacts are not recorded for such notifications (see [ContactPool.apply]).
     */
    val titleIsSpeaker: Boolean = false,
    /** The system says this notification makes no sound and does not pop up (importance below "Default"); when unknown, it is treated as making a sound. See [LiveUpdates]. */
    val silent: Boolean = false,
) {
    /** The line shown to people and the model: in a group it includes who said it ("Zhang San: see you tomorrow"), otherwise it is just the body. */
    val said: String get() = if (sender.isNullOrBlank()) text else "$sender: $text"
}

/** One message in the conversation style; [sender] may be missing (sent by the user, or not given by the app). */
data class NoticeMessage(val sender: String?, val text: String, val atMs: Long)
