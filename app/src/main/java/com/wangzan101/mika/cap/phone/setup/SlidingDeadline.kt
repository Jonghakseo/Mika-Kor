// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.setup

import kotlinx.coroutines.Job
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A deadline that can be pushed back: [lengthMs] counted from the last [extend]. [PairingCoordinator] uses it to decide how long to watch the pairing;
 * every time the user comes back to pairing (taps "Open Wireless debugging", leaves the setup guide while it is on the pairing step) it restarts from then.
 */
internal class SlidingDeadline(private val lengthMs: Long, private val now: () -> Long) {
    @Volatile private var until = 0L

    fun extend() {
        until = now() + lengthMs
    }

    /** Wait for [job] to finish; the deadline can be pushed back while waiting. true when it finished, false when the deadline came first. */
    suspend fun await(job: Job): Boolean {
        while (true) {
            val left = until - now()
            if (left <= 0) return false
            if (withTimeoutOrNull(left) { job.join() } != null) return true
        }
    }
}
