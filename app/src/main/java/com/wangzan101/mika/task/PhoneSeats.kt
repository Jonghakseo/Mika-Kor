// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import kotlinx.coroutines.CompletableDeferred

/**
 * Phone seats: the slots for "operating the phone at the same time" (see docs/design/specs/2026-11-28-phone-seats-design.md).
 * Chatting, browsing web pages and running the sandbox take no seat; a task calls [take] when it first touches the phone and [release] when it finishes.
 *
 * - The seat count is read fresh from [count] every time; when the setting is lowered, seats already taken are not seized, but freed seats are no longer given to waiters until the number held drops below the new limit.
 * - When full, waiters queue first come, first served; a cancelled waiter is removed from the queue, and if a seat was already given to it, the seat passes to the next one and is not lost.
 * - All reads and changes happen inside `synchronized(this)`; the onWait of [take] is called outside the lock (the caller publishes UI state in it).
 */
class PhoneSeats(private val count: () -> Int) {
    private class Waiter(val owner: String) {
        val granted = CompletableDeferred<Unit>()
    }

    /** Ordered by when the seat was taken. */
    private val holding = LinkedHashSet<String>()
    private val queue = ArrayDeque<Waiter>()

    /**
     * Takes a seat for [owner]. Returns at once if it already holds one; takes a free seat immediately if there is one (and nobody is queued);
     * otherwise calls [onWait] once with the current holders (in the order they took seats), then suspends in the queue and returns when its turn comes.
     */
    suspend fun take(owner: String, onWait: (holders: List<String>) -> Unit) {
        val woken: List<Waiter>
        // Null means a seat was already obtained; otherwise the waiter put in the queue and the holders at that time.
        val queued: Pair<Waiter, List<String>>?
        synchronized(this) {
            if (owner in holding) return
            woken = fill()
            // fill may have just given a seat to the same owner waiting in the queue.
            queued = if (owner in holding) {
                null
            } else if (queue.isEmpty() && holding.size < count()) {
                holding += owner
                null
            } else {
                val waiter = Waiter(owner)
                queue.addLast(waiter)
                waiter to holding.toList()
            }
        }
        wake(woken)
        val (waiter, snapshot) = queued ?: return
        var got = false
        try {
            onWait(snapshot)
            waiter.granted.await()
            got = true
        } finally {
            if (!got) {
                // Cancelled (or onWait threw): remove it if it is still in the queue; if the seat was already given to it, release it and pass it to the next one.
                val next = synchronized(this) {
                    if (!queue.remove(waiter) && holding.remove(waiter.owner)) fill() else emptyList()
                }
                wake(next)
            }
        }
    }

    /** Releases the seat of [owner] (no error if it holds none); the freed seat goes to waiters first come, first served. */
    fun release(owner: String) {
        val woken = synchronized(this) {
            if (holding.remove(owner)) fill() else emptyList()
        }
        wake(woken)
    }

    fun holders(): List<String> = synchronized(this) { holding.toList() }

    fun waiting(): List<String> = synchronized(this) { queue.map { it.owner } }

    fun holds(owner: String): Boolean = synchronized(this) { owner in holding }

    /** Inside the lock, assigns free seats to waiters in queue order and returns the ones to wake; waking happens outside the lock. */
    private fun fill(): List<Waiter> {
        val woken = mutableListOf<Waiter>()
        while (queue.isNotEmpty()) {
            val head = queue.first()
            // When the same owner already holds a seat, it does not take another one; let it through.
            if (head.owner !in holding) {
                if (holding.size >= count()) break
                holding += head.owner
            }
            queue.removeFirst()
            woken += head
        }
        return woken
    }

    private fun wake(woken: List<Waiter>) {
        woken.forEach { it.granted.complete(Unit) }
    }
}
