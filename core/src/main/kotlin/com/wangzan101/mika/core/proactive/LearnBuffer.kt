// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.proactive

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What the user did with this system notification: what we see ourselves from the system (the listener's removal reason), not what the notification says. */
enum class LearnOutcome {
    /** Still in the notification shade, or cleared together by "Clear all" (tells us nothing). */
    None,
    /** Opened. */
    Opened,
    /** Swiped away individually. */
    Dismissed,
}

/**
 * A notification held for digesting. [title] and [text] are the cleaned notification text (written by third parties, untrusted); they are cleared once digested ([state] is Done),
 * keeping only which topics it was put under ([topics]), so that opens/dismissals arriving later can still be counted toward those topics.
 * [sig] is a fingerprint of the key's text at the time (the first 8 bytes of SHA-256; the text is cleared after digesting, so this is the only thing to compare), and the same text on the same key
 * is recorded only once within [LearnTuning.REPEAT_WINDOW_MS].
 */
data class LearnEvent(
    val seq: Long,
    val key: String,
    val packageName: String,
    val postedAtMs: Long,
    val title: String,
    val text: String,
    val outcome: LearnOutcome = LearnOutcome.None,
    val state: State = State.Pending,
    val topics: Set<String> = emptySet(),
    val sig: Long = 0,
    /** Whether this notification came from a group chat (true) or a private chat (false); null if it cannot be told (see [NoticeRecord.group]). We split this out from how the notification is written; the model does not say it. */
    val group: Boolean? = null,
    /** When this text last appeared (verbatim reposts count): it counts as a new occurrence only if it appears again long enough after that (see [LearnTuning.REPEAT_WINDOW_MS]). */
    val seenAtMs: Long = postedAtMs,
    /** [title] is the speaker, not the conversation name (see [NoticeRecord.titleIsSpeaker]): it is not used to identify contacts. */
    val titleIsSpeaker: Boolean = false,
) {
    enum class State { Pending, Sending, Done }
}

/**
 * Event buffer for digesting: in memory only (lost when the process dies, which is acceptable: digesting only accumulates statistics anyway), separate from the inbox:
 * after a record in the inbox is opened or dismissed, its event here remains. At most [capacity] events; when full, the oldest digested one is dropped first, then the oldest pending one (those being sent are not dropped).
 * Not thread-safe: always called on the serial coroutine of ProactiveRuntime; the UI only reads [state].
 */
class LearnBuffer(private val capacity: Int = LearnTuning.BUFFER_CAP) {
    /** Counts for the UI: how many are held in total, and how many of them are pending. */
    data class Summary(val total: Int = 0, val pending: Int = 0)

    private val events = ArrayList<LearnEvent>()
    /** Keys just recognized as a live update whose events were already removed (see [forgetKey]): when they are opened or dismissed, do not look back for an event. */
    private val withdrawn = HashSet<String>()
    private var seq = 0L
    private val mutable = MutableStateFlow(Summary())
    val state: StateFlow<Summary> = mutable.asStateFlow()

    /**
     * The inbox accepted a record (already cleaned). The same title and text on the same key are recorded only once within [LearnTuning.REPEAT_WINDOW_MS]
     * (longer apart is a new occurrence, such as the same sentence sent again the next day); nothing is recorded if both are empty. Returns true if recorded.
     *
     * [newMessages] are the messages in this notification's message list seen for the first time this time (conversation-style notifications; see [NoticeDedup.admit]): if there are any,
     * the line used for digesting is built from them (oldest to newest, keeping the newest when they do not fit), not from the notification text: the text is often empty, or only the last message,
     * and looking only at the text would leave the earlier messages that piled up while the screen was locked undigested. Triage and the notification text also go by the message list.
     */
    fun capture(record: NoticeRecord, newMessages: List<NoticeMessage> = emptyList()): Boolean {
        val title = NoticeFilter.clean(record.title, LearnTuning.TITLE_MAX)
        val text = NoticeFilter.clean(if (newMessages.isEmpty()) record.said else lines(newMessages), LearnTuning.TEXT_MAX)
        if (title.isEmpty() && text.isEmpty()) return false
        val sig = fingerprint(title + "\u0000" + text)
        // Same text: shortly after its last appearance it is only a repost (an ignored notification reposted again and again by the app must not count once every half day), so just note "just appeared again";
        // only one that reappears after being quiet long enough is a new occurrence
        val i = events.indexOfLast { it.key == record.key && it.sig == sig }
        if (i >= 0 && kotlin.math.abs(record.postedAtMs - events[i].seenAtMs) < LearnTuning.REPEAT_WINDOW_MS) {
            events[i] = events[i].copy(seenAtMs = maxOf(events[i].seenAtMs, record.postedAtMs))
            return false
        }
        withdrawn.remove(record.key)
        events += LearnEvent(
            ++seq, record.key, record.packageName, record.postedAtMs, title, text, sig = sig, group = record.group,
            titleIsSpeaker = record.titleIsSpeaker,
        )
        evict()
        publish()
        return true
    }

    /** Joins several messages into one line (with who said each, oldest to newest): at most [LearnTuning.NEW_LINES_MAX] messages and at most [LearnTuning.TEXT_MAX] characters in total, keeping the newest when they do not fit. */
    private fun lines(messages: List<NoticeMessage>): String {
        val picked = ArrayList<String>()
        var chars = 0
        for (m in messages.asReversed()) {
            if (picked.size >= LearnTuning.NEW_LINES_MAX) break
            val line = NoticeFilter.clean(listOfNotNull(m.sender, m.text).joinToString(": "), LearnTuning.TEXT_MAX)
            if (line.isEmpty()) continue
            val cost = line.length + if (picked.isEmpty()) 0 else LINE_BREAK.length
            if (picked.isNotEmpty() && chars + cost > LearnTuning.TEXT_MAX) break
            picked += line
            chars += cost
        }
        return picked.asReversed().joinToString(LINE_BREAK)
    }

    /**
     * The system says this notification was opened/dismissed: record it on the newest event for this key (the user acted on the text currently in the notification shade), only once.
     * If that event was already digested, returns the topics it was put under (the caller adds them to the topic pool); otherwise returns empty.
     */
    fun outcome(key: String, outcome: LearnOutcome): Set<String> {
        // What was handled was a live update: its events were already removed, and looking back would only find an earlier, unrelated notification on the same key and credit this open/dismissal to that topic
        if (withdrawn.remove(key)) return emptySet()
        if (outcome == LearnOutcome.None) return emptySet()
        val i = events.indexOfLast { it.key == key }
        if (i < 0) return emptySet()
        val e = events[i]
        if (e.outcome != LearnOutcome.None) return emptySet()
        events[i] = e.copy(outcome = outcome)
        return if (e.state == LearnEvent.State.Done) e.topics else emptySet()
    }

    /**
     * Which app should be sent now: only pending events of apps accepted by [eligible] count; an app is due once it has [LearnTuning.DUE_COUNT] of them, or its oldest one is older than
     * [LearnTuning.DUE_AGE_MS]. When several are due, the one with the oldest event goes first. Null if none is due.
     */
    fun due(nowMs: Long, eligible: (String) -> Boolean): String? = events
        .filter { it.state == LearnEvent.State.Pending && eligible(it.packageName) }
        .groupBy { it.packageName }
        .filter { (_, list) -> list.size >= LearnTuning.DUE_COUNT || nowMs - list.minOf { it.postedAtMs } >= LearnTuning.DUE_AGE_MS }
        .minByOrNull { (_, list) -> list.minOf { it.postedAtMs } }
        ?.key

    val pendingCount: Int get() = events.count { it.state == LearnEvent.State.Pending }

    /**
     * This key is actually a live update reposted again and again (see [LiveUpdates]): remove its events received since [sinceMs] that have not been sent for digesting yet.
     * Earlier ones and the batch being sent are left alone (the caller cancels the one being sent first). Returns true if anything was removed.
     * Later opens/dismissals of this notification do not count as feedback on any topic (see [outcome]) until a new event is accepted on this key.
     */
    fun forgetKey(key: String, sinceMs: Long): Boolean {
        withdrawn += key
        // Remove only what came in during this burst of reposts: many apps share one notification key for all their pushes, and an earlier normal notification on the same key must not be lost with them
        val gone = events.removeAll { it.key == key && it.state == LearnEvent.State.Pending && it.postedAtMs >= sinceMs }
        if (gone) publish()
        return gone
    }

    /** Starts a batch: at most [LearnTuning.BATCH_MAX] of this app's oldest pending events, marked as being sent. */
    fun begin(packageName: String): List<LearnEvent> {
        check(events.none { it.state == LearnEvent.State.Sending }) { "a batch is already in flight" }
        val picked = events.filter { it.state == LearnEvent.State.Pending && it.packageName == packageName }
            .sortedWith(compareBy({ it.postedAtMs }, { it.seq }))
            .take(LearnTuning.BATCH_MAX)
            .map { it.seq }.toSet()
        events.replaceAll { if (it.seq in picked) it.copy(state = LearnEvent.State.Sending) else it }
        publish()
        return sending()
    }

    /** The current state of the batch being sent (opens/dismissals may arrive after it was sent), in the order it was sent. */
    fun sending(): List<LearnEvent> = events.filter { it.state == LearnEvent.State.Sending }
        .sortedWith(compareBy({ it.postedAtMs }, { it.seq }))

    /** This batch was not sent (cancelled on screen lock, budget used up, a switch changed): pending as before. */
    fun abort() {
        events.replaceAll { if (it.state == LearnEvent.State.Sending) it.copy(state = LearnEvent.State.Pending) else it }
        publish()
    }

    /** This batch failed (timeout, model error, unreadable reply): drop it, no retry. Returns how many were dropped. */
    fun fail(): Int {
        val before = events.size
        events.removeAll { it.state == LearnEvent.State.Sending }
        publish()
        return before - events.size
    }

    /** This batch is digested: record the topics of each event by seq, and clear the text. */
    fun finish(topicsBySeq: Map<Long, Set<String>>) {
        events.replaceAll {
            if (it.state != LearnEvent.State.Sending) it
            else it.copy(state = LearnEvent.State.Done, title = "", text = "", topics = topicsBySeq[it.seq].orEmpty())
        }
        publish()
    }

    /** The user merged topic [from] into [into]: events pointing to it now point to that one (opens/dismissals arriving later count toward that one). */
    fun remapTopic(from: String, into: String) {
        events.replaceAll { if (from in it.topics) it.copy(topics = it.topics - from + into) else it }
    }

    /** Topics were deleted: events no longer point to them. */
    fun forgetTopics(ids: Set<String>) {
        if (ids.isEmpty()) return
        events.replaceAll { if (it.topics.any(ids::contains)) it.copy(topics = it.topics - ids) else it }
    }

    /** Events of apps no longer collected (unchecked, or not digested) are removed too; the batch being sent is left alone (the caller cancels it first). */
    fun purge(keep: (String) -> Boolean) {
        if (events.removeAll { it.state != LearnEvent.State.Sending && !keep(it.packageName) }) publish()
    }

    fun clear() {
        events.clear()
        publish()
    }

    private fun evict() {
        while (events.size > capacity) {
            val i = events.indexOfFirst { it.state == LearnEvent.State.Done }
                .takeIf { it >= 0 } ?: events.indexOfFirst { it.state == LearnEvent.State.Pending }
            if (i < 0) break
            events.removeAt(i)
        }
    }

    private fun publish() {
        mutable.value = Summary(events.size, pendingCount)
    }

    private companion object {
        /** Separator between two messages joined into one line (cleaning turns line breaks into spaces, so no line break is used). */
        const val LINE_BREAK = " / "

        /** Fingerprint of a text: the first 8 bytes of SHA-256 (with the 32-bit hashCode, two different strings like "Aa" and "BB" would collide). Used in memory only. */
        fun fingerprint(s: String): Long {
            val d = java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
            var out = 0L
            for (i in 0 until 8) out = (out shl 8) or (d[i].toLong() and 0xff)
            return out
        }
    }
}
