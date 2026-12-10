// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.capsule.region

import kotlinx.coroutines.Job

/**
 * The region selection in progress: the coroutine running it and the frozen-frame window laid over the screen. The frozen frame opens directly on the overlay host and is not managed with the capsule's windows,
 * so when the capsule collapses or is torn down (lock screen, screen off, full-screen app, Mika in the foreground, capsule turned off, service replaced) [end] has to close it too:
 * cancelling the coroutine runs the selection's own wrap-up (restore the hidden overlays, reset the screenshot flag), then the frozen frame is closed.
 */
internal class RegionSession {
    private var job: Job? = null
    private var close: (() -> Unit)? = null

    /** Selection started: record the coroutine running it. */
    fun begin(job: Job) {
        this.job = job
        close = null
    }

    /** The frozen-frame window is open: record how to close it. */
    fun attach(close: () -> Unit) {
        this.close = close
    }

    /** This selection ended by itself (finished, cancelled, or cancelled by [end]). */
    fun finished(job: Job) {
        if (this.job !== job) return
        this.job = null
        close = null
    }

    /** The capsule collapsed or was torn down: cancel any selection still in progress and close the frozen frame. Does nothing when there is no selection. */
    fun end() {
        val j = job
        val c = close
        job = null
        close = null
        j?.cancel()
        c?.invoke()
    }
}
