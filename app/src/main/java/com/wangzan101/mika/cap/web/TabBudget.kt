// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.web

/**
 * Limit shared by the web tabs of all tasks in the process (at most [max] globally): each task has a tab pool, and each pool joins as a [Member].
 * "Recently used" uses this same clock, so it can tell across tasks which one has gone unused longest. Member methods are all called on the main thread.
 */
class TabBudget(val max: Int = DEFAULT_MAX) {
    interface Member {
        fun tabCount(): Int
        /** The tab unused for the longest that may be closed (ID, time last used); locked ones (under takeover) and [except] do not count. null when there is none. */
        fun oldestSpare(except: String?): Pair<String, Long>?
        /** Closes it because of the global limit (emits a "limit" event). */
        fun evictForBudget(tabId: String)
    }

    private val members = mutableListOf<Member>()
    private var clock = 0L

    @Synchronized fun tick(): Long = ++clock

    @Synchronized fun join(m: Member) {
        if (members.none { it === m }) members += m
    }

    @Synchronized fun leave(m: Member) {
        members.removeAll { it === m }
    }

    fun total(): Int = snapshot().sumOf { it.tabCount() }

    fun full(): Boolean = total() >= max

    /** Closes the tab unused for the longest across all tasks that may be closed; returns false when there is nothing to close. */
    fun evictOldest(except: String?): Boolean {
        val victim = snapshot().mapNotNull { m -> m.oldestSpare(except)?.let { m to it } }.minByOrNull { it.second.second } ?: return false
        victim.first.evictForBudget(victim.second.first)
        return true
    }

    @Synchronized private fun snapshot() = members.toList()

    companion object {
        const val DEFAULT_MAX = 8
    }
}
