// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.run

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.selects.select
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/**
 * The signal for "a user steer message not yet handed to the model" in this run (given by [RunInbox]), installed in the run's coroutine context.
 * Calls that lose nothing when withdrawn (pure waits, dwell and spacing before an action, asking only the vision model) are wrapped in [waitOrSteer] and end early as soon as a steer message arrives,
 * so the model reads the message right away; actions already started are not affected.
 */
class SteerSignal internal constructor(internal val pending: StateFlow<Boolean>) : AbstractCoroutineContextElement(SteerSignal) {
    companion object Key : CoroutineContext.Key<SteerSignal>
}

/** Error code given to the model for a withdrawn call: nothing was done this time (the wait was cut short, the dwell before the action didn't finish); read the user's new message first. */
const val SKIPPED_FOR_NEW_MESSAGE = "skipped_for_new_message"

/**
 * Run a [block] that loses nothing when withdrawn: if a user steer message is already waiting or arrives while it runs, withdraw it and return null; otherwise return its result.
 * Outside a run (no [SteerSignal]) it runs to completion as usual.
 */
suspend fun <T : Any> waitOrSteer(block: suspend () -> T): T? {
    val pending = coroutineContext[SteerSignal]?.pending ?: return block()
    if (pending.value) return null
    return coroutineScope {
        val work = async { block() }
        val steer = async { pending.first { it } }
        select<T?> {
            work.onAwait { steer.cancel(); it }
            steer.onAwait { work.cancel(); null }
        }
    }
}
