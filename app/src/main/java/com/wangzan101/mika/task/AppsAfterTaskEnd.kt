// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import android.util.Log
import com.wangzan101.mika.cap.phone.shell.AppsAfterTask
import com.wangzan101.mika.core.screen.uistate.AfterTaskMarks
import com.wangzan101.mika.shell.IMikaShell

/**
 * What happens to the apps on Mika's display when a task finishes: hand the keep/close marks set by the model to the built-in helper ([IMikaShell.finishDisplay]),
 * which keeps or closes them by the rules ([AppsAfterTask]) and then releases the virtual display. Must be called before mutes are restored: apps making sound are closed first, and the ones kept won't suddenly play when restored.
 * If the helper didn't manage it (error, or it doesn't recognize this display), the display is still released at the finish as before, and the apps on it close with the display.
 */
internal object AppsAfterTaskEnd {
    private const val TAG = "AppsAfterTask"

    /** The result of the last task end in this process (one line for diagnostics, counts only); null when there hasn't been one yet. */
    @Volatile var lastLine: String? = null
        private set

    data class Outcome(val kept: List<String>, val closed: List<String>, val note: String?) {
        /** One sentence for the run record: the keys kept and closed, and the reasons. */
        val detail: String
            get() = listOfNotNull(
                "kept ${kept.joinToString(",").ifEmpty { "-" }}",
                "closed ${closed.joinToString(",").ifEmpty { "-" }}",
                note,
            ).joinToString("; ")

        val diagnostics: String get() = AppsAfterTask.diagnosticsLine(kept.size, closed, note)
    }

    fun finish(shell: IMikaShell, displayId: Int, marks: AfterTaskMarks?): Outcome {
        val keep = marks?.keepKeys().orEmpty().toTypedArray()
        val close = marks?.closeKeys().orEmpty().toTypedArray()
        val result = try {
            shell.finishDisplay(displayId, keep, close)
        } catch (t: Throwable) {
            Log.w(TAG, "finishDisplay failed; apps close with the display", t)
            null
        }
        val outcome = if (result == null) Outcome(emptyList(), emptyList(), "closed with the display (helper did not sort them)")
        else Outcome(
            result.getStringArray(AppsAfterTask.KEY_KEPT)?.toList().orEmpty(),
            result.getStringArray(AppsAfterTask.KEY_CLOSED)?.toList().orEmpty(),
            result.getString(AppsAfterTask.KEY_NOTE),
        )
        lastLine = outcome.diagnostics
        return outcome
    }
}
