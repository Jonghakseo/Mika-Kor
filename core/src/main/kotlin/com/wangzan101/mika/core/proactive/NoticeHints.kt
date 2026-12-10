// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.proactive

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * One "worth a look" item: what the record looked like when triaged as [TriageDecision.Surface], and the reason the model wrote. All the text comes from notifications (and the model) and is shown only as plain text.
 * [seen] means the user opened the hints and it has been written into the hint conversation.
 */
data class NoticeHint(
    val key: String,
    val packageName: String,
    val postedAtMs: Long,
    val title: String,
    val text: String,
    val reason: String,
    val seen: Boolean = false,
)

/** The user's reactions to hints, counted per app (memory only; for now only displayed, affects no behavior). */
data class HintFeedback(
    /** Opened while the hint was still there (seen). */
    val seen: Int = 0,
    /** Before opening the hints, the user opened or dismissed that notification in the notification shade. */
    val dismissedUnseen: Int = 0,
)

/**
 * The items that are "worth a look and not yet seen": pure logic, memory only, touches nothing besides notifications.
 *
 * Fed inbox records and triage results by [sync] (only those whose post time matches and that were judged worth a look count); [list] is the hints still in the inbox (newest first, at most [limit]),
 * [unseen] is how many of them have not been seen yet (the number on the capsule).
 * - Opening the hints ([markSeen]): the items written into the hint conversation are marked seen and the count goes to zero; they stay in [list] (used for the count on the Proactive page).
 * - When a record leaves the inbox (the user opened or dismissed the notification, the app was unchecked, the feature was turned off), its hint goes too; ones the user opened or dismissed are noted via [dismissed] first.
 * - Triage turned off (triageOn of [sync] is false): the list is cleared; the record of how far was seen is kept, so seen items do not pop up again when it is turned back on.
 * - Feedback counts ([State.feedback]) live with the process and are not cleared when the feature is turned off (for now only two numbers shown on the Proactive page).
 * - The same key judged worth a look again: after it was seen, it counts as new only if the notification's post time is newer than the seen one.
 * - The notification was updated and the new version is not triaged yet (or triage failed): the old item stays for now; if triage finds it not worth a look, it is removed.
 * - Beyond [limit] items, the oldest is pushed out, not counted, and does not pop up again later (unless that notification is updated again and judged worth a look again).
 */
class NoticeHints(private val limit: Int = LIMIT) {
    data class State(val list: List<NoticeHint> = emptyList(), val feedback: Map<String, HintFeedback> = emptyMap()) {
        val unseen: Int get() = list.count { !it.seen }
        val seenTotal: Int get() = feedback.values.sumOf { it.seen }
        val dismissedUnseenTotal: Int get() = feedback.values.sumOf { it.dismissedUnseen }
    }

    private val items = HashMap<String, NoticeHint>()
    /** For each key, the post time of the seen one: the same key with a post time no newer than it no longer counts as a new hint. */
    private val acked = HashMap<String, Long>()
    private val feedback = HashMap<String, HintFeedback>()
    private val mutable = MutableStateFlow(State())
    val state: StateFlow<State> = mutable.asStateFlow()

    /** The inbox or triage results changed: [marks] is keyed by notification key and only counts when the post time matches the record. */
    @Synchronized fun sync(records: List<NoticeRecord>, marks: Map<String, TriageMark>, triageOn: Boolean) {
        val byKey = records.associateBy { it.key }
        items.keys.retainAll(byKey.keys)
        acked.keys.retainAll(byKey.keys)
        if (!triageOn) {
            items.clear()
            publish()
            return
        }
        for (r in records) {
            val mark = marks[r.key]?.takeIf { it.postedAtMs == r.postedAtMs }
            val verdict = (mark as? TriageMark.Done)?.verdict
            val old = items[r.key]
            if (verdict == null) continue // Not triaged yet or failed: the old item (if any) stays for now
            if (verdict.decision != TriageDecision.Surface) {
                items.remove(r.key)
                continue
            }
            if (old != null && old.postedAtMs >= r.postedAtMs) continue
            if ((acked[r.key] ?: Long.MIN_VALUE) >= r.postedAtMs) continue
            items[r.key] = NoticeHint(r.key, r.packageName, r.postedAtMs, r.title, r.said, verdict.reason)
        }
        trim()
        publish()
    }

    /** The user opened or dismissed this notification in the notification shade (the inbox then removes it): if not yet seen, note "handled without looking". */
    @Synchronized fun dismissed(key: String) {
        val h = items.remove(key) ?: return
        if (!h.seen) bump(h.packageName) { it.copy(dismissedUnseen = it.dismissedUnseen + 1) }
        acked.remove(key)
        publish()
    }

    /** This notification should not have been taken in (recognized as a live update reposted again and again, see [LiveUpdates]): remove the hint. The user did not handle it, so "handled without looking" is not noted. */
    @Synchronized fun withdraw(key: String) {
        if (items.remove(key) == null) return
        acked.remove(key)
        publish()
    }

    /**
     * The user opened the hints, and the [shown] items have been written into the hint conversation: mark them seen. Only those whose key and post time both match count:
     * if the same notification was updated again, or a new hint came in, while writing, those have not been shown to the user yet and still count as unseen.
     */
    @Synchronized fun markSeen(shown: List<NoticeHint>) {
        var changed = false
        for (s in shown) {
            val h = items[s.key] ?: continue
            if (h.seen || h.postedAtMs != s.postedAtMs) continue
            items[s.key] = h.copy(seen = true)
            acked[s.key] = maxOf(acked[s.key] ?: Long.MIN_VALUE, h.postedAtMs)
            bump(h.packageName) { it.copy(seen = it.seen + 1) }
            changed = true
        }
        if (changed) publish()
    }

    /** Keeps only the newest [limit] (by post time); those pushed out are treated as expired and marked handled (they do not pop up again, unless that notification is updated again). */
    private fun trim() {
        if (items.size <= limit) return
        items.values.sortedByDescending { it.postedAtMs }.drop(limit).forEach {
            items.remove(it.key)
            acked[it.key] = maxOf(acked[it.key] ?: Long.MIN_VALUE, it.postedAtMs)
        }
    }

    private inline fun bump(pkg: String, f: (HintFeedback) -> HintFeedback) {
        feedback[pkg] = f(feedback[pkg] ?: HintFeedback())
    }

    private fun publish() {
        mutable.value = State(items.values.sortedByDescending { it.postedAtMs }, HashMap(feedback))
    }

    companion object {
        const val LIMIT = 50
    }
}
