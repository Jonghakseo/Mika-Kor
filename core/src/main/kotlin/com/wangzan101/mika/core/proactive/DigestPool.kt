// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.proactive

import java.time.ZoneId
import java.util.UUID
import kotlinx.serialization.Serializable

/**
 * One segment digest line (level 1): which app, which day (epoch day of the local date, taken from the latest segment among the notifications it is based on), the time span of those notifications,
 * and how many segments; [title] is the conversation name these segments share (only when all are the same, taken from the notifications themselves, not given by the model); [text] is the line the model wrote (checked and masked).
 * No notification text is stored.
 */
@Serializable
data class DigestNote(
    val id: String,
    val packageName: String,
    val day: Long,
    val fromMs: Long,
    val toMs: Long,
    val count: Int,
    val title: String? = null,
    val text: String,
    /** When this line was written: lines written after the daily digest was done (last night's notifications caught up only after unlock) require that day to be redone. */
    val madeAtMs: Long = 0,
)

/**
 * One line of a daily, weekly or monthly digest, together with where it came from (recorded all the way down; when anything below is deleted, this line goes with it):
 * [notes] are the ids of the segment digests it is based on (only those still present: once a segment digest expires and is deleted it is struck out here), [apps] are the apps those lines came from,
 * [days] are the days of the daily digests it is based on (only for weekly and monthly lines), [weeks] are the weeks of the weekly digests it is based on (only for monthly lines).
 */
@Serializable
data class DigestLine(
    val text: String,
    val notes: List<String> = emptyList(),
    val apps: List<String> = emptyList(),
    val days: List<Long> = emptyList(),
    val weeks: List<Long> = emptyList(),
)

/** Weekly digest (level 3), monthly digest (level 4). */
enum class SpanKind { Week, Month }

/**
 * The digest of one week or one month. [start] is that week's Monday or that month's 1st (epoch day of the local date).
 * [partial] true means the "so far" the user asked for before it ended; once it ends a complete one is redone; [inputCount] is how many lines were put in when it was made.
 * [leftOut]: lines from the level below were too many to fit in one request, and this many were left out—this one was not written from all of them, which must be said when shown to a task or the user.
 */
@Serializable
data class SpanDigest(
    val start: Long, val madeAtMs: Long, val lines: List<DigestLine>, val partial: Boolean = false, val inputCount: Int = 0,
    val leftOut: Int = 0,
    /** A one-sentence overview of this one (given by the model along with the lines, see [DayDigest.brief]); empty if none. */
    val brief: String = "",
    /** Which apps' lines the overview was written from (see [DayDigest.briefApps]). */
    val briefApps: List<String> = emptyList(),
    /** The user deleted this week's (this month's) digest: only a marker recording "don't make it automatically again". See [DigestPool.deleteSpan]. */
    val removed: Boolean = false,
)

/** One line put into a weekly or monthly digest request: [from] is which day's daily digest it came from (for weekly) or which week's weekly digest (for monthly). */
class SpanInput(val from: Long, val line: DigestLine)

/**
 * The daily digest of one day (level 2). [partial] true means the "so far" the user asked for before the day ended; once the day ends a complete one is redone;
 * [noteCount] is how many segment digest lines were put in the request when it was made. [leftOut]: this day's lines were too many to fit in one request, and this many were left out—
 * this one was not written from the whole day ("complete" only means the day has ended), which must be said when shown to a task or the user; the weekly and monthly digests build on it and so carry this gap.
 */
@Serializable
data class DayDigest(
    val day: Long, val madeAtMs: Long, val lines: List<DigestLine>, val partial: Boolean = false, val noteCount: Int = 0,
    val leftOut: Int = 0,
    /**
     * A one-sentence overview of this one: given by the model along with the lines, used for the index on the page, not for tasks. It speaks of all the lines in this one and points to no particular line,
     * so as soon as any line in this one is removed (the thing it was based on was deleted, an app was cleared), the overview is cleared too—if kept, the deleted matter would still be in the overview;
     * when a segment digest line is deleted, a day's (week's) digest is deleted, or an app is cleared, the overviews covering that day are all cleared as well (see [DigestPool.clearBriefs]).
     * Empty when there is none (the model didn't give one, it was invalid, or it was cleared).
     */
    val brief: String = "",
    /**
     * Which apps' lines the overview was written from: the apps of all the lines sent to the model, not only of the lines that were stored. Clearing an app goes by this—
     * the apps recorded on the stored lines are not enough: lines the model wrote beyond the limit and that weren't stored may have mentioned this app, and the overview followed them; segment digests are kept only a few days,
     * so afterwards there is no way to look up from them which apps this day had. Empty when there is no overview.
     */
    val briefApps: List<String> = emptyList(),
    /** The user deleted this day's daily digest: only a marker (no lines) recording "don't make it automatically again". See [DigestPool.deleteDay]. */
    val removed: Boolean = false,
)

/** How the daily message digest is stored. */
@Serializable
data class DigestData(
    val version: Int = 1,
    val notes: List<DigestNote> = emptyList(),
    val days: List<DayDigest> = emptyList(),
    val weeks: List<SpanDigest> = emptyList(),
    val months: List<SpanDigest> = emptyList(),
)

/**
 * What the daily digest builds up: pure logic, not thread-safe (used on the serial coroutine of ProactiveRuntime).
 * Segment digest lines (level 1) are only added, never rewritten, and kept for [LearnTuning.NOTES_KEEP_DAYS] days;
 * daily digests (level 2) are one per day, kept for [LearnTuning.DAYS_KEEP] days; weekly digests (level 3) are one per week, kept for [LearnTuning.WEEKS_KEEP_DAYS] days;
 * monthly digests (level 4) are one per month, kept for [LearnTuning.MONTHS_KEEP_DAYS] days. Once the level above is made, the level below is not deleted: it can still be looked up for checking.
 *
 * Each level takes only the lines of the level below as input (a week uses daily digests, a month uses weekly digests), and is made only after that period is over; when the level below is redone later, the level above is redone too.
 * A week runs from Monday to Sunday; a week counts toward the month in which it ends (its Sunday).
 *
 * Deletion propagates upward: when a segment digest line, a day's daily digest or a week's weekly digest is deleted, or an app is cleared, the lines in the levels above that were based on it are removed too
 * (a merged line still carries what it said). Deletion on expiry does not propagate upward: the level above exists to be kept longer than the level below.
 *
 * Once deleted, it is no longer made automatically: after the user deletes the digest of a day, week or month, a "deleted" marker (with no lines) stays there, and from then on, whether it is still owed,
 * new lines have come in, or the level below has been redone, it is not made automatically again; only when the user asks for "so far" again is it remade (and the marker goes away).
 * The marker counts as absent for everyone: readers ([days], [day], [spans], [span]) do not see it, and the level above neither takes it as input nor is redone because of it.
 * A marker is kept as long as the digests of its level; clearing everything clears it too.
 */
class DigestPool(data: DigestData = DigestData(), private val newId: () -> String = { "d" + UUID.randomUUID().toString().replace("-", "").take(12) }) {
    private val notes = ArrayList<DigestNote>(data.notes)
    private val days = LinkedHashMap<Long, DayDigest>().apply { data.days.forEach { put(it.day, it) } }
    private val weeks = LinkedHashMap<Long, SpanDigest>().apply { data.weeks.forEach { put(it.start, it) } }
    private val months = LinkedHashMap<Long, SpanDigest>().apply { data.months.forEach { put(it.start, it) } }

    fun data(): DigestData = DigestData(
        notes = notes.toList(), days = days.values.sortedBy { it.day },
        weeks = weeks.values.sortedBy { it.start }, months = months.values.sortedBy { it.start },
    )

    /** The daily digests of each day, newest first (those deleted by the user do not count). */
    fun days(): List<DayDigest> = days.values.filter { !it.removed }.sortedByDescending { it.day }

    fun day(day: Long): DayDigest? = days[day]?.takeIf { !it.removed }

    /** Which days had their daily digest deleted by the user (the page has to say clearly "deleted, will not be made automatically again"). */
    fun removedDays(): Set<Long> = days.values.filter { it.removed }.mapTo(HashSet()) { it.day }

    /** Whether this day's daily digest was deleted by the user (no longer made automatically). */
    fun dayRemoved(day: Long): Boolean = days[day]?.removed == true

    /** Which weekly (monthly) digests were deleted by the user (the page has to say clearly "deleted, will not be made automatically again"). */
    fun removedSpans(kind: SpanKind): Set<Long> = store(kind).values.filter { it.removed }.mapTo(HashSet()) { it.start }

    /**
     * Which day is due for a daily digest: the earliest day before [today] that has segment digests and is accepted by [settled], as long as it has no complete daily digest yet,
     * or new lines for that day were written after the complete one was made (yesterday's digest was made first on unlock, and last night's notifications were only picked up afterwards: it has to be redone, or those lines are in no digest at all).
     * [settled] says whether all of that day's notifications have had their segment digest made (if some have not, wait, or only half a day gets digested). Null if there is none.
     */
    fun dueDay(today: Long, settled: (Long) -> Boolean): Long? = notes.asSequence().map { it.day }.distinct().sorted()
        .firstOrNull { it < today && needsDigest(it) && settled(it) }

    private fun needsDigest(day: Long): Boolean {
        val d = days[day] ?: return true
        // Deleted by the user: no longer made automatically
        if (d.removed) return false
        return d.partial || notes.any { it.day == day && it.madeAtMs > d.madeAtMs }
    }

    /**
     * The lines of that day sent to level 2: oldest to newest, at most [LearnTuning.DAY_NOTES_MAX] lines. When there are more, apps take turns, each app keeping its newest first:
     * one chatty app must not push a whole day of the other apps out (keeping only the last lines would drop the whole morning). What did not fit is counted by [setDay].
     */
    fun dayInput(day: Long): List<DigestNote> {
        val all = notes(day)
        if (all.size <= LearnTuning.DAY_NOTES_MAX) return all
        val byApp = all.groupBy { it.packageName }.values.map { it.asReversed() }
        val picked = HashSet<String>()
        var round = 0
        while (picked.size < LearnTuning.DAY_NOTES_MAX && byApp.any { round < it.size }) {
            for (app in byApp) {
                if (picked.size >= LearnTuning.DAY_NOTES_MAX) break
                app.getOrNull(round)?.let { picked += it.id }
            }
            round++
        }
        return all.filter { it.id in picked }
    }

    /**
     * Records a day's daily digest, replacing the one that day had. [input] is the lines that were sent (indices match [NoteSignal.entries]).
     * It is recorded even with no lines at all (the day has been done; there was nothing worth saying).
     */
    fun setDay(day: Long, input: List<DigestNote>, lines: List<NoteSignal>, nowMs: Long, partial: Boolean, brief: String? = null) {
        val alive = notes.mapTo(HashSet()) { it.id }
        val out = lines.mapNotNull { l ->
            val cited = l.entries.distinct().filter { it in input.indices }.map { input[it] }
            // Some of the lines it was based on are gone (that app was cleared while the request was in flight): drop the whole line. Just striking it from the basis is not enough,
            // the text of the line still carries that app's matters
            if (cited.isEmpty() || l.text.isBlank() || cited.any { it.id !in alive }) null
            else DigestLine(l.text, cited.map { it.id }, cited.map { it.packageName }.distinct())
        }
        // The made time is no earlier than the time the last line it was based on was written: otherwise right after being made it would "have new lines" again
        days[day] = DayDigest(
            day, maxOf(nowMs, input.maxOfOrNull { it.madeAtMs } ?: 0), out, partial, input.size,
            leftOut = (notes.count { it.day == day } - input.size).coerceAtLeast(0),
            // Some of the sent lines were deleted while the request was in flight: the brief was written from all of them and may be talking about the deleted one, even if not one stored line is missing
            // (the model wrote too many lines, the ones not stored cited it, and the brief mentioned it too), so drop it as well
            brief = if (input.all { it.id in alive }) kept(brief, out.size, lines.size) else "",
        ).let { d -> if (d.brief.isEmpty()) d else d.copy(briefApps = input.map { it.packageName }.distinct()) }
    }

    // ---- Weekly digests (level 3), monthly digests (level 4) ----

    private fun store(kind: SpanKind) = if (kind == SpanKind.Week) weeks else months

    /** The digests of each week (each month), newest first (those deleted by the user do not count). */
    fun spans(kind: SpanKind): List<SpanDigest> = store(kind).values.filter { !it.removed }.sortedByDescending { it.start }

    fun span(kind: SpanKind, start: Long): SpanDigest? = store(kind)[start]?.takeIf { !it.removed }

    /** One piece of the level below: which day (which week) it is for, when it was made, whether it is a "so far" one, its lines, and how many lines it left out when it was made itself. */
    private class Lower(val key: Long, val madeAtMs: Long, val partial: Boolean, val lines: List<DigestLine>, val leftOut: Int)

    /**
     * The pieces of the level below for this week (this month): the daily digests of the days in a week, the weekly digests of the weeks in a month (those ending in that month); oldest to newest.
     * Pieces deleted by the user do not count: they are not used as input, do not count as "finished level below", and their time does not count as "the level below was redone".
     */
    private fun lower(kind: SpanKind, start: Long): List<Lower> = when (kind) {
        SpanKind.Week -> days.values.filter { !it.removed && weekOf(it.day) == start }.sortedBy { it.day }.map { Lower(it.day, it.madeAtMs, it.partial, it.lines, it.leftOut) }
        SpanKind.Month -> weeks.values.filter { !it.removed && monthOfWeek(it.start) == start }.sortedBy { it.start }.map { Lower(it.start, it.madeAtMs, it.partial, it.lines, it.leftOut) }
    }

    /** When the complete pieces of the level below were made (empty if there are none): whether the level above exists and whether it must be redone depends only on complete ones. */
    private fun settledLower(kind: SpanKind, start: Long): List<Long> = lower(kind, start).filter { !it.partial }.map { it.madeAtMs }

    /** Whether this week (this month) should be (re)made: the level below has complete pieces, and this level has none yet, only a "so far" one, or the level below was redone after it was made. */
    private fun needsSpan(kind: SpanKind, start: Long): Boolean {
        val made = settledLower(kind, start)
        if (made.isEmpty()) return false
        val d = store(kind)[start] ?: return true
        // Deleted by the user: no longer made automatically
        if (d.removed) return false
        return d.partial || made.any { it > d.madeAtMs }
    }

    /** This day still owes a daily digest (it has lines, but no complete digest, or new lines came in after it was made). */
    private fun dayOwed(day: Long): Boolean = notes.any { it.day == day } && needsDigest(day)

    /** This week still owes a weekly digest: it should be (re)made, or it still has days that owe a daily digest (once those are done, this week has to be made). */
    private fun weekOwed(week: Long): Boolean = needsSpan(SpanKind.Week, week) || (week..week + 6).any(::dayOwed)

    /**
     * Which week is due for a weekly digest: the earliest week before the week of [today] that should be (re)made. Each day of the week is first passed to [waitForDay]
     * (the day, and whether it still owes a daily digest): if it says to wait, this week is held for now. Days that are owed are waited for until done, days that failed several tries are not waited for,
     * and days that still have notifications without a segment digest are waited for too. [skip] says this week failed several tries and is not made this time. Null if there is none.
     */
    fun dueWeek(today: Long, waitForDay: (day: Long, owed: Boolean) -> Boolean, skip: (Long) -> Boolean): Long? {
        val thisWeek = weekOf(today)
        return days.keys.asSequence().map(::weekOf).distinct().sorted().firstOrNull { w ->
            w < thisWeek && needsSpan(SpanKind.Week, w) && !skip(w) && (w..w + 6).none { waitForDay(it, dayOwed(it)) }
        }
    }

    /**
     * Which month is due for a monthly digest: the earliest month before the month of [today] that should be (re)made. Each week of the month (those ending in it) is first passed to [waitForWeek]
     * (the week, and whether it still owes a weekly digest): if it says to wait, this month is held for now. [skip] says this month is not made this time. Null if there is none.
     */
    fun dueMonth(today: Long, waitForWeek: (week: Long, owed: Boolean) -> Boolean, skip: (Long) -> Boolean): Long? {
        val thisMonth = monthOf(today)
        // Weeks of this month that have something: those with daily digests, those with lines
        val known = (days.keys.asSequence() + notes.asSequence().map { it.day }).map(::weekOf).distinct().toList()
        return weeks.keys.asSequence().map(::monthOfWeek).distinct().sorted().firstOrNull { m ->
            m < thisMonth && needsSpan(SpanKind.Month, m) && !skip(m) &&
                known.none { w -> monthOfWeek(w) == m && waitForWeek(w, weekOwed(w)) }
        }
    }

    /** Whether today's daily digest should first be (re)made before digesting upward: today has lines but no daily digest, or new lines came in after it was made. */
    /**
     * Whether a "so far" daily digest for today should be made automatically (for the thresholds see the group around [LearnTuning.TODAY_AUTO_MIN_NOTES]).
     * If today's was deleted by the user, it is not made again automatically.
     */
    fun todayAutoDue(today: Long, nowMs: Long): Boolean {
        val d = days[today]
        if (d?.removed == true) return false
        if (d != null && nowMs - d.madeAtMs < LearnTuning.TODAY_AUTO_INTERVAL_MS) return false
        val fresh = notes.filter { it.day == today && (d == null || it.madeAtMs > d.madeAtMs) }
        if (fresh.size < LearnTuning.TODAY_AUTO_MIN_NOTES) return false
        return fresh.size >= LearnTuning.TODAY_AUTO_READY_NOTES || nowMs - fresh.minOf { it.madeAtMs } >= LearnTuning.TODAY_AUTO_WAIT_MS
    }

    fun todayStale(today: Long): Boolean {
        val d = days[today]
        // Today's was deleted by the user: when this week's or this month's is asked for, it is not made again along the way
        if (d?.removed == true) return false
        return notes.any { it.day == today && (d == null || it.madeAtMs > d.madeAtMs) }
    }

    /**
     * Input for a weekly (monthly) digest: the lines of each piece of the level below, oldest to newest. When [withPartial] is false only the complete pieces are used (an automatic run does not take half-finished ones as input).
     * The total is at most [LearnTuning.SPAN_INPUT_CHARS] characters: over that, the pieces take turns, each keeping its first lines (the level below is sorted by importance).
     */
    fun spanInput(kind: SpanKind, start: Long, withPartial: Boolean): List<SpanInput> {
        val groups = lower(kind, start).filter { withPartial || !it.partial }.map { it.key to it.lines.filter { l -> l.text.isNotBlank() } }
        val taken = IntArray(groups.size)
        var chars = 0
        var round = 0
        var full = false
        while (!full && groups.indices.any { round < groups[it].second.size }) {
            for (i in groups.indices) {
                val line = groups[i].second.getOrNull(round) ?: continue
                if (chars > 0 && chars + line.text.length > LearnTuning.SPAN_INPUT_CHARS) { full = true; break }
                taken[i] = round + 1
                chars += line.text.length
            }
            round++
        }
        return groups.flatMapIndexed { i, (from, lines) -> lines.take(taken[i]).map { SpanInput(from, it) } }
    }

    /**
     * Records a week's (a month's) digest, replacing the previous one. [input] is the lines that were sent (indices match [NoteSignal.entries]).
     * It is recorded even with no lines at all (it has been done; there was nothing worth saying). Each line records its basis all the way down: which days (which weeks), which segment digests, which apps.
     */
    fun setSpan(kind: SpanKind, start: Long, input: List<SpanInput>, lines: List<NoteSignal>, nowMs: Long, partial: Boolean, brief: String? = null) {
        val alive = notes.mapTo(HashSet()) { it.id }
        // Whether a sent line is still there: matched by text and app, not by comparing the whole record. If segment digests expire while the request is in flight, some of the ids recorded on the line are struck out, but the line itself is unchanged
        fun there(i: SpanInput): Boolean = when (kind) {
            SpanKind.Week -> days[i.from]?.lines
            SpanKind.Month -> weeks[i.from]?.lines
        }?.any { it.text == i.line.text && it.apps == i.line.apps } == true
        val out = lines.mapNotNull { l ->
            val cited = l.entries.distinct().filter { it in input.indices }.map { input[it] }
            // Some of the lines it was based on are gone (deleted while the request was in flight, or their app was cleared): drop the whole line
            if (cited.isEmpty() || l.text.isBlank() || cited.any { !there(it) }) null
            else DigestLine(
                l.text,
                notes = cited.flatMap { it.line.notes }.distinct().filter { it in alive },
                apps = cited.flatMap { it.line.apps }.distinct(),
                days = if (kind == SpanKind.Week) cited.map { it.from }.distinct() else cited.flatMap { it.line.days }.distinct(),
                weeks = if (kind == SpanKind.Month) cited.map { it.from }.distinct() else emptyList(),
            )
        }
        // The made time is no earlier than the time any piece of the level below was made: otherwise right after being made it would count as "the level below was redone" again
        val made = maxOf(nowMs, lower(kind, start).maxOfOrNull { it.madeAtMs } ?: 0)
        // How many lines the level below has in total and how many were put in: the difference is what did not fit. What the level below left out when it was made counts too:
        // a weekly digest written from an incomplete daily digest has not seen the whole week either
        val used = lower(kind, start).filter { partial || !it.partial }
        val available = used.sumOf { l -> l.lines.count { it.text.isNotBlank() } }
        store(kind)[start] = SpanDigest(
            start, made, out, partial, input.size,
            leftOut = (available - input.size).coerceAtLeast(0) + used.sumOf { it.leftOut },
            // Same as [setDay]: some of the sent lines disappeared while the request was in flight (that day's or that week's digest was deleted, its app was cleared), so drop the brief
            brief = if (input.all(::there)) kept(brief, out.size, lines.size) else "",
        ).let { d -> if (d.brief.isEmpty()) d else d.copy(briefApps = input.flatMap { it.line.apps }.distinct()) }
    }

    /**
     * The user deletes a week's (a month's) digest: a "deleted" marker stays in its place and it is no longer made automatically; when a weekly digest is deleted, the lines in the monthly digest based on it are removed too.
     * Returns false if there is no such piece or it was already deleted.
     */
    fun deleteSpan(kind: SpanKind, start: Long): Boolean {
        val d = store(kind)[start]?.takeIf { !it.removed } ?: return false
        store(kind)[start] = SpanDigest(start, d.madeAtMs, emptyList(), removed = true)
        if (kind == SpanKind.Week) {
            dropLines(fromDays = false) { start in it.weeks }
            // The monthly digest's brief is cleared along with it (the Monday itself falls in this week and in this month)
            clearBriefs(start, fromDay = false)
        }
        return true
    }

    /**
     * Something from day [day] was deleted: clear the briefs of that day, its week and its month, whether or not any of their lines were removed because of it.
     * A brief may mention lines the model wrote beyond the limit that were not stored ([NoteDrop.OverLimit]); such lines have no record to look up, so on deletion the brief can only be cleared as well.
     * When [fromDay] is false only the week and month briefs are cleared. Returns true if anything was cleared.
     */
    private fun clearBriefs(day: Long, fromDay: Boolean = true): Boolean {
        var changed = false
        if (fromDay) days[day]?.takeIf { it.brief.isNotEmpty() }?.let { days[day] = it.copy(brief = ""); changed = true }
        val week = weekOf(day)
        weeks[week]?.takeIf { it.brief.isNotEmpty() }?.let { weeks[week] = it.copy(brief = ""); changed = true }
        val month = monthOfWeek(week)
        months[month]?.takeIf { it.brief.isNotEmpty() }?.let { months[month] = it.copy(brief = ""); changed = true }
        return changed
    }

    /** The brief is kept only when not one accepted line is missing and there is at least one line (lines whose basis disappeared while the request was in flight are dropped whole; see [setDay]). */
    private fun kept(brief: String?, stored: Int, given: Int): String = if (stored > 0 && stored == given) brief.orEmpty() else ""

    /**
     * Removes the lines matching [gone] from the levels above: starting from the daily digests when [fromDays] is true, otherwise only weeks and months. Returns true if anything was removed.
     * A piece that lost lines also has its brief cleared (see [DayDigest.brief]).
     */
    private fun dropLines(fromDays: Boolean, gone: (DigestLine) -> Boolean): Boolean {
        var changed = false
        if (fromDays) for ((k, d) in days.entries.toList()) {
            val left = d.lines.filterNot(gone)
            if (left.size != d.lines.size) { days[k] = d.copy(lines = left, brief = ""); changed = true }
        }
        for (m in listOf(weeks, months)) for ((k, d) in m.entries.toList()) {
            val left = d.lines.filterNot(gone)
            if (left.size != d.lines.size) { m[k] = d.copy(lines = left, brief = ""); changed = true }
        }
        return changed
    }

    fun all(): List<DigestNote> = notes.toList()

    /** The lines of one day, oldest to newest by the time of the notifications they are based on. */
    fun notes(day: Long): List<DigestNote> = notes.filter { it.day == day }.sortedBy { it.fromMs }

    /**
     * Records the segment digests of one batch. [entries] is the batch that was sent (indices match [NoteSignal.entries]); the app comes from how we split the batches, not from the model.
     * Returns how many new lines were recorded.
     */
    fun add(packageName: String, entries: List<NoticeEntry>, signals: List<NoteSignal>, zone: ZoneId, nowMs: Long = 0): Int {
        var added = 0
        for (s in signals) {
            val cited = s.entries.distinct().filter { it in entries.indices }.map { entries[it] }
            if (cited.isEmpty() || s.text.isBlank()) continue
            val from = cited.minOf { it.atMs }
            val to = cited.maxOf { it.atMs }
            val title = cited.map { it.title }.distinct().singleOrNull()?.takeIf(String::isNotBlank)
                ?.let { ContactIdentity.displayName(it) }
            var id = newId()
            while (notes.any { it.id == id }) id = newId()
            notes += DigestNote(id, packageName, TopicPool.dayOf(to, zone), from, to, cited.size, title, s.text, nowMs)
            added++
        }
        return added
    }

    /**
     * Removes what is outside the retention period ([today] is today's epoch day). Returns true if anything was removed. Expiry does not propagate upward: lines in the levels above stay.
     *
     * All four levels use the same rule: a piece counts from the last day it covers, is kept for N full days, and is removed on day N+1. For lines and daily digests the last day is that day itself,
     * for weekly digests it is the Sunday, for monthly digests the last day of the month. (Counting monthly digests from the start of the month would delete them almost a month earlier than the other three levels.)
     */
    fun expire(today: Long): Boolean {
        val a = notes.removeAll { it.day < today - LearnTuning.NOTES_KEEP_DAYS }
        val b = days.keys.removeAll { it < today - LearnTuning.DAYS_KEEP }
        val c = weeks.keys.removeAll { it + 6 < today - LearnTuning.WEEKS_KEEP_DAYS }
        val d = months.keys.removeAll { lastDayOfMonth(it) < today - LearnTuning.MONTHS_KEEP_DAYS }
        // Strike expired segment digests from the basis of the lines at every level: they can no longer be deleted on their own, and keeping their ids only wastes space
        if (a) forgetDeadNotes()
        return a || b || c || d
    }

    /** The last day (epoch day) of the month starting at [monthStart]. */
    private fun lastDayOfMonth(monthStart: Long): Long = java.time.LocalDate.ofEpochDay(monthStart).plusMonths(1).toEpochDay() - 1

    private fun forgetDeadNotes() {
        val alive = notes.mapTo(HashSet()) { it.id }
        fun trim(lines: List<DigestLine>): List<DigestLine>? =
            if (lines.none { l -> l.notes.any { it !in alive } }) null else lines.map { l -> l.copy(notes = l.notes.filter { it in alive }) }
        for ((k, d) in days.entries.toList()) trim(d.lines)?.let { days[k] = d.copy(lines = it) }
        for (m in listOf(weeks, months)) for ((k, d) in m.entries.toList()) trim(d.lines)?.let { m[k] = d.copy(lines = it) }
    }

    /** An app that is no longer digested: its segment digests are removed; lines in the daily, weekly and monthly digests based on it are removed too (even if they were also based on other apps). Returns true if anything changed. */
    fun removePackages(keep: (String) -> Boolean): Boolean {
        // The days on which it has lines: clear the brief even if no stored line was based on it (see [clearBriefs])
        val touched = notes.filter { !keep(it.packageName) }.mapTo(HashSet()) { it.day }
        val a = notes.removeAll { !keep(it.packageName) }
        val b = dropLines(fromDays = true) { line -> !line.apps.all(keep) }
        var c = false
        for (day in touched) if (clearBriefs(day)) c = true
        // Days whose segment digests have already expired can no longer be looked up: go by the sources the brief recorded itself. A brief without recorded sources (stored before this field was added)
        // cannot tell what it was written from, so it is cleared whenever an app is cleared
        fun stale(brief: String, apps: List<String>) = brief.isNotEmpty() && (apps.isEmpty() || !apps.all(keep))
        for ((k, d) in days.entries.toList()) if (stale(d.brief, d.briefApps)) { days[k] = d.copy(brief = "", briefApps = emptyList()); c = true }
        for (m in listOf(weeks, months)) for ((k, d) in m.entries.toList()) {
            if (stale(d.brief, d.briefApps)) { m[k] = d.copy(brief = "", briefApps = emptyList()); c = true }
        }
        return a || b || c
    }

    /**
     * The user deletes a day's daily digest: a "deleted" marker stays in its place and it is no longer made automatically (even if notifications for that day are picked up later);
     * lines in the weekly and monthly digests based on this day are removed too. Returns false if there is no such piece or it was already deleted.
     */
    fun deleteDay(day: Long): Boolean {
        val d = days[day]?.takeIf { !it.removed } ?: return false
        days[day] = DayDigest(day, d.madeAtMs, emptyList(), removed = true)
        dropLines(fromDays = false) { day in it.days }
        clearBriefs(day, fromDay = false)
        return true
    }

    /**
     * The user deletes one segment digest line. Lines in the daily, weekly and monthly digests based on it are removed too: a merged line still carries what it said, so deleting only this line would delete nothing.
     * Returns true if anything changed.
     */
    fun delete(id: String): Boolean {
        val day = notes.firstOrNull { it.id == id }?.day ?: return false
        notes.removeAll { it.id == id }
        dropLines(fromDays = true) { id in it.notes }
        clearBriefs(day)
        return true
    }

    fun clear(): Boolean {
        if (notes.isEmpty() && days.isEmpty() && weeks.isEmpty() && months.isEmpty()) return false
        notes.clear()
        days.clear()
        weeks.clear()
        months.clear()
        return true
    }

    companion object {
        /** The Monday (epoch day) of the week this day falls in (1970-01-01 was a Thursday). */
        fun weekOf(day: Long): Long = day - Math.floorMod(day + 3, 7L)

        /** The first day (epoch day) of the month this day falls in. */
        fun monthOf(day: Long): Long = java.time.LocalDate.ofEpochDay(day).withDayOfMonth(1).toEpochDay()

        /** Which month this week (given by its Monday) counts toward: the month in which it ends (its Sunday). */
        fun monthOfWeek(week: Long): Long = monthOf(week + 6)

        /**
         * Which days the monthly digest of this month (given by its first day) actually covers: from the Monday of the first week counted toward it to the Sunday of the last week counted toward it.
         * So the start of a month may include the last few days of the previous month, and the last few days of a month (when that week ends in the next month) count toward the next month.
         */
        fun monthCover(month: Long): LongRange {
            val next = java.time.LocalDate.ofEpochDay(month).plusMonths(1).toEpochDay()
            val lastWeek = weekOf(next - 1).let { if (it + 6 < next) it else it - 7 }
            return weekOf(month)..lastWeek + 6
        }
    }
}
