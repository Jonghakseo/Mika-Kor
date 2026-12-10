// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.capsule.region

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * When the capsule is collapsed or torn down (lock screen, screen off, fullscreen app, Mika in the foreground and turning off the capsule all go through hide), an ongoing region selection must end with it:
 * the frozen frame closes, the selection's own wrap-up runs as usual (restoring hidden overlays, resetting the screenshot flag), and no selection is attached afterwards.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RegionSessionTest {
    private class Capture {
        var capturing = false
        var frameOpen = false
        var restored = false
        var attached = false
    }

    /** Same shape as runRegionCapture: take the screenshot first (may wait), then open the frozen frame and wait for the user, and wrap up in finally. */
    private suspend fun run(session: RegionSession, c: Capture, openFrame: Boolean) {
        val job = kotlin.coroutines.coroutineContext.job
        session.begin(job)
        c.capturing = true
        try {
            suspendCancellableCoroutine<Unit> { cont ->
                if (openFrame) {
                    c.frameOpen = true
                    session.attach { c.frameOpen = false }
                    cont.invokeOnCancellation { c.frameOpen = false }
                }
            }
            c.attached = true
        } finally {
            session.finished(job)
            c.restored = true
            c.capturing = false
        }
    }

    @Test fun endClosesTheFrozenFrameAndRunsTheCleanup() = runTest {
        val session = RegionSession()
        val c = Capture()
        launch { run(session, c, openFrame = true) }
        runCurrent()
        assertTrue(c.frameOpen)
        assertTrue(c.capturing)
        session.end()
        assertFalse(c.frameOpen)
        runCurrent()
        assertFalse(c.capturing)
        assertTrue(c.restored)
        assertFalse(c.attached)
    }

    @Test fun endBeforeTheFrameOpensStillResetsCapturing() = runTest {
        val session = RegionSession()
        val c = Capture()
        launch { run(session, c, openFrame = false) }
        runCurrent()
        session.end()
        runCurrent()
        assertFalse(c.capturing)
        assertTrue(c.restored)
    }
}
