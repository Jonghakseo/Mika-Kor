// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.proactive

import com.wangzan101.mika.core.learn.memory.SensitiveFilter

/**
 * How a contact's identity is computed. [Title] is the one in use; the other two are kept so that ids computed by them earlier can still be recognized (stored contacts, the "do not record again" list).
 *
 * Why not the notification key: the key is set by the app that posts the notification and is not guaranteed to be one per conversation. Both kinds were seen on real devices: some apps use one fixed key per conversation;
 * in some apps the notification id keeps counting up, so the same group has a different key after a while. There is no way to know which kind an untested app is, so it is not used to identify conversations.
 */
enum class ContactIdStrategy(val prefix: String) {
    /** Notification key only (no longer used): requires one key per conversation, which does not hold. */
    Key("k"),
    /**
     * Conversation name only (the one in use): within the same app, the same name is the same contact. The name is the conversation name given by the notification, with the unread count removed
     * (group chats with conversation style use the separate conversation name the system gives, see [NoticeShapes]).
     * Cost: two conversations with exactly the same name in the same app merge into one; a stranger who changes their nickname to match a contact also merges in.
     * Contacts carry only a name and relationship into tasks, not message content, so this cost is acceptable. If the user changes the other person's alias, it is counted from scratch as a new contact.
     */
    Title("t"),
    /** Both key and conversation name (used previously): when the key changes it becomes another contact, see above. */
    KeyAndTitle("b"),
}

/**
 * A contact's identity is computed by us, not named by the model: only from these three (package name, notification key, title), as a pure function.
 * The id is the first few hex digits of SHA-256 (the same way as [NoticeDedup.idOf]), prefixed with the strategy's letter: the id contains no name and the key can't be worked back from it,
 * and when the strategy changes, old ids (including those in "do not record again") don't collide with new ones.
 *
 * Known limitations: members of a group chat are not recorded separately; a group is one contact of type "group". Apps that don't use the system conversation style and also put something that changes in the title
 * (forms other than the unread counts recognized here) still split one conversation apart: each form is added as it is seen ([withoutUnreadCount]).
 */
object ContactIdentity {
    /** The computed identity; [name] is the display name this notification can give (cleaned and past the sensitive-information gate), null when it can't give one. */
    data class Identity(val id: String, val name: String?)

    // Seen on real devices: some apps title it "群名(2条新消息)" (group name (2 new messages)), and the title changes whenever the count changes. Larger counts are also written as "99+" or "99条以上" (over 99)
    private val UNREAD_COUNT = Regex("\\s*[(（]\\s*[0-9]+\\+?\\s*条(?:以上)?新消息\\s*[)）]$")
    // The form recognized earlier (without "99+"): only used to recompute earlier ids; must not change
    private val LEGACY_UNREAD_COUNT = Regex("\\s*[(（]\\s*[0-9]+\\s*条(?:以上)?新消息\\s*[)）]$")

    /**
     * Removes the unread count at the end of the title (forms like "(2条新消息)" (2 new messages)): it is not part of the name. Otherwise the same conversation becomes another contact with every extra unread message,
     * never collects enough days, and one the user deleted comes back with a different count. Only an ending with "条新消息" (new messages) is recognized; brackets and digits elsewhere in the name are left alone.
     */
    internal fun withoutUnreadCount(cleanTitle: String): String = UNREAD_COUNT.replace(cleanTitle, "")

    /**
     * Conversation name: cleaned, with the trailing unread count removed, cut to [LearnTuning.CONTACT_NAME_MAX]. Both the display name and the identity come from this one string—
     * stored contacts have only the display name, and the same identity as for new notifications must be computable from it (merging in earlier entries relies on exactly this, see [ContactPool.adoptIdentities]).
     */
    internal fun conversationName(title: String): String =
        NoticeFilter.cap(withoutUnreadCount(NoticeFilter.clean(title, 1_000)), LearnTuning.CONTACT_NAME_MAX).trim()

    // Seen on real devices: some apps end the conversation name with a number in brackets ("群名（1,234）" (group name (1,234))), and the number of the same group changes after a while
    private val TRAILING_COUNT = Regex("\\s*[(（]\\s*[0-9][0-9,，.]*\\+?\\s*[)）]$")

    /**
     * The name used to identify a conversation: cleaned and with the unread count removed like [conversationName], then the number in trailing brackets removed, and only then cut; compared ignoring case, full/half width and whitespace.
     * That number stays in the display name (it may be part of the name, as in "项目群(2)" (project group (2))); it is just not used to tell conversations apart: if it were, the same group would become another contact whenever the number changed.
     * Cost: "项目群(2)" and "项目群(3)" merge into one.
     * Remove the number first, then cut: the other way round, when the name plus the number just exceeds the limit, the brackets get cut in half and can't be recognized, and a changed number still makes another contact.
     * A stored display name was cut with the number still in it: when name plus number didn't exceed the limit, what is computed from it equals what is computed from the notification; the same holds when the name alone exceeds the limit
     * (the cut keeps the same opening part). Only the in-between case (the name doesn't exceed it, but adding the number does) differs: the brackets in the display name were cut in half. Such entries stored earlier
     * are not merged into the new notification's entry when identities are switched; they stay until they fade out.
     */
    internal fun identityName(title: String): String {
        val full = withoutUnreadCount(NoticeFilter.clean(title, 1_000))
        return TopicPool.normalize(NoticeFilter.cap(TRAILING_COUNT.replace(full, ""), LearnTuning.CONTACT_NAME_MAX).trim())
    }

    /** Null when no identity can be computed (under a strategy that looks at the conversation name, the conversation name is empty). */
    fun of(packageName: String, key: String, title: String, strategy: ContactIdStrategy = LearnTuning.CONTACT_ID): Identity? {
        val name = displayName(title)
        val material = when (strategy) {
            ContactIdStrategy.Key -> key
            ContactIdStrategy.Title -> identityName(title).ifEmpty { return null }
            // The earlier algorithm is kept unchanged: ids computed by it are still stored in the "do not record again" list
            ContactIdStrategy.KeyAndTitle -> key + "\n" +
                TopicPool.normalize(LEGACY_UNREAD_COUNT.replace(NoticeFilter.clean(title, LearnTuning.TITLE_MAX), "")).ifEmpty { return null }
        }
        return Identity(strategy.prefix + NoticeDedup.idOf("contact\u0000$packageName\u0000$material"), name)
    }

    /** Which id a stored contact should have under [strategy]: only the display name is available, so it can only be computed for the strategy that looks only at the conversation name. */
    internal fun ofStored(packageName: String, name: String, strategy: ContactIdStrategy = LearnTuning.CONTACT_ID): String? =
        if (strategy == ContactIdStrategy.Title) of(packageName, "", name, strategy)?.id else null

    /**
     * Display name: cleaned the way notification text is, cut to [LearnTuning.CONTACT_NAME_MAX]. Null if empty; like new topic names, it is also null if it looks like a URL, has a long digit string,
     * or fails [SensitiveFilter] (checked on the whole uncut text): a sender whose title is just a phone number, or a push carrying an order number, is not stored as a name.
     * So a sender shown only as a number does not become a contact (one that can't give a name the first time it is seen is not recorded).
     */
    fun displayName(title: String): String? {
        val full = withoutUnreadCount(NoticeFilter.clean(title, 1_000))
        if (full.isEmpty()) return null
        val normalized = LearnText.nfkc(full)
        if (LearnText.urlLike(normalized) || LearnText.longDigits(normalized) || LearnText.sensitive(full)) return null
        return conversationName(title).ifEmpty { null }
    }
}
