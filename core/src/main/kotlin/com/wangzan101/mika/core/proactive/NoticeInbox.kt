// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.proactive

import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A piece of text the same notification (same key) has shown over time; [atMs] is the post time of that occasion. */
data class NoticeLine(val title: String, val text: String, val atMs: Long)

/**
 * Inbox: memory only, at most [capacity] records, the oldest dropped when full; updates on the same notification key keep only the newest (moved to the newest position).
 * Some apps (WeChat, for example) repost the same notification for every new message, changing only the text, without a conversation-style message list:
 * for such notifications the different texts seen over time are also recorded per key (oldest to newest, at most [historyLimit], skipping one equal to the previous), so that earlier messages are not overwritten.
 * Notifications with a message list carry the earlier messages themselves and are not recorded separately.
 * Two counts for the day are also kept: received (passed the whitelist) and after filtering (passed filtering and dedup and entered the inbox); they restart from zero on a new day.
 */
class NoticeInbox(
    private val capacity: Int = DEFAULT_CAPACITY,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val historyLimit: Int = HISTORY_LIMIT,
) {
    /**
     * [records] oldest to newest, each the latest state of its key; [day] is the day the counts belong to (epoch day of the local date).
     * [history] gives per key the texts seen over time for notifications without a message list (oldest to newest; the last one is the record's current text).
     */
    data class Snapshot(
        val records: List<NoticeRecord>,
        val day: Long,
        val received: Int,
        val kept: Int,
        val history: Map<String, List<NoticeLine>> = emptyMap(),
    )

    private val records = LinkedHashMap<String, NoticeRecord>()
    private val history = HashMap<String, List<NoticeLine>>()
    private var day = today()
    private var received = 0
    private var kept = 0
    private val mutable = MutableStateFlow(Snapshot(emptyList(), day, 0, 0))
    val state: StateFlow<Snapshot> = mutable.asStateFlow()

    /** A notification that passed the whitelist arrived (whether or not it is kept later). */
    @Synchronized fun noteReceived() {
        rollDay()
        received++
        publish()
    }

    /** Adds a record that has been filtered and deduplicated. */
    @Synchronized fun add(record: NoticeRecord) {
        rollDay()
        kept++
        records.remove(record.key)
        records[record.key] = record
        remember(record)
        while (records.size > capacity) records.remove(records.keys.first())
        dropOrphanHistory()
        publish()
    }

    /** A notification the user has already seen (opened or dismissed). */
    @Synchronized fun remove(key: String) {
        history.remove(key)
        if (records.remove(key) != null) publish()
    }

    /**
     * Reconciles with the notification shade: [active] is the keys of all notifications currently in the shade, and records not among them are removed (handled by the user while the screen was locked, withdrawn by the app,
     * timed out: the listener was unbound during that time and got no removal callbacks). Returns how many were removed. Only a shade that was read successfully can be used: failing to read it is not "empty".
     */
    @Synchronized fun retainKeys(active: Set<String>): Int {
        val gone = records.keys.filter { it !in active }
        if (gone.isEmpty()) return 0
        gone.forEach { records.remove(it); history.remove(it) }
        publish()
        return gone.size
    }

    /** When an app is unchecked, its records are removed too. */
    @Synchronized fun removePackages(keep: (String) -> Boolean) {
        if (records.values.removeAll { !keep(it.packageName) }) {
            dropOrphanHistory()
            publish()
        }
    }

    @Synchronized fun clear() {
        records.clear()
        history.clear()
        publish()
    }

    @Synchronized fun snapshot(): Snapshot {
        rollDay()
        publish()
        return mutable.value
    }

    /** Those with a message list are not recorded separately (and what was recorded before is dropped); text equal to the previous piece is not recorded; only the latest [historyLimit] are kept. */
    private fun remember(record: NoticeRecord) {
        if (record.messages.isNotEmpty()) {
            history.remove(record.key)
            return
        }
        val before = history[record.key].orEmpty()
        val last = before.lastOrNull()
        // Each piece in a group carries who said it (see [NoticeRecord.said])
        if (last != null && last.title == record.title && last.text == record.said) return
        history[record.key] = (before + NoticeLine(record.title, record.said, record.postedAtMs)).takeLast(historyLimit)
    }

    /** Keys whose record is gone (pushed out when full, removed by package name) do not keep their text history either. */
    private fun dropOrphanHistory() {
        history.keys.retainAll(records.keys)
    }

    private fun today(): Long = Instant.ofEpochMilli(clock()).atZone(zone()).toLocalDate().toEpochDay()

    private fun rollDay() {
        val now = today()
        if (now != day) { day = now; received = 0; kept = 0 }
    }

    private fun publish() {
        mutable.value = Snapshot(records.values.toList(), day, received, kept, HashMap(history))
    }

    companion object {
        const val DEFAULT_CAPACITY = 200
        const val HISTORY_LIMIT = 10
    }
}
