// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.tool

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/**
 * Where the time goes in one tool call: waiting for the UI to settle ([settleMs]), typing piece by piece ([typeMs]), reading the control tree,
 * screenshots for the model, recognizing on-screen text, the action itself (injecting gestures and keys, [Part.Gesture]). The execution entry point installs one per call (coroutine context),
 * and core and the ports each record into it at these points; when not installed (calls from elsewhere) nothing is recorded. Only goes into the run record, to see where a step is slow.
 *
 * The parts don't overlap: one nested inside another (screen reading while waiting for the UI, waiting for the frame to settle before recognizing text) only counts as the outermost part,
 * so the parts add up to no more than this call's duration, and the rest is finding controls, checking and assembling results.
 *
 * [nanoTime] is the clock used for timing; tests swap in a controllable one.
 */
class StepTimer(private val nanoTime: () -> Long = System::nanoTime) : AbstractCoroutineContextElement(StepTimer) {
    enum class Part { Settle, Type, Read, Shot, Ocr, Gesture }

    private val spent = Array(Part.entries.size) { AtomicLong() }
    private val depth = AtomicInteger()

    fun ms(part: Part): Long = spent[part.ordinal].get()
    val settleMs: Long get() = ms(Part.Settle)
    val typeMs: Long get() = ms(Part.Type)

    companion object Key : CoroutineContext.Key<StepTimer> {
        /** Record [block]'s duration into [part]; not recorded when nested inside another part. */
        suspend fun <T> measure(part: Part, block: suspend () -> T): T {
            val t = coroutineContext[StepTimer] ?: return block()
            if (t.depth.getAndIncrement() > 0) return try { block() } finally { t.depth.decrementAndGet() }
            val start = t.nanoTime()
            try {
                return block()
            } finally {
                t.spent[part.ordinal].addAndGet((t.nanoTime() - start) / 1_000_000)
                t.depth.decrementAndGet()
            }
        }

        /** Waiting for the UI to settle, waiting for the UI to change. */
        suspend fun <T> settle(block: suspend () -> T): T = measure(Part.Settle, block)

        /** Typing piece by piece like a person. */
        suspend fun <T> typing(block: suspend () -> T): T = measure(Part.Type, block)
    }
}
