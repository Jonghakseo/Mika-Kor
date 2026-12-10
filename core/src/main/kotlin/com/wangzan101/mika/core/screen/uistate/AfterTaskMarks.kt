// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.uistate

/**
 * "What to do when the task ends" as decided by the model for an app in this task: keep it (keep) or close it (close), with a one-line reason.
 * Unmarked apps get the default: left in the background, and those making sound when the task ends are closed (carried out by the phone side at the end of the task). If the same app copy is marked again, the last mark wins.
 * [userId] null is the original copy; another copy (dual app, work profile) holds that copy's user ID.
 */
class AfterTaskMarks {
    data class Mark(val packageName: String, val userId: Int?, val keep: Boolean, val reason: String) {
        /** Key agreed with the phone side: the package name for the original copy, package@user for another copy. */
        val key: String get() = key(packageName, userId)
    }

    private val marks = LinkedHashMap<String, Mark>()

    /** Records one mark; returns the previous mark for this app copy (null if none). */
    @Synchronized
    fun mark(packageName: String, userId: Int?, keep: Boolean, reason: String): Mark? {
        val m = Mark(packageName, userId, keep, reason)
        return marks.remove(m.key).also { marks[m.key] = m }
    }

    @Synchronized
    fun all(): List<Mark> = marks.values.toList()

    fun keepKeys(): List<String> = all().filter { it.keep }.map { it.key }
    fun closeKeys(): List<String> = all().filter { !it.keep }.map { it.key }

    companion object {
        fun key(packageName: String, userId: Int?): String = if (userId == null) packageName else "$packageName@$userId"
    }
}
