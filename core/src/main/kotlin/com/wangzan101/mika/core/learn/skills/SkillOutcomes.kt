// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.skills

import com.wangzan101.mika.core.agent.FailKind
import com.wangzan101.mika.core.agent.LearnGate
import com.wangzan101.mika.core.agent.RunOutcome
import com.wangzan101.mika.core.agent.TaskState

@Suppress("EnumEntryName")
/**
 * [verified]: got done ([LearnGate]); a trial moves to regular use on this (the stored name is kept, old records still read the same);
 * [unverified]: judged done, but the check did not pass; [unreviewed]: no outcome was judged, which says nothing about whether the skill works, and it does not count towards suspension.
 */
enum class SkillResult { verified, unverified, failed, verifier_rejected, unreviewed }

/**
 * Skill notes under the result card: "Mika learned a skill: ... · Take a look" ([draftId]),
 * "This skill hasn't been working lately, so it's paused · Restore · Delete" ([suspended] is the skill name);
 * "A remembered operation route was disabled · Restore · Delete" ([route] is the route ID).
 */
@kotlinx.serialization.Serializable
data class SkillNote(val text: String, val draftId: String? = null, val suspended: String? = null, val route: String? = null)

/** Recent use results of personal skills and automatic suspension (suspended when it doesn't work during runs). */
object SkillOutcomes {
    const val KEEP = 5
    private const val WINDOW = 3
    private const val BAD_IN_WINDOW = 2
    /** For the result card and the check sending it back: following a skill but being sent back by the check is judged verifier_rejected. */
    const val VERIFIER_REJECTED_MARK = "核查未通过"

    /**
     * Appends one result and keeps only the latest [KEEP]; by the rules it may become suspended.
     * Trial and regular use share the same suspension threshold: suspend only when "followed it and was sent back by the check" or "several of the last few uses didn't work".
     * A single [SkillResult.failed] no longer suspends a trial skill directly: one failure may be a problem elsewhere in the task (steps used up, gave up),
     * which says nothing about the skill itself not working, and a wrong suspension would also pin "didn't get done" on a skill that never even ran (see #569).
     */
    fun record(s: PersonalSkill, r: SkillResult, followed: Boolean): PersonalSkill {
        val outcomes = (s.outcomes + r.name).takeLast(KEEP)
        val suspend = shouldSuspend(outcomes, followed && r == SkillResult.verifier_rejected)
        return s.copy(
            outcomes = outcomes,
            status = when {
                s.status == SkillStatus.trial && r == SkillResult.verified -> SkillStatus.active
                suspend -> SkillStatus.suspended
                else -> s.status
            },
        )
    }

    /** 2 of the last 3 (unchecked ones not counted) were not verified, or this time it was followed and sent back by the check. */
    fun shouldSuspend(all: List<String>, lastFollowedRejected: Boolean): Boolean {
        val outcomes = all.filter { it != SkillResult.unreviewed.name }
        return lastFollowedRejected || outcomes.takeLast(WINDOW).count { it != SkillResult.verified.name } >= BAD_IN_WINDOW
    }

    /**
     * The result corresponding to the task outcome; cancelled ones are not recorded (null). [outcome] is the outcome judged after the answer was given ([RunOutcome]):
     * an answer that truthfully says it didn't get done, or only got part of it done, counts as failed; no outcome judged says nothing about whether the skill works, and counts as unreviewed;
     * done counts as verified per [LearnGate] (even without a check run), and if a check ran but did not pass it counts as unverified;
     * of failures, only giving up and running out of steps count as failed; model errors, runtime environment problems, a stop by an action safeguard, process interruption and running out of Token budget count as unreviewed.
     */
    fun resultOf(end: TaskState, outcome: RunOutcome): SkillResult? = when (end) {
        is TaskState.Succeeded -> when {
            outcome == RunOutcome.Partial || outcome == RunOutcome.NotPossible -> SkillResult.failed
            // Still something not matching after being sent back once: following the skill did not get it right either, same as being sent back by the check before (whether or not judged done)
            end.unconfirmed.isNotEmpty() -> SkillResult.verifier_rejected
            outcome == RunOutcome.Unknown -> SkillResult.unreviewed
            LearnGate.done(end, outcome) -> SkillResult.verified
            else -> SkillResult.unverified
        }
        is TaskState.Failed -> when {
            VERIFIER_REJECTED_MARK in end.reason -> SkillResult.verifier_rejected
            end.kind == FailKind.GaveUp || end.kind == FailKind.StepLimit -> SkillResult.failed
            // Model error, runtime environment problem, a stop by an action safeguard, process interruption, or running out of Token budget or scheduled task run time: unrelated to whether following it works (#569)
            else -> SkillResult.unreviewed
        }
        else -> null
    }
}
