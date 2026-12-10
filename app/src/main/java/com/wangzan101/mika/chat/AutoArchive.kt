// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat

/**
 * Auto-archive: conversations with no new messages for too long are moved to the archive (same as manual archiving, restorable at any time in the archive view).
 * Off by default; the number of days is chosen in Settings › Data › Auto-archive chats.
 */
object AutoArchive {
    /** The selectable "archive after this many days without new messages" values; 0 means off. */
    val DAYS = listOf(0, 7, 30, 90, 180)

    /** How long without new messages counts as "too long": counted from this moment [days] days ago. */
    fun cutoff(days: Int, now: Long): Long = now - days * DAY_MS

    /**
     * Pick from [all] the ones to archive this time: not archived yet, not pinned, last changed before [cutoff],
     * and not manually unarchived recently (a manually restored conversation only counts as quiet again if it was restored before [cutoff]).
     * Those in [keep] are left alone (running tasks, the conversation the user is looking at right now).
     */
    fun candidates(all: List<ConversationSummary>, cutoff: Long, keep: Set<String> = emptySet()): List<String> =
        all.asSequence()
            .filter { it.archivedAt == null && it.pinnedAt == null }
            .filter { it.updatedAt < cutoff }
            .filter { it.restoredAt == null || it.restoredAt < cutoff }
            .filter { it.id !in keep }
            .map { it.id }
            .toList()

    /**
     * Run once according to the setting and return how many were archived. Judged by message time; old records without a time fall back to the file time;
     * when a new turn is written later, it is unarchived automatically, as with manual archiving (see [ConversationStore.append]).
     */
    fun run(
        store: ConversationStore,
        days: Int,
        running: Collection<String> = emptyList(),
        currentId: String? = null,
        now: Long = System.currentTimeMillis(),
        isRunning: (String) -> Boolean = { false },
    ): Int {
        if (days <= 0) return 0
        val keep = running.toSet() + listOfNotNull(currentId)
        val cutoff = cutoff(days, now)
        return store.autoArchiveCandidates().asSequence()
            .filter { it.id !in keep }
            .count { store.archiveIfStillEligible(it, cutoff, at = now, isRunning = isRunning) }
    }

    private const val DAY_MS = 24L * 60 * 60 * 1000
}
