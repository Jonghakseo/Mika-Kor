// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.proactive

import java.time.ZoneId

/**
 * The source tasks use to read notifications (read-only): the notification text and segment digests of these two days, plus the stored daily, weekly and monthly digests (kept longer than the text; monthly digests are kept for two years). Given by the app (see ProactiveRuntime): only present when Proactive and "Daily digest" are both on
 * and How far Mika goes allows bringing things into tasks; when it is not given, the notification-reading tools do not appear. Only apps whose source level qualifies are included.
 */
interface NoticeSource {
    val zone: ZoneId

    /** The current time ("today" and "yesterday" are computed from it and [zone]). */
    fun now(): Long = System.currentTimeMillis()

    /** The app's name (read from the system by package name, not taken from the notification). */
    fun appLabel(packageName: String): String

    /**
     * Notification text and segment digests from [fromMs] (inclusive) to [toMs] (exclusive).
     * null when it can't be read (turned off while the task was running, the stored copy can't be read for the moment, waited too long): it must not be taken as "nothing was received in this period".
     */
    suspend fun read(fromMs: Long, toMs: Long): NoticeView?

    /**
     * Stored daily (weekly, monthly) digests, newest first; only lines from apps whose source level qualifies. null when it can't be read (as with [read]).
     */
    suspend fun digests(level: DigestLevel): DigestsView?
}

/** Which level of digest: daily, weekly, monthly. */
enum class DigestLevel { Day, Week, Month }

/**
 * One digest for a task to read: [start] to [end] are the days it covers (epoch days, both inclusive); [partial] true means it was made before that period was over,
 * "up to now" ([madeAtMs] is up to when); [lines] are the lines that qualify to be given, each with the apps (package names) it came from.
 * [leftOut]: how many lower-level lines did not fit and were not seen when this one was made (above 0 means this one was not written from all of them).
 */
class DigestView(val start: Long, val end: Long, val madeAtMs: Long, val partial: Boolean, val lines: List<DigestViewLine>, val leftOut: Int = 0)

class DigestViewLine(val text: String, val apps: List<String>)

/** [withheldLines]: how many lines were withheld because their source level did not qualify (only the count). */
class DigestsView(val digests: List<DigestView>, val withheldLines: Int = 0)

/**
 * [sinceMs] is from when the notification record is complete (nothing earlier, or part of it was pushed out because there were too many); [entries] is the notification text (oldest first),
 * [notes] are the segment digests for this period (oldest first). All text was written by other apps and other people (segment digests were written by the model from it).
 * [withheldApps]: how many apps had notifications in this period but were withheld because their source level did not qualify (only the count).
 * [notesUnavailable]: the segment digests can't be read right now; [notes] is empty, but that means "unknown", not "none".
 */
class NoticeView(
    val sinceMs: Long, val entries: List<NoticeEntry>, val notes: List<DigestNote>, val withheldApps: Int = 0,
    val notesUnavailable: Boolean = false,
)
