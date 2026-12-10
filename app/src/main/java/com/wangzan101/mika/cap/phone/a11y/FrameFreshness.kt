// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.a11y

/**
 * Freshness of the Agent display frame (frame times in [AgentDisplay.lastFrameAt]): after launching an app, the frame handed to the model must come from a frame rendered after that launch;
 * compares the virtual display producer's timestamps with the same-source monotonic clock (ns) recorded at launch, so old frames queued before the launch but read after it are not let through.
 * The wait budget is timed separately in milliseconds.
 * The clock, waiting and latest frame time are injected by the caller, to make it testable on the JVM (as with [StillFrameRead]).
 */
internal object FrameFreshness {
    /** Limit on waiting for the first frame after this launch when finishing a launch: the first frame of a cold start and splash animations almost all fall within it. */
    const val FRAME_WAIT_MS = 1_500L
    const val POLL_MS = 60L

    /** Returns true once a frame later than [since] arrives; false if there is still none by [timeoutMs] (or there has never been a frame). */
    suspend fun awaitNewFrame(
        now: () -> Long, sleep: suspend (Long) -> Unit, frameAt: () -> Long?, since: Long, timeoutMs: Long = FRAME_WAIT_MS,
    ): Boolean {
        val deadline = now() + timeoutMs
        while (true) {
            if ((frameAt() ?: 0L) > since) return true
            if (now() >= deadline) return false
            sleep(minOf(POLL_MS, deadline - now()))
        }
    }

    /** Whether the current latest frame can be handed to the model right now: [Fresh] yes; [Guarded] means no new frame since the launch yet, so the old frame is withheld. */
    fun serve(frameAt: () -> Long?, since: Long?): Serve = when {
        since == null || (frameAt() ?: 0L) > since -> Serve.Fresh
        else -> Serve.Guarded
    }

    enum class Serve { Fresh, Guarded }
}
