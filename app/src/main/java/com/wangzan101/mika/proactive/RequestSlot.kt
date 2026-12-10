// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.proactive

/**
 * The "request slot" shared by triage and digests: Proactive sends only one background request at a time.
 *
 * If each side managed its own in-flight request, they would each send one at the same time when both happen to be due: an extra connection, and each checking the budget on its own. So whoever wants to send first checks whether this slot
 * is held by the other, and waits if so; when the other finishes sending (or is canceled) it tells the waiters to look again ([wakeOthers]): nothing else will wake them.
 * No preemption: what is already being sent runs to completion. Whose turn it is after a request finishes: triage first (notices are visible to the user). After triage finishes it first checks whether it has more
 * to send, then wakes digests; after digests finish they wake triage first, then check themselves. When the slot is free and both are due at once, whoever looks first sends first, with no other ordering.
 *
 * Not thread-safe: all used on ProactiveRuntime's serial coroutine. When used on their own (tests, or only one side on), each side has its own slot, independent of the other.
 */
internal class RequestSlot {
    private var holder: Any? = null
    private val wakers = LinkedHashMap<Any, () -> Unit>()

    /** The slot is held by someone else. */
    fun heldByOther(who: Any): Boolean = holder != null && holder !== who

    fun take(who: Any) {
        check(!heldByOther(who)) { "another background request is in flight" }
        holder = who
    }

    /** Release (left alone if not held by the caller). */
    fun release(who: Any) {
        if (holder === who) holder = null
    }

    /** [wake]: tells [who] to look again after someone else releases the slot. */
    fun listen(who: Any, wake: () -> Unit) {
        wakers[who] = wake
    }

    fun unlisten(who: Any) {
        wakers.remove(who)
    }

    /** Tells every waiter except [who] to look again. */
    fun wakeOthers(who: Any) {
        wakers.filterKeys { it !== who }.values.toList().forEach { it() }
    }
}
