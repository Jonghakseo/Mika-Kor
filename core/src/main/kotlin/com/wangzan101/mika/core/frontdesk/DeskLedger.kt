// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.frontdesk

/** One task dispatched by the front desk: [words] is the user's own words at dispatch, [at] is the dispatch time. */
data class DeskTaskEntry(val taskId: String, val title: String, val words: String, val at: Long)

/** The tasks the front desk dispatched in this conversation, in dispatch order; used to prevent duplicate dispatches and to check task IDs. Thread-safe. */
class DeskLedger {
    /** Each entry and its dedupe key (which task the front desk asked for; by default just the user's own words). */
    private val entries = mutableListOf<Pair<DeskTaskEntry, String>>()

    @Synchronized
    fun add(entry: DeskTaskEntry, asked: String = entry.words) {
        entries += entry to asked.trim()
    }

    @Synchronized
    fun all(): List<DeskTaskEntry> = entries.map { it.first }

    @Synchronized
    fun get(taskId: String): DeskTaskEntry? = entries.firstOrNull { it.first.taskId == taskId }?.first

    /** The most recent entry dispatched at or after [since] with the same dedupe key (ignoring leading and trailing whitespace); null if none. */
    @Synchronized
    fun find(asked: String, since: Long): DeskTaskEntry? {
        val key = asked.trim()
        return entries.lastOrNull { (entry, k) -> entry.at >= since && k == key }?.first
    }
}
