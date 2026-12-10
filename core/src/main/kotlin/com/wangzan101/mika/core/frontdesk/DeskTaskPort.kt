// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.frontdesk

import com.wangzan101.mika.core.agent.TaskState
import kotlinx.coroutines.flow.StateFlow

/** What the front desk can do with background tasks; the task ID is the ID of the task's child conversation. */
interface DeskTaskPort {
    /** Dispatches a new task: [words] is the user's own words, [note] is the front desk's added note (the two are handed to the background separately), placed under [parentConversation]. */
    fun dispatch(words: String, note: String, parentConversation: String): DispatchOutcome

    /**
     * Dispatches a new task that carries files (a message the user sent from the composer with attachments): first opens the child conversation (under [parentConversation]),
     * [prepare] puts the files into the child conversation's workspace and gives the words handed to the background (the user's words followed by file lines); if it returns null (the files were not put in)
     * or fails, the child conversation is deleted and nothing is dispatched. No note: this message does not go through the front desk model. Ports that don't support files return Failed.
     */
    suspend fun dispatchWithFiles(parentConversation: String, prepare: suspend (child: String) -> String?): DispatchOutcome =
        DispatchOutcome.Failed("files_unsupported")

    /** The state of this task; null if the ID is unknown. */
    fun state(taskId: String): StateFlow<TaskState>?

    /**
     * Whether run [runKey] is a run of the task this port is following; if so, gives the task ID. Runs opened later in a task's child conversation
     * do not count; null for ports that do not distinguish runs.
     */
    fun followedTaskOf(runKey: String): String? = null

    /** Position in the start queue while still in it (starting from 1); null if already started or unknown. */
    fun queuePosition(taskId: String): Int?

    /** Adds the user's words to a running task; returns false if not accepted. */
    fun steer(taskId: String, words: String): Boolean

    /** Answers the question the task is asking; returns false if the task is not waiting for an answer. */
    fun answer(taskId: String, words: String): Boolean

    /** Cancels the task; returns false if it has already wrapped up or is unknown. */
    fun cancel(taskId: String): Boolean
}

/** The result of a dispatch: started, queued behind others ([position] starts from 1), or not dispatched. */
sealed interface DispatchOutcome {
    data class Started(val taskId: String) : DispatchOutcome
    data class Queued(val taskId: String, val position: Int) : DispatchOutcome
    data class Failed(val reason: String) : DispatchOutcome
}
