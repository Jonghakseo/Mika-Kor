// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import com.wangzan101.mika.cap.web.TabBudget
import com.wangzan101.mika.core.screen.uistate.AppWait
import com.wangzan101.mika.takeover.TakeoverQueue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.locks.ReentrantLock

/** In-process entry point for shared resources. TaskCenter manages the run queue; this class manages resources that runs compete for. */
class ResourceScheduler(
    val tabBudget: TabBudget = TabBudget(),
    val takeoverQueue: TakeoverQueue = TakeoverQueue(),
    val clipboard: ReentrantLock = ReentrantLock(true),
) {
    /** App (package name; a copy in another user is written as "package name@user") -> the task holding it. */
    private val apps = HashMap<String, String>()
    /** Task waiting for another task to release an app -> the app it is waiting for. */
    private val waiting = HashMap<String, String>()
    /** Incremented whenever a task releases an app it held: waiting tasks look again right away instead of waiting for the next poll. */
    private val released = MutableStateFlow(0L)

    /** Reserving and checking happen under the same lock; taking over is allowed when the app has been released or closed by the other task. */
    @Synchronized
    fun reserveApp(packageName: String, owner: String, holderActive: (String) -> Boolean, stillUsed: () -> Boolean): Boolean {
        if (!appFree(packageName, owner, holderActive, stillUsed)) return false
        apps[packageName] = owner
        return true
    }

    /** Whether [owner] can take [packageName] at this moment: nobody holds it, it holds it itself, or the holding task is gone or no longer uses it ([stillUsed] is false). Only checks, does not take. */
    @Synchronized
    fun appFree(packageName: String, owner: String, holderActive: (String) -> Boolean, stillUsed: () -> Boolean): Boolean {
        val holder = apps[packageName]
        return holder == null || holder == owner || !holderActive(holder) || !stillUsed()
    }

    @Synchronized fun releaseOwner(owner: String) {
        waiting.remove(owner)
        if (apps.values.removeAll { it == owner }) released.value++
    }

    @Synchronized fun appHolder(packageName: String): String? = apps[packageName]

    /**
     * [owner] waits for [packageName] to be released, for at most [timeoutMs]. [free] is the caller's full check (besides the registry it also looks at whether the app is on another screen);
     * it looks every [pollMs], and again right away when a task releases an app. Only waits, does not take: once it is free, the caller takes and opens it itself.
     *
     * No waiting on each other: when the task holding it (following "who is waiting for an app held by whom" all the way down) ends up waiting for an app held by [owner],
     * returns [AppWait.WouldDeadlock]; checking and registering happen under the same lock, so when two tasks start waiting at once, the later one sees the earlier one.
     * [holderActive] tells whether the holding task still exists (one that is gone does not count as holding).
     */
    suspend fun awaitApp(
        packageName: String, owner: String, timeoutMs: Long,
        holderActive: (String) -> Boolean, free: suspend () -> Boolean, pollMs: Long = POLL_MS,
    ): AppWait {
        if (!startWaiting(owner, packageName, holderActive)) return AppWait.WouldDeadlock
        try {
            return withTimeoutOrNull(timeoutMs) {
                while (!free()) {
                    val seen = released.value
                    withTimeoutOrNull(pollMs) { released.first { it != seen } }
                }
                AppWait.Free
            } ?: AppWait.TimedOut
        } finally {
            stopWaiting(owner)
        }
    }

    @Synchronized private fun startWaiting(owner: String, packageName: String, holderActive: (String) -> Boolean): Boolean {
        if (wouldDeadlock(owner, packageName, holderActive)) return false
        waiting[owner] = packageName
        return true
    }

    @Synchronized private fun stopWaiting(owner: String) {
        waiting.remove(owner)
    }

    /** Starting from the holder of [packageName], follow "whose app is it waiting for" down the chain; getting back to [owner] means they are waiting on each other. */
    private fun wouldDeadlock(owner: String, packageName: String, holderActive: (String) -> Boolean): Boolean {
        fun holderOf(pkg: String) = apps[pkg]?.takeIf(holderActive)
        var holder = holderOf(packageName)?.takeIf { it != owner } ?: return false
        val seen = HashSet<String>()
        while (seen.add(holder)) {
            val next = holderOf(waiting[holder] ?: return false) ?: return false
            if (next == owner) return true
            holder = next
        }
        return false
    }

    private companion object {
        /** An app on another screen closing by itself does not notify this class: look again after this long. */
        const val POLL_MS = 1_000L
    }
}
