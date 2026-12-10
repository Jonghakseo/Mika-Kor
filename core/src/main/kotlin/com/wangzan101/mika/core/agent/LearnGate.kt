// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.screen.user.UserScreenMessage

/**
 * Whether a run can be learned from as "got done": drafting personal skills and app knowledge, recording learned routes and counting their successes,
 * and moving trial skills and app knowledge to regular use all ask only here.
 *
 * Looks at the outcome judged after the answer was handed in ([OutcomeJudge]), not the final check: an answer was handed in ([TaskState.Succeeded]), the outcome is [RunOutcome.Done],
 * and no value still mismatched after one send-back; if the check ran ([TaskState.Succeeded.reviewed]) it must also have verified -- ran but did not pass still blocks, not run does not block.
 */
object LearnGate {
    fun done(end: TaskState, outcome: RunOutcome): Boolean =
        end is TaskState.Succeeded && outcome == RunOutcome.Done && end.unconfirmed.isEmpty() && !end.doubtful

    /**
     * Whether this run is recorded as a learned route: routes are on, it got done ([done]), and there is a run ID (the route is taken from the events persisted to disk).
     * Goals that carry the user's screen are not recorded: the meaning is on the screen, and a route recorded by the words won't match next time.
     */
    fun shouldSaveRoute(routesOn: Boolean, end: TaskState, outcome: RunOutcome, runId: String?, goal: String): Boolean =
        routesOn && done(end, outcome) && runId != null && !UserScreenMessage.has(goal)
}
