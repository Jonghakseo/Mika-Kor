// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.proactive

import kotlinx.serialization.Serializable

/**
 * A piece of notification text received. [title] is the conversation name (a person or group, or something like "到账通知" (payment received)), [sender] is who spoke in a group (null if none),
 * [text] is what was said. All of it is written by other apps and other people.
 *
 * [keyId] is the hash of the notification key ([NoticeDedup.idOf]; the original key cannot be worked out from it), [sig] is the fingerprint of this piece's content, [styled] says it came from a conversation-style notification:
 * these three are only used to tell "whether this piece of this notification has been recorded", and since they are stored, it is still recognized after a restart.
 */
@Serializable
data class NoticeEntry(
    val packageName: String,
    val atMs: Long,
    val title: String,
    val sender: String? = null,
    val text: String,
    val keyId: String = "",
    val sig: Int = 0,
    val styled: Boolean = false,
    /** A segment digest has already been made for this piece (level 1, see [NoticeNotes]); a failed digest also counts as made, and it is not sent again. */
    val noted: Boolean = false,
    /** Group chat (true), private chat (false), null if it cannot be told (see [NoticeRecord.group]). */
    val group: Boolean? = null,
)

/**
 * What the notification journal looks like when stored: [sinceMs] is when this copy started recording, [entries] oldest to newest;
 * [cutMs] is the time of the latest piece among those pushed out because the count was full (0 if none was pushed out).
 */
@Serializable
data class NoticeJournalData(val version: Int = 1, val sinceMs: Long, val entries: List<NoticeEntry> = emptyList(), val cutMs: Long = 0)

/**
 * Notification journal (level 0 of the daily digest): records each piece of notification text taken in, in time order (already through the whitelist, filtering, dedup, cleaning and splitting).
 * Unlike [NoticeInbox], what is here stays after the user opens or dismisses a notification: "what came in today" reads from this.
 *
 * Pure logic, not thread-safe (used on the serial coroutine of ProactiveRuntime). Whether and when to persist is up to the caller ([data] gives the form to store,
 * and passing it back at construction continues from last time). Notifications are not read while the screen is locked (after unlock only those still in the shade can be recovered), so [sinceMs] records when this copy started,
 * and readers have to make clear "since what time, possibly incomplete".
 *
 * Keeps only the last [keepMs] ([expire]; someone has to call it even when no new notifications come), at most [capacity] entries, the oldest dropped when full.
 *
 * The same content in the same notification is recorded only once: conversation-style notifications carry the previous few messages on every repost and are matched by (who said it, text, time);
 * other notifications (WeChat and QQ repost the same notification for every new message) are matched by conversation name, speaker and text, and not recorded if equal to this notification's previous one.
 * What they are matched by ([NoticeEntry.keyId], [NoticeEntry.sig]) is stored with the entry, so after a restart the same notification reposted verbatim is not recorded again.
 */
class NoticeJournal(
    data: NoticeJournalData? = null,
    private val capacity: Int = CAPACITY,
    private val keepMs: Long = KEEP_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val entries = ArrayDeque<NoticeEntry>()

    /** When this copy started recording (when it was first created, or the time of the last [clear]). */
    var sinceMs: Long = data?.sinceMs ?: clock()
        private set

    /** The time of the latest piece among those pushed out because the count was full; 0 if none was pushed out. */
    private var cutMs: Long = data?.cutMs ?: 0L

    /** From when this copy is complete: the time recording started, or, if old entries were pushed out because the count was full, after those pushed out. */
    val completeSinceMs: Long get() = maxOf(sinceMs, cutMs)

    /**
     * Whether the copy read in contained anything past the retention period (already removed from memory at construction). If so, the file still holds them:
     * the reader must store once right away, otherwise [expire] will never report "changed" later, and the expired text stays in the file forever.
     */
    val expiredOnLoad: Boolean

    init {
        expiredOnLoad = if (data != null) {
            entries.addAll(data.entries)
            expire()
        } else false
    }

    val size: Int get() = entries.size

    fun data(): NoticeJournalData = NoticeJournalData(sinceMs = sinceMs, entries = entries.toList(), cutMs = cutMs)

    /** Records the new content of a cleaned, split record. Returns how many new pieces were recorded. */
    fun add(record: NoticeRecord): Int {
        val keyId = NoticeDedup.idOf(record.key)
        var added = 0
        if (record.messages.isNotEmpty()) {
            val seen = entries.filterTo(ArrayList()) { it.styled && it.keyId == keyId }
            for (m in record.messages) {
                if (m.text.isBlank()) continue
                val sig = listOf(m.sender, m.text, m.atMs).hashCode()
                // The fingerprint is only 32 bits, so two different lines can collide: on a collision compare the original text again (the journal keeps it), and only count it as recorded if it really is the same
                if (seen.any { it.sig == sig && it.sender == m.sender && it.text == m.text }) continue
                entries += NoticeEntry(
                    // A message's own time is filled in by the posting app: if absent, use the notification's post time; one later than the notification (filled in wrongly, or deliberately set in the future) also uses the notification's time,
                    // otherwise it would never expire, and would be counted toward some future day
                    record.packageName, m.atMs.takeIf { NoticeDedup.trusted(it, record.postedAtMs) }?.coerceAtMost(record.postedAtMs) ?: record.postedAtMs, record.title, m.sender, m.text,
                    keyId = keyId, sig = sig, styled = true, group = record.group,
                )
                seen += entries.last()
                added++
            }
        } else if (record.title.isNotBlank() || record.text.isNotBlank()) {
            val sig = listOf(record.title, record.sender, record.text).hashCode()
            val last = entries.lastOrNull { !it.styled && it.keyId == keyId }
            // Not recorded if equal to this notification's previous one (apps that repost the same notification verbatim for every new message). "Equal" requires the original text to be truly the same (the fingerprint is only 32 bits),
            // and not long apart: half a day or more apart is a new occurrence (the same sentence sent again the next day) and must be recorded, otherwise that day's digest would not have it
            val repeat = last != null && last.sig == sig && last.title == record.title && last.sender == record.sender &&
                last.text == record.text && record.postedAtMs - last.atMs < LearnTuning.REPEAT_WINDOW_MS
            if (!repeat) {
                entries += NoticeEntry(
                    record.packageName, record.postedAtMs, record.title, record.sender, record.text, keyId = keyId, sig = sig, group = record.group,
                )
                added++
            }
        }
        if (added > 0) {
            expire()
            while (entries.size > capacity) cutMs = maxOf(cutMs, entries.removeFirst().atMs)
        }
        return added
    }

    /** From [fromMs] (inclusive) to [toMs] (exclusive), oldest first. */
    fun between(fromMs: Long, toMs: Long): List<NoticeEntry> = entries.filter { it.atMs in fromMs until toMs }.sortedBy { it.atMs }

    /**
     * Which notifications a segment digest line ([DigestNote]) was written from: it only records the app, the conversation name and the start and end times, not which segments, so this returns
     * this app's notifications between [fromMs] and [toMs] (both inclusive); when [title] is not null, only those of this conversation (the conversation name is computed from the title the same way as when the line was stored
     * and compared; see [ContactIdentity.displayName]). It may return a few more segments than the line was based on (ones in the same period that were not cited). Oldest first.
     */
    fun around(packageName: String, title: String?, fromMs: Long, toMs: Long): List<NoticeEntry> = entries
        .filter { it.packageName == packageName && it.atMs in fromMs..toMs && (title == null || ContactIdentity.displayName(it.title) == title) }
        .sortedBy { it.atMs }

    // ---- Used by the segment digest (level 1): which segments have not been digested yet ----

    /** How many segments have not been digested yet. */
    val pendingCount: Int get() = entries.count { !it.noted }

    /**
     * Which app is due for a digest now: only the not-yet-digested segments of apps that [eligible] accepts count; an app is due once it has [dueCount] segments, or once its oldest segment is older than [dueAgeMs].
     * When several are due, the oldest one goes first. null when none is due. No timer: the caller asks when something happens.
     */
    fun due(nowMs: Long, eligible: (String) -> Boolean, dueCount: Int, dueAgeMs: Long): String? = entries
        .filter { !it.noted && eligible(it.packageName) }
        .groupBy { it.packageName }
        .filter { (_, list) -> list.size >= dueCount || nowMs - list.minOf { it.atMs } >= dueAgeMs }
        .minByOrNull { (_, list) -> list.minOf { it.atMs } }
        ?.key

    /** Whether there are still undigested segments (of apps that [eligible] accepts) from [fromMs] (inclusive) to [toMs] (exclusive): if so, the daily digest for this period waits. */
    fun hasPending(fromMs: Long, toMs: Long, eligible: (String) -> Boolean): Boolean =
        entries.any { !it.noted && it.atMs in fromMs until toMs && eligible(it.packageName) }

    /** This app's segments not yet digested, oldest first, at most [limit]. */
    fun pending(packageName: String, limit: Int): List<NoticeEntry> =
        entries.filter { !it.noted && it.packageName == packageName }.sortedBy { it.atMs }.take(limit)

    /** The segments in [done] have had their segment digest (whether it succeeded or not). Returns true if anything changed. */
    fun markNoted(done: List<NoticeEntry>): Boolean {
        if (done.isEmpty()) return false
        val ids = done.mapTo(HashSet()) { identity(it) }
        var changed = false
        for (i in entries.indices) {
            val e = entries[i]
            if (!e.noted && identity(e) in ids) {
                entries[i] = e.copy(noted = true)
                changed = true
            }
        }
        return changed
    }

    private fun identity(e: NoticeEntry) = listOf(e.packageName, e.keyId, e.sig, e.atMs, e.styled)

    /** Removes the ones past the retention period. Returns true if anything was removed. Not only called when a new notification arrives: expired ones must be deleted even when no new notification comes. */
    fun expire(): Boolean = removeBefore(clock() - keepMs)

    /** Removes those before [beforeMs] (past the retention period, or of a day that has been fully digested). Returns true if anything was removed. */
    fun removeBefore(beforeMs: Long): Boolean = entries.removeAll { it.atMs < beforeMs }

    /** When an app is no longer digested (unchecked, disabled, set not to learn from, or its data cleared), its records are removed too. Returns true if anything was removed. */
    fun removePackages(keep: (String) -> Boolean): Boolean = entries.removeAll { !keep(it.packageName) }

    /**
     * This key ([keyId] is a hash of the notification key) is actually a status display that is reposted over and over (see [LiveUpdates]): removes its segments recorded from [sinceMs] on that have not had a segment digest yet.
     * Earlier ones (normal notifications on the same key before) and ones already digested are left alone (their lines are already written, and the text stays as their basis). Returns true if anything was removed.
     */
    fun removeKey(keyId: String, sinceMs: Long, untilMs: Long = Long.MAX_VALUE): Boolean =
        entries.removeAll { it.keyId == keyId && !it.noted && it.atMs in sinceMs..untilMs }

    /** Which apps' notification text is kept now (package names only, no content). */
    fun packages(): Set<String> = entries.mapTo(LinkedHashSet()) { it.packageName }

    /** Clears everything and starts recording again from now. */
    fun clear() {
        entries.clear()
        sinceMs = clock()
        cutMs = 0L
    }

    companion object {
        const val CAPACITY = 2_000
        /** How long the text is kept: today and yesterday. */
        const val KEEP_MS = 48 * 3_600_000L
    }
}
