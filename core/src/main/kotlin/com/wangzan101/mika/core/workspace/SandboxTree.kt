// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.workspace

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Owner of the `files/sandbox/` tree: anyone who wants to write into the tree gets permission here first. One per process, provided by the app and passed via constructor parameters to the places that write.
 *
 * - [exclusive]: changes the tree's structure or deletes whole parts (install/unpack/replace the root filesystem, reset, clear or delete a workspace; in the app via `SandboxDirs.exclusiveWrite`). When held, nobody else is writing.
 * - [shared]: adds things to the existing tree (skill sync, running commands, web downloads, attachment import). Many can hold it at once,
 *   but it excludes [exclusive]: halfway through a reset's deletion, nobody creates directories in there again (that would make the final rmdir fail with ENOTEMPTY).
 *
 * While someone waits for [exclusive], newly arriving [shared] also queue behind it, so a reset is not starved by a steady stream of commands.
 * If the same coroutine chain already holds it (either kind), taking it again passes straight through, so nested calls don't deadlock themselves.
 *
 * - [lease]: shared for long-lived processes (stdio MCP servers in the sandbox), held for as long as they live, but it can be revoked:
 *   as soon as [exclusive] gets the entry, it revokes all leases (tells holders to stop their processes, and the permission is released right then), so it isn't blocked for tens of minutes by one long-lived process;
 *   a lease someone forgot to close can't block a reset either. After the root filesystem is replaced or the workspace cleared, the process couldn't keep running anyway; stopping it is cleaner than letting it go on in deleted directories.
 */
class SandboxTree {
    /** Needed before starting: [shared] holds it only briefly, [exclusive] holds it throughout, so new readers also wait while a writer is queued. */
    private val entry = Mutex()
    /** Locked while a [shared] is in use. */
    private val noShared = Mutex()
    private val count = Mutex()
    private var holders = 0

    /** Which trees' permissions this coroutine chain holds right now. */
    private class Held(val trees: Set<SandboxTree>) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<Held>
    }

    private suspend fun heldTrees() = currentCoroutineContext()[Held]?.trees.orEmpty()

    suspend fun <T> exclusive(block: suspend () -> T): T {
        val held = heldTrees()
        if (this in held) return block()
        return entry.withLock {
            revokeLeases()
            noShared.withLock { withContext(Held(held + this)) { block() } }
        }
    }

    /** Registered leases (including those still queued); revoked one by one while [exclusive] holds [entry]. */
    private val leases = LinkedHashSet<Lease>()

    /**
     * Long-held shared permission, released on [Lease.close]. When [exclusive] needs it, it first calls [onRevoke] (on an IO thread, may block waiting for the process to exit)
     * and then releases the permission; the holder's later close still works without error. A lease revoked while queued takes it again after that [exclusive]; the returned lease has not been revoked at the moment it is acquired.
     * Things the holder starts after acquiring the lease must check [Lease.revoked] once themselves: a revocation may fall right between acquiring and starting.
     */
    suspend fun lease(onRevoke: () -> Unit): Lease {
        check(this !in heldTrees()) { "lease() must not be called while holding the tree" }
        while (true) {
            val lease = Lease(onRevoke)
            // Register first, then queue: leases queued on the entry can be revoked too, so there is no gap where permission is acquired but not registered and blocks a reset
            synchronized(leases) { leases += lease }
            val acquired = CompletableDeferred<Boolean>()
            val holder = CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
                try {
                    shared {
                        acquired.complete(lease.markHeld())
                        lease.released.await()
                    }
                } finally {
                    synchronized(leases) { leases -= lease }
                    acquired.complete(false)
                }
            }
            val ok = try {
                acquired.await()
            } catch (e: Throwable) {
                lease.close()
                holder.cancel()
                throw e
            }
            if (ok) return lease
        }
    }

    private suspend fun revokeLeases() {
        val all = synchronized(leases) { leases.toList() }
        if (all.isEmpty()) return
        withContext(Dispatchers.IO + NonCancellable) { for (l in all) l.revoke() }
    }

    /** See [lease]. */
    class Lease internal constructor(private val onRevoke: () -> Unit) : java.io.Closeable {
        internal val released = CompletableDeferred<Unit>()
        private var held = false

        /** Was revoked by [exclusive]; after revocation the permission has been released, and the holder should not write into the tree any more. */
        @Volatile var revoked = false
            private set

        /** Called when the permission is acquired: returns false if it was already revoked before this. */
        internal fun markHeld(): Boolean = synchronized(this) { if (revoked) { released.complete(Unit); false } else { held = true; true } }

        internal fun revoke() {
            val wasHeld = synchronized(this) {
                if (revoked || released.isCompleted) return
                revoked = true
                held
            }
            // One still queued has nothing to stop: it will queue up to take it again after this one
            if (wasHeld) runCatching { onRevoke() }
            released.complete(Unit)
        }

        override fun close() { released.complete(Unit) }
    }

    suspend fun <T> shared(block: suspend () -> T): T {
        val held = heldTrees()
        if (this in held) return block()
        entry.withLock { count.withLock { if (holders++ == 0) noShared.lock() } }
        try {
            return withContext(Held(held + this)) { block() }
        } finally {
            withContext(NonCancellable) { count.withLock { if (--holders == 0) noShared.unlock() } }
        }
    }
}
