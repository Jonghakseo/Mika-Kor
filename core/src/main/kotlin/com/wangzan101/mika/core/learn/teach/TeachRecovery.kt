// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.teach

/**
 * How to carry on with the session on disk after the process restarts.
 *
 * Capturing and paused cannot keep capturing after a restart; they become stopped.
 * A session that was already summarising but whose draft was not saved yet goes back to summarising to be summed up again: only summarising may write the draft and the failure reason;
 * leaving it at summarised would keep this demonstration stuck at "Could not write the draft", and even a written draft would not show.
 */
object TeachRecovery {
    fun afterLoad(session: TeachSession): TeachSession = when {
        session.phase == TeachPhase.Recording || session.phase == TeachPhase.Paused ->
            session.copy(phase = TeachPhase.Interrupted)
        session.phase == TeachPhase.Reviewing && session.draftId == null ->
            session.copy(phase = TeachPhase.Drafting)
        else -> session
    }
}
