// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.proactive

/**
 * Catch up after unlock: of the notifications still in the notification shade, take only those posted after the screen was locked (and after the feature was turned on).
 * Those posted before locking were already received in real time while unlocked; any backlog from before the feature was turned on is not taken at all.
 */
object CatchUp {
    fun select(active: List<NoticeRecord>, enabledAtMs: Long, lastLockedAtMs: Long): List<NoticeRecord> {
        val since = maxOf(enabledAtMs, lastLockedAtMs)
        return active.filter { it.postedAtMs > since }.sortedBy { it.postedAtMs }
    }
}
