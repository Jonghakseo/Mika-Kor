// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.proactive

/**
 * Tidies a chat notification into the form everything downstream accepts: [NoticeRecord.title] is the conversation's name (a person or a group), [NoticeRecord.sender] is the person speaking in a group,
 * [NoticeRecord.text] keeps only the message itself, [NoticeRecord.group] says whether it is a group. The unread count is not content and is removed. Pure function, run once after cleaning
 * ([NoticeFilter.sanitize]) and before entering the inbox; the later triage, hints, digests and contacts all use the tidied version.
 *
 * Conversation-style notifications (any app): the conversation name and whether it is a group follow the system ([styled]), regardless of the app.
 *
 * Of the apps that don't use the system conversation style, a few chat apps squeeze "which conversation, who said it, how many messages" into the title and body; here they are split according to each app's format.
 * Only the apps whose format has been seen on a real device are split; other apps are not guessed at: a wrong guess would split a "speaker" out of a notification that is not a chat.
 *
 * Each app's format (structure only, not content):
 * - QQ group: seen on a real device, title "<group name>(13条新消息)" (13 new messages), body "<someone>: <message>".
 * - QQ private chat: **never seen on a real device**, guessed as "the title is the other person, and the body has no '<someone>: ' prefix".
 * - WeChat private chat: seen on a real device, the title is the other person, body "[3条]<someone>: <message>" ([3 messages]), where <someone> is the title.
 * - WeChat group: **never seen on a real device**, guessed as "the title is the group name, and <someone> in the body is not the title".
 * The two guessed ones need checking on a real device; until then, a wrong split means that message's speaker and group/private flag are labelled wrong.
 * Conversation-style notifications and other apps' notifications are left unchanged. When an app changes its format, or an unseen format shows up, whatever can't be split is left as is, not guessed.
 *
 * Known misjudgment: in a private chat, a message from the other person that itself looks like "Time: tomorrow" (QQ private chat bodies have no prefix) is taken as said by someone called "Time" in a group.
 * This only affects whom that one message is shown as said by, not which conversation it counts under.
 */
object NoticeShapes {
    private val QQ = setOf("com.tencent.mobileqq", "com.tencent.tim", "com.tencent.qqlite", "com.tencent.mobileqqi")
    private const val WECHAT = "com.tencent.mm"

    /** The "[3条]" (3 messages) at the start of a WeChat body. */
    private val UNREAD_PREFIX = Regex("^\\[[0-9]+条\\]\\s*")
    /** "<someone>: <message>": the name is short and contains no colon. */
    private val SAID = Regex("^([^:：]{1,40}): (.+)$")

    fun apply(r: NoticeRecord): NoticeRecord = when {
        // Conversation-style notifications tell by themselves who said what; the conversation name has to be replaced with the one the system gives
        r.conversation || r.messages.isNotEmpty() -> styled(r)
        r.packageName in QQ -> chat(r, ContactIdentity.withoutUnreadCount(r.title), r.text, privateWithoutPrefix = true)
        r.packageName == WECHAT -> chat(r, r.title, UNREAD_PREFIX.replace(r.text, ""), privateWithoutPrefix = false)
        else -> r
    }

    /**
     * Conversation-style group chats: the system writes the notification title as "conversation name: speaker" (the speaker of the latest message), and puts the conversation name in a separate field.
     * If the title were used as the conversation name, each person speaking in the same group would become another "conversation". When there is a conversation name it becomes the title, and the speaker in the title goes to [NoticeRecord.sender]
     * (so the line in hints and triage includes who said it).
     *
     * Whether it is a group: if the system says so, it is; if the system doesn't say and there is a conversation name, it is treated as a group (in the old format the conversation name was only set for group chats). If the system says it is not a group but there is a conversation name, it can't be told:
     * the old format only sets the conversation name without saying it is a group, and the new format can also give a private chat a conversation name; this is left to the model, rather than forcing it to be private.
     *
     * No conversation name: a private chat's title is already the other person and is left alone. For a group chat (the system says it is a group) the title is the latest speaker, which can't identify the conversation; this is noted.
     */
    private fun styled(r: NoticeRecord): NoticeRecord {
        val name = r.conversationTitle?.trim().orEmpty()
        if (name.isEmpty()) return if (r.group == true) r.copy(titleIsSpeaker = true) else r
        val rest = r.title.trim().removePrefix(name).trimStart()
        val speaker = if (rest.startsWith(":") || rest.startsWith("：")) rest.drop(1).trim() else ""
        // When the speaker is the conversation name (a private chat named after the other person), it is not recorded separately, the same as in [chat]
        return r.copy(title = name, sender = speaker.takeIf { it.isNotEmpty() && it != name }, group = if (r.group == false) null else true)
    }

    /**
     * [title] and [text] have the unread count removed. When the body is "<someone>: <message>": if <someone> is the title it is a private chat, otherwise it is someone in a group.
     * When the body doesn't have this form: for apps with [privateWithoutPrefix] (QQ) it is a private chat; for others it can't be told.
     */
    private fun chat(r: NoticeRecord, title: String, text: String, privateWithoutPrefix: Boolean): NoticeRecord {
        val m = if (title.isBlank()) null else SAID.matchEntire(text)
        val name = m?.groupValues?.get(1)?.trim().orEmpty()
        return when {
            m == null || name.isEmpty() -> r.copy(title = title, text = text, sender = null, group = if (privateWithoutPrefix && title.isNotBlank()) false else null)
            name == title.trim() -> r.copy(title = title, text = m.groupValues[2].trim(), sender = null, group = false)
            else -> r.copy(title = title, text = m.groupValues[2].trim(), sender = name, group = true)
        }
    }
}
