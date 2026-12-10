// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.run

/**
 * The flag for the user's manual "Pause Mika". The persisted copy (app layer) is the single source of truth:
 * every entry point (scheduled, channels, tasks handed over by the computer, workflows, the built-in helper's watchdog and auto-repair) only reads it, keeps no copy of its own,
 * and rereads it every time new work is about to start and at every async handoff. Pausing only blocks new work and automatic resume; it doesn't unpair anything or delete existing data.
 */
fun interface PauseFlag {
    fun paused(): Boolean

    companion object {
        /** For places not wired to pause (tests, old callers): never paused. */
        val Never = PauseFlag { false }

        /** Machine code recorded for work blocked while paused: the skip reason of a trigger window, the failure reason of a workflow attempt, the rejection reason of a computer task. */
        const val REASON = "mika_paused"
        /** The explanation the computer (MCP, CLI interface) gets while paused: not started, not queued, send it again after resuming. */
        const val REMOTE_MESSAGE = "Mika is paused on the phone, so it did not start or queue this request. Resume Mika on the phone, then send it again."
    }
}
