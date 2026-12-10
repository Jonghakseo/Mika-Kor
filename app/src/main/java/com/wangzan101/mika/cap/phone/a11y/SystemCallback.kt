// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.a11y

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Waits for one system callback, at most [timeoutMs]: when the callback arrives, hands over the value it gave; when it hasn't arrived by the time limit, stops waiting and returns null.
 * System notifications are not guaranteed to arrive (the service is rebound after the gesture is dispatched, the target virtual display is gone); without this upper bound the caller would hang at this step forever.
 * [start] initiates it; the [complete] it receives returns false when we are no longer waiting (past the time limit, or the coroutine was cancelled), and the caller cleans up the late result accordingly.
 * When the coroutine is cancelled it ends with cancellation as usual, without waiting for the time limit. Pure logic, no Android classes; tests use a virtual clock.
 */
internal suspend fun <T> awaitSystemCallback(timeoutMs: Long, start: (complete: (T) -> Boolean) -> Unit): T? =
    withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine { cont ->
            start { value ->
                if (cont.isActive) {
                    cont.resume(value)
                    true
                } else {
                    false
                }
            }
        }
    }

/** Extra margin beyond when the system should have answered anyway: notifications run on the service's main thread and are delayed when the UI stutters. */
internal const val SYSTEM_CALLBACK_GRACE_MS = 5_000L

/** Waiting for a gesture result has to outlast the whole gesture: the stroke that ends latest (start offset + duration), plus [SYSTEM_CALLBACK_GRACE_MS]. */
internal fun gestureResultWaitMs(strokes: List<Pair<Long, Long>>): Long =
    (strokes.maxOfOrNull { (startAt, duration) -> startAt + duration } ?: 0L) + SYSTEM_CALLBACK_GRACE_MS
