// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.proactive

/**
 * Recognizes "live updates": the same notification reposted by the app again and again with a few characters changed each time: navigation's "turn right in 300 m", how many stops a delivery has left, scores, countdowns.
 * They are not separate events; taking one in at every change would mean hundreds of useless entries within minutes, filling triage, digests and the notification text.
 *
 * Ongoing, foreground-service and non-clearable notifications, and those whose category says navigation or progress, are already rejected by [NoticeFilter]. This handles those that are not marked at all:
 * the navigation announcements of a map app seen on a real device were an ordinary clearable notification, with no category, silent, reposted every two or three seconds.
 * The only thing left to recognize it by is "how frequently it is reposted", so only that is looked at, not which app it is or what the title says:
 * - silent notifications ([NoticeRecord.silent]): reposted for the [SILENT_POSTS]-th time within one minute;
 * - notifications that make sound: reposted for the [LOUD_POSTS]-th time within one minute (people sending messages never get that frequent).
 * Once recognized, nothing on this key is taken in until it has been quiet for [QUIET_MS].
 *
 * Chats do not count: a conversation's notification naturally updates once per message. Those with conversation style, with a category of message/email/social, or already split the way chats are written
 * ([NoticeRecord.group] not null) are not looked at. A chat app with none of these marks that has not been tested needs [LOUD_POSTS] on one key within a minute before it is taken as a live update
 * ([SILENT_POSTS] if the user set its notifications to silent).
 *
 * Memory only, not persisted; tracked by notification key, at most [capacity] keys. Not thread-safe: used on the serial coroutine of ProactiveRuntime.
 */
class LiveUpdates(private val capacity: Int = 200) {
    enum class Verdict {
        /** Taken in as usual. */
        Normal,
        /** This repost made it recognized as a live update: this one is not taken in, and the few taken in just before it should be removed too. */
        BecameLive,
        /** Already recognized as a live update: not taken in. */
        Live,
    }

    private class Track(var lastPostedAtMs: Long = Long.MIN_VALUE, val posts: ArrayDeque<Long> = ArrayDeque(), var liveUntilMs: Long = Long.MIN_VALUE)

    private val tracks = object : LinkedHashMap<String, Track>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Track>) = size > capacity
    }

    /** [record] is cleaned and split. Seeing the same posting again (same post time) does not count twice. */
    fun observe(record: NoticeRecord): Verdict {
        if (conversation(record)) return Verdict.Normal
        val at = record.postedAtMs
        val t = tracks.getOrPut(record.key) { Track() }
        // The clock was set back a lot: what was recorded before cannot be compared, start over
        if (at < t.lastPostedAtMs - WINDOW_MS) { t.posts.clear(); t.liveUntilMs = Long.MIN_VALUE; t.lastPostedAtMs = Long.MIN_VALUE }
        val live = at <= t.liveUntilMs
        if (at != t.lastPostedAtMs) {
            t.lastPostedAtMs = maxOf(t.lastPostedAtMs, at)
            t.posts.addLast(at)
            while (t.posts.isNotEmpty() && t.posts.first() < at - WINDOW_MS) t.posts.removeFirst()
            while (t.posts.size > LOUD_POSTS) t.posts.removeFirst()
        }
        if (live) {
            t.liveUntilMs = maxOf(t.liveUntilMs, at + QUIET_MS)
            return Verdict.Live
        }
        if (t.posts.size >= if (record.silent) SILENT_POSTS else LOUD_POSTS) {
            t.liveUntilMs = at + QUIET_MS
            return Verdict.BecameLive
        }
        return Verdict.Normal
    }

    /**
     * The user opened or dismissed the notification on this key: this one ends here, and the next one on the same key is counted from scratch (one recognized as a live update is also recognized anew).
     * Otherwise: many apps share one notification key for all their pushes, and several unrelated notifications the user handled one by one would be counted as "the same one being reposted".
     * An app withdrawing and reposting on its own does not count (that is most likely just reposting); only the user's actions call this. A real live update that keeps being reposted after being dismissed is recognized again once the count gets there.
     */
    fun ended(key: String) {
        tracks.remove(key)
    }

    fun clear() = tracks.clear()

    companion object {
        /** Window for counting reposts. */
        const val WINDOW_MS = 60_000L
        /** Silent notifications: the repost count within the window at which it counts as a live update. */
        const val SILENT_POSTS = 4
        /** Notifications that make sound: the repost count within the window at which it counts. */
        const val LOUD_POSTS = 12
        /** After being recognized as a live update, how long it must stay quiet before it is taken in as usual again. */
        const val QUIET_MS = 5 * 60_000L

        private val CONVERSATION_CATEGORIES = setOf("msg", "email", "social")

        /** This is a conversation's notification (updating once per message is its normal behavior). */
        internal fun conversation(r: NoticeRecord): Boolean =
            r.conversation || r.messages.isNotEmpty() || r.group != null || r.category in CONVERSATION_CATEGORIES
    }
}
