// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

/**
 * The relock obligation left after a task unlocked the phone. On unlock, record the main screen's accessibility interaction count as the baseline;
 * the obligation stays pending until the system confirms it is locked again, so a relock that was refused or didn't take effect can be retried.
 * Relock only after all tasks have ended and main-screen interaction is back at the baseline (the user didn't keep using it); if there was new interaction during the wait, first wait for a period of idleness,
 * and when the idle period ends, take the count at that time as the new baseline and decide again.
 */
internal class TaskRelock {
    private var baseline: Long? = null

    @Synchronized fun hasPending() = baseline != null

    /** A task-driven unlock finished: [interactions] is the current main-screen interaction count. When an obligation is already pending, the baseline is not moved. */
    @Synchronized fun unlocked(interactions: Long) { if (baseline == null) baseline = interactions }

    /** The system confirmed it is locked: the obligation is settled. */
    @Synchronized fun confirmed() { baseline = null }

    /** The idle wait ended: only when there was no new interaction during it ([start] == [current]) take the current count as the new baseline; if it changed, don't. */
    @Synchronized fun acceptIdle(start: Long, current: Long): Boolean {
        if (baseline == null || start != current) return false
        baseline = current
        return true
    }

    @Synchronized fun decide(runsRemain: Boolean, locked: Boolean, interactions: Long, canLock: Boolean): Decision {
        val recorded = baseline ?: return Decision.NONE
        if (runsRemain) return Decision.WAIT
        if (locked) { baseline = null; return Decision.NONE }
        return when {
            !canLock -> Decision.WARN
            interactions != recorded -> Decision.WAIT_IDLE
            else -> Decision.LOCK
        }
    }

    enum class Decision { NONE, WAIT, WAIT_IDLE, WARN, LOCK }
}
