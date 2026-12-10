// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.proactive

/**
 * What the listener should do on lock / unlock: pure logic; [ProactiveRuntime] only carries out the returned actions.
 *
 * A "locked" spell runs from the first time it is seen locked until unlock is seen; the lock time is recorded only once, at the start of the spell.
 * When the service skips a notification because the phone is locked, that also counts as seeing it locked, and moves the lock time back to before that notification:
 * if the broadcast arrives late, notifications posted after locking but before the lock time was recorded can still be caught up after unlock.
 * If the process started while locked: reuse the stored lock time (earlier, so it only catches up more; duplicates are blocked by dedup).
 *
 * Catch-up is "owed": it becomes owed when a locked spell starts and on [start]. Issuing [Action.CatchUp] only tells the caller to read the notification shade;
 * it counts as paid only once the read succeeded and the caller says so ([caughtUp]): reading the shade can fail (listener just disconnected, system throws), and then that catch-up achieved nothing:
 * if issuing the action counted as paid, the next lock would move the lock time later, the batch still in the shade would fall before it and could never be caught up.
 * While owed, retry whenever there is a chance ([retry]).
 * While owed, a new locked spell does not move the lock time later (locked again after unlock but before the listener connected: that catch-up hasn't run, and moving it later would miss notifications posted in between);
 * skipped notifications can still move it earlier.
 */
class ProactiveLockPolicy(lockedAtMs: Long) {
    sealed interface Action {
        /** Persist the lock time (catch-up is computed from it). */
        data class PersistLockedAt(val atMs: Long) : Action
        /** Ask the system to unbind the listener (only meaningful while connected). */
        data object Unbind : Action
        /** Ask the system to rebind the listener. */
        data object Rebind : Action
        /** Read the notification shade once, catching up on what was posted while locked. */
        data object CatchUp : Action
    }

    var lockedAtMs: Long = lockedAtMs
        private set
    var inLockedSpell: Boolean = false
        private set
    /** A catch-up has not been done yet: [lockedAtMs] is the start of the earliest locked spell not yet caught up. */
    var catchUpOwed: Boolean = true
        private set

    /** Start watching the lock state (the feature is turned on, or it is on when the process starts). */
    fun start(locked: Boolean, connected: Boolean): List<Action> {
        // Nothing after the stored lock time has been caught up yet
        catchUpOwed = true
        if (locked) {
            inLockedSpell = true
            return if (connected) listOf(Action.Unbind) else emptyList()
        }
        inLockedSpell = false
        return listOf(if (connected) catchUp() else Action.Rebind)
    }

    fun locked(nowMs: Long, connected: Boolean): List<Action> {
        val out = mutableListOf<Action>()
        if (!inLockedSpell) {
            inLockedSpell = true
            // The previous catch-up is still owed: the lock time stays at the start of that spell
            if (!catchUpOwed) {
                catchUpOwed = true
                lockedAtMs = nowMs
                out += Action.PersistLockedAt(nowMs)
            }
        }
        if (connected) out += Action.Unbind
        return out
    }

    fun unlocked(connected: Boolean): List<Action> {
        if (!inLockedSpell) return emptyList()
        inLockedSpell = false
        // If unbinding failed (still connected) there will be no further "connected", so catch up directly
        return listOf(if (connected) catchUp() else Action.Rebind)
    }

    /** The service saw it locked and skipped a notification posted at [postedAtMs]. */
    fun ignoredWhileLocked(postedAtMs: Long, connected: Boolean): List<Action> {
        val before = postedAtMs - 1
        val out = mutableListOf<Action>()
        if (!inLockedSpell) {
            inLockedSpell = true
            // While a catch-up is owed, only move it earlier
            if (!catchUpOwed || before < lockedAtMs) {
                lockedAtMs = before
                out += Action.PersistLockedAt(before)
            }
            catchUpOwed = true
        } else if (before < lockedAtMs) {
            lockedAtMs = before
            out += Action.PersistLockedAt(before)
        }
        if (connected) out += Action.Unbind
        return out
    }

    /** The system connected the listener: if locked, ask it to unbind; if not, catch up. */
    fun connected(locked: Boolean, nowMs: Long): List<Action> =
        if (locked) locked(nowMs, connected = true) else listOf(catchUp())

    /** Tell the caller to catch up; not paid yet, wait until it says the read succeeded ([caughtUp]). */
    private fun catchUp(): Action = Action.CatchUp

    /** The caller read the notification shade successfully (an empty read counts too): what was owed is paid. */
    fun caughtUp() {
        catchUpOwed = false
    }

    /** Catch-up still owed, not locked now, listener connected: try again. Otherwise do nothing (if locked, wait for unlock; if not connected, wait for the connection; catch-up happens then on its own). */
    fun retry(locked: Boolean, connected: Boolean): List<Action> =
        if (catchUpOwed && !locked && !inLockedSpell && connected) listOf(catchUp()) else emptyList()
}
