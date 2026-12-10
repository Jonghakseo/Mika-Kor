// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.frontdesk

/** The front desk's task board: lists the tasks dispatched in this conversation as a few lines of text, put into the front desk's context every turn, so the front desk can talk from it without looking things up itself. */
object DeskBoard {
    /** One line per task: ID, title, state (with queue position when queued), progress; null when there are no tasks. */
    fun render(views: List<DeskTaskView>): String? = views.takeIf { it.isNotEmpty() }?.joinToString("\n") { view ->
        val state = when (view.state) {
            DeskTaskPhase.Queued -> view.position?.let { "queued (position $it)" } ?: "queued"
            else -> word(view.state)
        }
        listOfNotNull("- task_id ${view.taskId}", view.title, state, progress(view), need(view.need)).joinToString(" · ")
    }

    /**
     * What the task is waiting for from the user is listed verbatim (the question, what to take over, the prerequisite to handle first; with options when there are any): progress lines have quotes stripped and are cut to 40 characters,
     * but quoted button names in a question such as "开启" (Turn on) are exactly what the user has to follow; with them stripped, the front desk could only guess when relaying (on-device 27e: it said to go turn it on in system settings).
     */
    private fun need(need: DeskNeed?): String? {
        val prompt = need?.prompt?.take(DESK_RESULT_MAX_CHARS) ?: return null
        val options = need.options?.takeIf { it.isNotEmpty() }?.joinToString(" | ", " (options: ", ")").orEmpty()
        return "waiting on the user for: $prompt$options"
    }

    /** For tasks in progress or needing you, lists the last few progress lines (oldest first); for other states only the current line. */
    private fun progress(view: DeskTaskView): String? = when (view.state) {
        DeskTaskPhase.Running, DeskTaskPhase.NeedsYou -> view.recent.takeIf { it.isNotEmpty() }?.joinToString(" → ") ?: view.line
        else -> view.line
    }

    private fun word(phase: DeskTaskPhase): String = when (phase) {
        DeskTaskPhase.Running -> "running"
        DeskTaskPhase.Queued -> "queued"
        DeskTaskPhase.NeedsYou -> "needs_you"
        DeskTaskPhase.Done -> "done"
        DeskTaskPhase.Failed -> "failed"
        DeskTaskPhase.Cancelled -> "cancelled"
    }
}
