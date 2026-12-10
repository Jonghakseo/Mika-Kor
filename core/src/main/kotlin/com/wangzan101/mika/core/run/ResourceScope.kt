// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.run

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

/**
 * A group of system resources that live and die together (virtual display, web display, etc.): created with [acquire], registered as soon as created, released in reverse registration order on [close].
 * "Create, hand back to the caller, then store in a field" has a suspension in between; if the task is cancelled right then, nobody remembers to release what was created. Registering in the same block that creates it leaves no such gap.
 * Usable from any thread; each resource is released only once, and [close] can be called repeatedly.
 */
class ResourceScope {
    private class Entry(val context: CoroutineContext, val release: () -> Unit)

    private val lock = Any()
    private val entries = ArrayList<Entry>()
    private var closed = false

    /**
     * Call [create] in [context], register it right after it is created, and on cleanup call [release] in [context] too.
     * Once created, even if the task is cancelled (cancellation throws on handing back), the resource already belongs to the scope. Anything created after the scope closed is released immediately and [IllegalStateException] is thrown.
     */
    suspend fun <T> acquire(context: CoroutineContext, release: (T) -> Unit, create: suspend () -> T): T =
        withContext(context) {
            val made = create()
            val owned = synchronized(lock) { if (!closed) entries += Entry(context) { release(made) }; !closed }
            if (!owned) {
                release(made)
                throw IllegalStateException("resource scope already closed")
            }
            made
        }

    /** Release everything in reverse registration order; one failing to release doesn't affect the others, and the first error is thrown after all are released. Not interrupted by cancellation. */
    suspend fun close() {
        val todo = synchronized(lock) {
            closed = true
            entries.asReversed().toList().also { entries.clear() }
        }
        var failure: Throwable? = null
        for (e in todo) {
            try {
                withContext(e.context + NonCancellable) { e.release() }
            } catch (t: Throwable) {
                failure?.addSuppressed(t) ?: run { failure = t }
            }
        }
        failure?.let { throw it }
    }
}
