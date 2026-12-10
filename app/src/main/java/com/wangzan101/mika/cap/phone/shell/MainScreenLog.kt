// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.shell

/**
 * Record of tasks that "come to the top" on the main screen (display 0); the built-in helper feeds it each time it looks at the task list ([scan]).
 * Only records facts and does not judge whether an Agent action caused it (that is on Mika's side, see MainScreenSpill):
 * one entry when a different task comes to the top of the main screen; one entry too when it is the same task but its top page changed ([Arrival.sameTask]).
 * Each entry carries which display the task was on when last seen ([Arrival.from], [NEW] if not seen before), which identifies tasks moved over from another display (takeover).
 * Pure logic; the clock is given by the caller.
 */
internal class MainScreenLog(private val keepMs: Long = KEEP_MS) {
    /** A task that was seen: [topActivity] is the full class name of its top page, [standard] means a page of an ordinary app (not the home screen, recents, assistant and the like). */
    data class Task(
        val taskId: Int,
        val displayId: Int,
        val packageName: String?,
        val userId: Int,
        val topActivity: String?,
        val standard: Boolean = true,
    )

    data class Arrival(
        val taskId: Int,
        val packageName: String?,
        val userId: Int,
        val at: Long,
        val from: Int,
        val sameTask: Boolean,
        val standard: Boolean,
        val topActivity: String? = null,
    )

    private var top: Task? = null
    private var displays: Map<Int, Int> = emptyMap()
    private val arrivals = ArrayDeque<Arrival>()

    /**
     * Feeds one task list ([tasks]: tasks on all displays, sorted by most recent use, in the same order as the system's getTasks).
     * When [record] is false, only records the current state as the baseline, not what came up (changes during a period nobody was watching can't be placed in time).
     */
    fun scan(tasks: List<Task>, now: Long, record: Boolean) {
        val mainTop = tasks.firstOrNull { it.displayId == MAIN }
        val last = top
        if (record && mainTop != null && last != null) {
            when {
                mainTop.taskId != last.taskId -> add(mainTop, now, displays[mainTop.taskId] ?: NEW, sameTask = false)
                mainTop.topActivity != last.topActivity -> add(mainTop, now, MAIN, sameTask = true)
            }
        }
        top = mainTop
        displays = tasks.associate { it.taskId to it.displayId }
        while (arrivals.isNotEmpty() && now - arrivals.first().at > keepMs) arrivals.removeFirst()
    }

    private fun add(t: Task, now: Long, from: Int, sameTask: Boolean) {
        arrivals.addLast(Arrival(t.taskId, t.packageName, t.userId, now, from, sameTask, t.standard, t.topActivity))
    }

    /** The task currently at the top of the main screen; -1 if not looked at yet or the main screen has no task. */
    val topTaskId: Int get() = top?.taskId ?: -1

    /** Entries from [since] (inclusive) on, in order. */
    fun since(since: Long): List<Arrival> = arrivals.filter { it.at >= since }

    /** Which display this task was on when last seen; -1 if it is gone. */
    fun displayOf(taskId: Int): Int = displays[taskId] ?: -1

    companion object {
        const val MAIN = 0
        const val NEW = -1
        const val KEEP_MS = 60_000L
    }
}
