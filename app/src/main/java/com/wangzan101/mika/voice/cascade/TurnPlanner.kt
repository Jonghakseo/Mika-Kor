// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice.cascade

/**
 * On a standard call, after the other side finishes a line the planner is asked first whether to say something prepared (line picking of outgoing persona calls, see calls/persona/CallPlanner).
 * The planner only decides what to say; [CascadeVoiceSession] produces the audio. Prepared lines are handed to the session via [bind] to synthesize ahead.
 */
interface TurnPlanner {
    /** Called once when the session is attached: [prepare] synthesizes a line ahead; lines prepared already and later are all handed to it. */
    fun bind(prepare: (String) -> Unit)

    /** The other side finished a line: decides how to answer. Errors are handled by the session as [PlannedTurn.Live]. */
    suspend fun turn(heard: String): PlannedTurn

    /** Something we said aloud (the greeting, a picked line, a filler plus a live reply), recorded in the planner's transcript. */
    fun said(text: String)

    /** Called by whoever created it when the call ends; every later [turn] goes to the model live. */
    fun close()
}

sealed interface PlannedTurn {
    /** Stay quiet: the other side only gave a backchannel, or said something unrelated to this call. */
    data object Quiet : PlannedTurn

    /** Say this prepared line directly. */
    data class Say(val text: String) : PlannedTurn

    /** Let the model reply live; when [filler] is not empty, say it first. */
    data class Live(val filler: String) : PlannedTurn
}
