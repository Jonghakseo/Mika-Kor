// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.model

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Signs that a model call is still moving: [HttpSupport] notes each HTTP request sent, each reply received, and each chunk of body bytes (non-streaming and streaming alike).
 * Lives in the call's coroutine context (retries, key switching and transfers within a group all happen in the same coroutine and count together); it only reads counts and doesn't change how the call runs.
 */
internal class ModelProgress : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ModelProgress>

    private val count = AtomicLong()
    val ticks: Long get() = count.get()

    fun tick() {
        count.incrementAndGet()
    }
}

/**
 * Runs [block], and only cuts it off and returns null when it has made no progress at all (see [ModelProgress]) for a full [quietMs] milliseconds.
 * A call that is moving (still retrying, failing over within a group, streaming out text) is waited for; only a call that has shown no sign of life and would otherwise hang forever can be cut off.
 * Callers set [quietMs] to one request's read timeout for the model in use plus a margin: each request itself waits at most one read timeout, so calls that used to finish aren't cut off.
 */
internal suspend fun <T : Any> untilQuiet(quietMs: Long, block: suspend () -> T): T? = coroutineScope {
    val progress = ModelProgress()
    val call = async(progress) { block() }
    var seen: Long
    var done: T?
    do {
        seen = progress.ticks
        done = withTimeoutOrNull(quietMs) { call.await() }
    } while (done == null && progress.ticks != seen)
    if (done == null) call.cancel()
    done
}
