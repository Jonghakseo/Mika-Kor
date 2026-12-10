// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.model.usage

import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * The number of inference requests actually handed to the HTTP client within one logical model call.
 * Compatibility retries inside the adapter and outer retries go through the same counting point; it lives only in the current call's coroutine context and does not accumulate across calls.
 */
internal class ModelHttpAttempts(
    /** Called before the second and later requests within the same logical call are sent (argument: how many this call has already sent); if it throws, the request is not sent. */
    private val beforeRetry: ((started: Int) -> Unit)? = null,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ModelHttpAttempts>

    private val count = AtomicInteger()
    val started: Int get() = count.get()

    fun start() {
        count.get().let { if (it > 0) beforeRetry?.invoke(it) }
        count.incrementAndGet()
    }
}
