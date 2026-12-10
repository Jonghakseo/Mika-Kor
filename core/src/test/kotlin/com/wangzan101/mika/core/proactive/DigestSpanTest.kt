// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.proactive

import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The part of [DigestPool] for weekly digests (level 3) and monthly digests (level 4): which one is due, input, storing, deletion propagating upward, retention. */
class DigestSpanTest {
    private val utc = ZoneOffset.UTC
    private val dayMs = LearnTuning.DAY_MS
    private var n = 0
    private fun pool(data: DigestData = DigestData()) = DigestPool(data) { "d${++n}" }
    private fun day(y: Int, m: Int, d: Int) = LocalDate.of(y, m, d).toEpochDay()

    // 2024-09-30 is a Monday; this week runs to 10-06 (Sunday) and belongs to October
    private val mon = day(2024, 9, 30)
    private val nextMon = mon + 7
    private val oct = day(2024, 10, 1)
    private val nov = day(2024, 11, 1)

    private val noWait = { _: Long, _: Boolean -> false }
    private val waitIfOwed = { _: Long, owed: Boolean -> owed }
    private val noSkip = { _: Long -> false }

    /** Records some segment-digest lines for the day [day] (one line per notification segment), without making a daily digest. Returns these lines. */
    private fun notes(p: DigestPool, day: Long, vararg texts: String, pkg: String = "com.chat", madeAt: Long = day * dayMs + 20 * 3_600_000L): List<DigestNote> {
        val before = p.all().map { it.id }.toSet()
        val entries = texts.indices.map { NoticeEntry(pkg, day * dayMs + 9 * 3_600_000L + it, "群", "甲", "x", keyId = "k", sig = it) }
        p.add(pkg, entries, texts.mapIndexed { i, t -> NoteSignal(listOf(i), "句:$t") }, utc, nowMs = madeAt)
        return p.all().filter { it.id !in before }
    }

    /** Records segment digests for the day [day] and makes a daily digest: one line per segment-digest line (the text is [texts]). */
    private fun dayWith(p: DigestPool, day: Long, vararg texts: String, pkg: String = "com.chat", partial: Boolean = false, madeAt: Long = day * dayMs + 23 * 3_600_000L): List<DigestNote> {
        val added = notes(p, day, *texts, pkg = pkg, madeAt = madeAt - 1)
        val input = p.dayInput(day)
        p.setDay(day, input, input.indices.map { NoteSignal(listOf(it), input[it].text.removePrefix("句:")) }, madeAt, partial)
        return added
    }

    private fun week(p: DigestPool, start: Long, at: Long, partial: Boolean = false, pick: (List<SpanInput>) -> List<NoteSignal> = { all -> all.indices.map { NoteSignal(listOf(it), "周:" + all[it].line.text) } }) {
        val input = p.spanInput(SpanKind.Week, start, withPartial = partial)
        p.setSpan(SpanKind.Week, start, input, pick(input), at, partial)
    }

    @Test fun weeksRunMondayToSundayAndBelongToTheMonthTheyEndIn() {
        assertEquals(mon, DigestPool.weekOf(mon))
        assertEquals(mon, DigestPool.weekOf(mon + 6))
        assertEquals(nextMon, DigestPool.weekOf(mon + 7))
        assertEquals(mon - 7, DigestPool.weekOf(mon - 1))
        // 1970-01-01 is a Thursday: the Monday of its week is before the epoch
        assertEquals(-3L, DigestPool.weekOf(0))
        assertEquals(oct, DigestPool.monthOf(day(2024, 10, 31)))
        assertEquals(nov, DigestPool.monthOf(nov))
        // The week starting 9-30 ends on 10-06: it belongs to October; the week starting 10-28 ends on 11-03: it belongs to November
        assertEquals(oct, DigestPool.monthOfWeek(mon))
        assertEquals(nov, DigestPool.monthOfWeek(day(2024, 10, 28)))
    }

    // Which week is due: the earliest week that is over, has complete daily digests, and has no complete weekly digest yet; days in it still owing a daily digest are waited for first
    @Test fun dueWeekIsTheEarliestFinishedWeekWhoseDaysAreDone() {
        val p = pool()
        dayWith(p, mon, "周一的事")
        dayWith(p, mon + 2, "周三的事")
        dayWith(p, nextMon, "下周一的事")
        // This week isn't over yet
        assertNull(p.dueWeek(mon + 6, waitIfOwed, noSkip))
        assertEquals(mon, p.dueWeek(nextMon, waitIfOwed, noSkip))
        // Friday has lines without a daily digest yet: wait; when told not to wait (several tries failed), make it
        notes(p, mon + 4, "周五的事")
        assertNull(p.dueWeek(nextMon, waitIfOwed, noSkip))
        assertEquals(mon, p.dueWeek(nextMon, noWait, noSkip))
        // The caller can also tell it to wait (that day still has notifications without a segment digest)
        assertNull(p.dueWeek(nextMon, { d, _ -> d == mon + 5 }, noSkip))
        assertNull(p.dueWeek(nextMon, noWait) { it == mon })
        // After it is made, the next week is up (if it is over)
        week(p, mon, at = nextMon * dayMs)
        assertNull(p.dueWeek(nextMon + 6, noWait, noSkip))
        assertEquals(nextMon, p.dueWeek(nextMon + 7, noWait, noSkip))
    }

    // After the weekly digest is made, the daily digest of one of its days was redone (notifications were caught up): this week is redone along with it, and only once
    @Test fun aWeekIsRedoneWhenOneOfItsDaysIsRedoneLater() {
        val p = pool()
        dayWith(p, mon, "周一的事")
        week(p, mon, at = nextMon * dayMs)
        assertNull(p.dueWeek(nextMon, waitIfOwed, noSkip))
        p.setDay(mon, p.dayInput(mon), listOf(NoteSignal(listOf(0), "重做的周一")), nextMon * dayMs + 5, partial = false)
        assertEquals(mon, p.dueWeek(nextMon, waitIfOwed, noSkip))
        week(p, mon, at = nextMon * dayMs + 9)
        assertNull(p.dueWeek(nextMon, waitIfOwed, noSkip))
        assertEquals(listOf("周:重做的周一"), p.span(SpanKind.Week, mon)!!.lines.map { it.text })
        // The time it was made is never earlier than the level below: even if the clock is set back, it doesn't keep redoing
        p.setDay(mon, p.dayInput(mon), emptyList(), nextMon * dayMs + 100, partial = false)
        week(p, mon, at = 5)
        assertNull(p.dueWeek(nextMon, waitIfOwed, noSkip))
        assertEquals(nextMon * dayMs + 100, p.span(SpanKind.Week, mon)!!.madeAtMs)
    }

    // The "so far" ones: automatic runs don't use partial daily digests as input; once a week is over, the so-far weekly digest is redone as a complete one
    @Test fun partialsAreOnlyForTheUserAndAreRedoneOnceThePeriodEnds() {
        val p = pool()
        dayWith(p, mon, "周一的事")
        dayWith(p, mon + 1, "周二到现在的", partial = true)
        assertEquals(listOf("周一的事"), p.spanInput(SpanKind.Week, mon, withPartial = false).map { it.line.text })
        assertEquals(listOf(mon to "周一的事", mon + 1 to "周二到现在的"), p.spanInput(SpanKind.Week, mon, withPartial = true).map { it.from to it.line.text })
        week(p, mon, at = (mon + 1) * dayMs + 1, partial = true)
        assertTrue(p.span(SpanKind.Week, mon)!!.partial)
        assertEquals(2, p.span(SpanKind.Week, mon)!!.inputCount)
        // Until Tuesday is over, this week still owes a daily digest
        assertNull(p.dueWeek(nextMon, waitIfOwed, noSkip))
        p.setDay(mon + 1, p.dayInput(mon + 1), listOf(NoteSignal(listOf(0), "周二完整的")), (mon + 2) * dayMs, partial = false)
        assertEquals(mon, p.dueWeek(nextMon, waitIfOwed, noSkip))
        // A week with only partial daily digests: nothing to make automatically
        val q = pool()
        dayWith(q, mon, "到现在的", partial = true)
        assertNull(q.dueWeek(nextMon, noWait, noSkip))
    }

    // Input too long: take from the days in turn, keeping each day's leading lines, rather than only the first few days
    @Test fun longInputKeepsTheFirstLinesOfEveryDay() {
        val p = pool()
        val long = "长".repeat(280)
        for (d in 0 until 7) dayWith(p, mon + d, *(0 until 15).map { "$d-$it$long" }.toTypedArray())
        val input = p.spanInput(SpanKind.Week, mon, withPartial = false)
        assertTrue(input.sumOf { it.line.text.length } <= LearnTuning.SPAN_INPUT_CHARS)
        val perDay = input.groupBy { it.from }.mapValues { it.value.size }
        assertEquals((0 until 7).map { mon + it }.toSet(), perDay.keys)
        assertTrue(perDay.toString(), perDay.values.max() - perDay.values.min() <= 1)
        // Each day keeps its leading lines, ordered by day and by original order
        assertEquals(input.map { it.from }, input.map { it.from }.sorted())
        assertTrue(input.filter { it.from == mon }.mapIndexed { i, l -> l.line.text.startsWith("0-$i") }.all { it })
        // When not long, everything goes in
        val q = pool()
        dayWith(q, mon, "a", "b", "c")
        assertEquals(3, q.spanInput(SpanKind.Week, mon, withPartial = false).size)
    }

    // Each weekly-digest line records its grounds all the way down: which days, which segment digests, which apps. A line that can't point to grounds, or whose grounds are gone, is dropped whole
    @Test fun weekLinesKeepTheirGroundsAllTheWayDown() {
        val p = pool()
        val a = dayWith(p, mon, "周一聊天的事")
        val b = dayWith(p, mon + 2, "周三邮件的事", pkg = "com.mail")
        val input = p.spanInput(SpanKind.Week, mon, withPartial = false)
        p.setSpan(SpanKind.Week, mon, input, listOf(NoteSignal(listOf(0, 1), "两天合起来"), NoteSignal(listOf(9), "没依据"), NoteSignal(listOf(1), " ")), 77, partial = false)
        val w = p.span(SpanKind.Week, mon)!!
        assertEquals(
            listOf(DigestLine("两天合起来", notes = (a + b).map { it.id }, apps = listOf("com.chat", "com.mail"), days = listOf(mon, mon + 2))),
            w.lines,
        )
        assertEquals(2, w.inputCount)
        assertEquals(listOf(mon), p.spans(SpanKind.Week).map { it.start })
        assertEquals(p.data(), pool(p.data()).data())
        // Wednesday's line was deleted while the request was in flight (the user deleted the segment digest it was grounded on): the line that merged it is dropped whole
        p.delete(b.single().id)
        p.setSpan(SpanKind.Week, mon, input, listOf(NoteSignal(listOf(0, 1), "两天合起来"), NoteSignal(listOf(0), "只有周一")), 78, partial = false)
        assertEquals(listOf("只有周一"), p.span(SpanKind.Week, mon)!!.lines.map { it.text })
    }

    /** Two weeks, each with a weekly digest, then combined into October's monthly digest (one line per weekly-digest line). */
    private fun twoWeeksAndAMonth(p: DigestPool): Pair<List<DigestNote>, List<DigestNote>> {
        val first = dayWith(p, mon, "第一周聊天的事") + dayWith(p, mon + 1, "第一周邮件的事", pkg = "com.mail")
        val second = dayWith(p, nextMon, "第二周聊天的事")
        week(p, mon, at = nextMon * dayMs)
        week(p, nextMon, at = (nextMon + 7) * dayMs)
        val input = p.spanInput(SpanKind.Month, oct, withPartial = false)
        p.setSpan(SpanKind.Month, oct, input, input.indices.map { NoteSignal(listOf(it), "月:" + input[it].line.text) } +
            NoteSignal(input.indices.toList(), "月:三件事合在一起"), nov * dayMs, partial = false)
        return first to second
    }

    // Monthly digest: the input is the weekly digests of the weeks ending in this month; each line records which weeks, which days, which segment digests, which apps
    @Test fun monthLinesAreBuiltFromTheWeeksThatEndInTheMonth() {
        val p = pool()
        val (first, second) = twoWeeksAndAMonth(p)
        val m = p.span(SpanKind.Month, oct)!!
        assertEquals(listOf("月:周:第一周聊天的事", "月:周:第一周邮件的事", "月:周:第二周聊天的事", "月:三件事合在一起"), m.lines.map { it.text })
        assertEquals(DigestLine("月:周:第一周邮件的事", notes = listOf(first[1].id), apps = listOf("com.mail"), days = listOf(mon + 1), weeks = listOf(mon)), m.lines[1])
        val all = m.lines[3]
        assertEquals(listOf(mon, nextMon), all.weeks)
        assertEquals(listOf(mon, mon + 1, nextMon), all.days)
        assertEquals((first + second).map { it.id }, all.notes)
        assertEquals(listOf("com.chat", "com.mail"), all.apps)
        assertEquals(p.data(), pool(p.data()).data())
    }

    // Which month is due: the earliest month that is over, has complete weekly digests, and has no complete monthly digest yet; weeks in it still owing a weekly digest are waited for first
    @Test fun dueMonthWaitsForItsWeeks() {
        val p = pool()
        dayWith(p, mon, "第一周的事")
        dayWith(p, nextMon, "第二周的事")
        week(p, mon, at = nextMon * dayMs)
        // October isn't over yet
        assertNull(p.dueMonth(day(2024, 10, 31), waitIfOwed, noSkip))
        // The second week's weekly digest isn't made yet: wait; when told not to wait, make it
        assertNull(p.dueMonth(nov, waitIfOwed, noSkip))
        assertEquals(oct, p.dueMonth(nov, noWait, noSkip))
        assertNull(p.dueMonth(nov, noWait) { it == oct })
        week(p, nextMon, at = (nextMon + 7) * dayMs)
        assertEquals(oct, p.dueMonth(nov, waitIfOwed, noSkip))
        // A week in this month has only lines and not even daily digests yet: wait as well (once those are made, that week needs a weekly digest)
        notes(p, nextMon + 7, "第三周的事")
        assertNull(p.dueMonth(nov, waitIfOwed, noSkip))
        assertEquals(oct, p.dueMonth(nov, noWait, noSkip))
        val input = p.spanInput(SpanKind.Month, oct, withPartial = false)
        p.setSpan(SpanKind.Month, oct, input, emptyList(), nov * dayMs, partial = false)
        assertNull(p.dueMonth(nov, noWait, noSkip))
        // A week is redone afterwards: this month is redone along with it
        week(p, mon, at = nov * dayMs + 5)
        assertEquals(oct, p.dueMonth(nov, noWait, noSkip))
    }

    // Deletion propagates upward: deleting one segment-digest line removes the lines grounded on it at every level; nothing else changes
    @Test fun deletingANoteRemovesEveryLineBuiltOnIt() {
        val p = pool()
        val (first, _) = twoWeeksAndAMonth(p)
        assertTrue(p.delete(first[1].id))
        assertTrue(p.day(mon + 1)!!.lines.isEmpty())
        assertEquals(listOf("周:第一周聊天的事"), p.span(SpanKind.Week, mon)!!.lines.map { it.text })
        assertEquals(listOf("月:周:第一周聊天的事", "月:周:第二周聊天的事"), p.span(SpanKind.Month, oct)!!.lines.map { it.text })
        // No redo because of this (the level below was not redone)
        assertNull(p.dueWeek(nov, waitIfOwed, noSkip))
        assertNull(p.dueMonth(nov + 31, waitIfOwed, noSkip))
    }

    // Deleting a day's daily digest: lines in weekly and monthly digests grounded on that day are removed; deleting a week's weekly digest: monthly-digest lines grounded on it are removed
    @Test fun deletingADayOrAWeekRemovesTheLinesAbove() {
        val p = pool()
        twoWeeksAndAMonth(p)
        assertTrue(p.deleteDay(mon))
        assertEquals(listOf("周:第一周邮件的事"), p.span(SpanKind.Week, mon)!!.lines.map { it.text })
        assertEquals(listOf("月:周:第一周邮件的事", "月:周:第二周聊天的事"), p.span(SpanKind.Month, oct)!!.lines.map { it.text })
        assertTrue(p.deleteSpan(SpanKind.Week, nextMon))
        assertNull(p.span(SpanKind.Week, nextMon))
        assertEquals(listOf("月:周:第一周邮件的事"), p.span(SpanKind.Month, oct)!!.lines.map { it.text })
        assertFalse(p.deleteSpan(SpanKind.Week, nextMon))
        assertTrue(p.deleteSpan(SpanKind.Month, oct))
        assertTrue(p.spans(SpanKind.Month).isEmpty())
        // Deleting a monthly digest leaves the levels below alone
        assertEquals(1, p.spans(SpanKind.Week).size)
    }

    // Clearing an app: lines grounded on it are removed at every level (even if also grounded on other apps)
    @Test fun purgingAnAppReachesEveryLevel() {
        val p = pool()
        twoWeeksAndAMonth(p)
        assertTrue(p.removePackages { it != "com.mail" })
        assertEquals(listOf("周:第一周聊天的事"), p.span(SpanKind.Week, mon)!!.lines.map { it.text })
        assertEquals(listOf("月:周:第一周聊天的事", "月:周:第二周聊天的事"), p.span(SpanKind.Month, oct)!!.lines.map { it.text })
        assertFalse(p.removePackages { it != "com.mail" })
        assertTrue(p.clear())
        assertTrue(p.spans(SpanKind.Week).isEmpty() && p.spans(SpanKind.Month).isEmpty())
    }

    // Expiry does not propagate upward: when a lower level expires and is removed, lines above stay (they just no longer record the segment digests that are gone), and nothing is redone because of it; each level has its own retention
    @Test fun expiryDoesNotTravelUpward() {
        val p = pool()
        twoWeeksAndAMonth(p)
        assertTrue(p.expire(nextMon + LearnTuning.NOTES_KEEP_DAYS + 1))
        assertTrue(p.all().isEmpty())
        assertEquals(4, p.span(SpanKind.Month, oct)!!.lines.size)
        assertTrue((p.days().flatMap { it.lines } + p.spans(SpanKind.Week).flatMap { it.lines } + p.spans(SpanKind.Month).flatMap { it.lines }).all { it.notes.isEmpty() })
        assertTrue(p.expire(nextMon + LearnTuning.DAYS_KEEP + 1))
        assertTrue(p.days().isEmpty())
        assertEquals(2, p.spans(SpanKind.Week).size)
        assertNull(p.dueWeek(nextMon + 100, waitIfOwed, noSkip))
        assertNull(p.dueMonth(nextMon + 100, waitIfOwed, noSkip))
        // A weekly digest counts from the day it ends and is kept WEEKS_KEEP_DAYS days; a monthly digest counts from the last day of the month and is kept MONTHS_KEEP_DAYS days
        assertFalse(p.expire(mon + 6 + LearnTuning.WEEKS_KEEP_DAYS))
        assertTrue(p.expire(mon + 6 + LearnTuning.WEEKS_KEEP_DAYS + 1))
        assertEquals(listOf(nextMon), p.spans(SpanKind.Week).map { it.start })
        assertTrue(p.expire(nextMon + 6 + LearnTuning.WEEKS_KEEP_DAYS + 1))
        assertEquals(4, p.span(SpanKind.Month, oct)!!.lines.size)
        val octEnd = java.time.LocalDate.ofEpochDay(oct).plusMonths(1).toEpochDay() - 1
        assertFalse(p.expire(octEnd + LearnTuning.MONTHS_KEEP_DAYS))
        assertTrue(p.expire(octEnd + LearnTuning.MONTHS_KEEP_DAYS + 1))
        assertTrue(p.spans(SpanKind.Month).isEmpty())
    }

    // Before summing up further, whether today's daily digest needs to be (re)made first: today has lines but no digest, or new lines came after it was made
    @Test fun todayIsStaleWhenNotesCameAfterItsDigest() {
        val p = pool()
        assertFalse(p.todayStale(mon))
        notes(p, mon, "早上的事", madeAt = 100)
        assertTrue(p.todayStale(mon))
        p.setDay(mon, p.dayInput(mon), listOf(NoteSignal(listOf(0), "到现在的")), 200, partial = true)
        assertFalse(p.todayStale(mon))
        notes(p, mon, "下午的事", madeAt = 300)
        assertTrue(p.todayStale(mon))
    }

    // Saved by an older version (no weeks or months, no days or weeks on lines): still readable
    @Test fun olderFilesStillDecode() {
        val old = """{"version":1,"notes":[],"days":[{"day":$mon,"madeAtMs":5,"lines":[{"text":"旧的一句","notes":["d1"],"apps":["com.chat"]}],"noteCount":1}]}"""
        val data = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromString(DigestData.serializer(), old)
        val p = pool(data)
        assertEquals(DigestLine("旧的一句", listOf("d1"), listOf("com.chat")), p.day(mon)!!.lines.single())
        assertTrue(p.spans(SpanKind.Week).isEmpty())
        assertEquals(mon, p.dueWeek(nextMon, waitIfOwed, noSkip))
    }

    // Segment digests expired and were removed while a weekly-digest request was in flight (the ids recorded on lines are struck): the lines themselves are still there, so the result is stored as usual and must not be dropped whole as "grounds gone"
    @Test fun notesExpiringDuringARequestDoNotDropTheResult() {
        val p = pool()
        dayWith(p, mon, "周一的事")
        val input = p.spanInput(SpanKind.Week, mon, withPartial = false)
        assertTrue(p.expire(mon + LearnTuning.NOTES_KEEP_DAYS + 1))
        assertTrue(p.day(mon)!!.lines.single().notes.isEmpty())
        p.setSpan(SpanKind.Week, mon, input, listOf(NoteSignal(listOf(0), "周:周一的事")), 5, partial = false)
        val line = p.span(SpanKind.Week, mon)!!.lines.single()
        assertEquals("周:周一的事", line.text)
        assertTrue(line.notes.isEmpty())
        assertEquals(listOf(mon), line.days)
    }

    // Which days a monthly digest actually covers: from the Monday of the first week counted into it to the Sunday of the last week counted into it
    @Test fun aMonthCoversTheWeeksThatEndInIt() {
        // October 2024: 10-01 is a Tuesday and its week starts 9-30; 10-31 is a Thursday and its week ends 11-03, belonging to November, so October covers up to 10-27
        assertEquals(day(2024, 9, 30)..day(2024, 10, 27), DigestPool.monthCover(oct))
        // 11-30 is a Saturday and its week ends 12-01, belonging to December: November covers up to 11-24
        assertEquals(day(2024, 10, 28)..day(2024, 11, 24), DigestPool.monthCover(nov))
        // Month ends exactly on a Sunday: covers up to the month end; the 1st is exactly a Monday: starts from the 1st
        assertEquals(day(2025, 8, 31), DigestPool.monthCover(day(2025, 8, 1)).last)
        assertEquals(day(2025, 9, 1), DigestPool.monthCover(day(2025, 9, 1)).first)
        // Every day falls in exactly one month, consistent with what monthOfWeek says
        for (d in day(2024, 1, 1)..day(2026, 12, 31)) {
            val m = DigestPool.monthOfWeek(DigestPool.weekOf(d))
            assertTrue("$d", d in DigestPool.monthCover(m))
        }
    }

    // ---- Once deleted, not made again automatically ----

    // Deleting a day's daily digest: readers don't see it; whether it still has lines or new lines are caught up later, it is not made automatically again; it stays that way after saving and reading back
    @Test fun aDeletedDayIsNotMadeAgain() {
        val p = pool()
        dayWith(p, mon, "周一的事")
        assertTrue(p.deleteDay(mon))
        assertFalse(p.deleteDay(mon))
        assertNull(p.day(mon))
        assertTrue(p.days().isEmpty())
        assertTrue(p.dayRemoved(mon))
        assertEquals(1, p.notes(mon).size)
        assertNull(p.dueDay(mon + 1) { true })
        // Later, notifications of this day are caught up and written as lines
        notes(p, mon, "后来补收到的", madeAt = (mon + 1) * dayMs + 5)
        assertNull(p.dueDay(mon + 1) { true })
        val back = pool(p.data())
        assertNull(back.dueDay(mon + 1) { true })
        assertTrue(back.dayRemoved(mon) && back.days().isEmpty())
        // A day never made has nothing to delete
        assertFalse(p.deleteDay(mon + 3))
        // The user asks for it again: it is made and the mark is gone; that one is "so far", and after the day is over it is completed as usual
        p.setDay(mon, p.dayInput(mon), listOf(NoteSignal(listOf(0), "重新要的")), (mon + 1) * dayMs + 9, partial = true)
        assertFalse(p.dayRemoved(mon))
        assertEquals(listOf("重新要的"), p.day(mon)!!.lines.map { it.text })
        assertEquals(mon, p.dueDay(mon + 1) { true })
    }

    // To the weekly digest a deleted day simply isn't there: not used as input, no redo because of it, and a week with only that day is not recorded as "made, with nothing"
    @Test fun aDeletedDayIsInvisibleToItsWeek() {
        val p = pool()
        dayWith(p, mon, "周一的事")
        dayWith(p, mon + 2, "周三的事")
        week(p, mon, at = nextMon * dayMs)
        assertTrue(p.deleteDay(mon + 2))
        assertEquals(listOf("周:周一的事"), p.span(SpanKind.Week, mon)!!.lines.map { it.text })
        assertNull(p.dueWeek(nextMon, waitIfOwed, noSkip))
        assertEquals(listOf("周一的事"), p.spanInput(SpanKind.Week, mon, withPartial = true).map { it.line.text })
        // That day was deleted while the request was in flight: lines grounded on it are not written back
        val q = pool()
        dayWith(q, mon, "周一的事")
        dayWith(q, mon + 2, "周三的事")
        val input = q.spanInput(SpanKind.Week, mon, withPartial = false)
        q.deleteDay(mon + 2)
        q.setSpan(SpanKind.Week, mon, input, listOf(NoteSignal(listOf(0, 1), "两天合的"), NoteSignal(listOf(0), "只有周一")), nextMon * dayMs, partial = false)
        assertEquals(listOf("只有周一"), q.span(SpanKind.Week, mon)!!.lines.map { it.text })
        // The only day in a week was deleted: this week has nothing to make and owes nothing
        val r = pool()
        dayWith(r, mon, "周一的事")
        r.deleteDay(mon)
        assertNull(r.dueWeek(nextMon, waitIfOwed, noSkip))
        assertTrue(r.spanInput(SpanKind.Week, mon, withPartial = true).isEmpty())
        assertTrue(r.spans(SpanKind.Week).isEmpty())
    }

    // Deleting a week's weekly digest: it is not made automatically again, even if a daily digest of one of its days is redone later; it stays that way after saving and reading back; it comes back only when the user asks again
    @Test fun aDeletedWeekIsNotMadeAgain() {
        val p = pool()
        dayWith(p, mon, "周一的事")
        week(p, mon, at = nextMon * dayMs)
        assertTrue(p.deleteSpan(SpanKind.Week, mon))
        assertFalse(p.deleteSpan(SpanKind.Week, mon))
        assertNull(p.span(SpanKind.Week, mon))
        assertTrue(p.spans(SpanKind.Week).isEmpty())
        assertEquals(setOf(mon), p.removedSpans(SpanKind.Week))
        assertNull(p.dueWeek(nextMon, waitIfOwed, noSkip))
        // The level below was redone later
        p.setDay(mon, p.dayInput(mon), listOf(NoteSignal(listOf(0), "重做的周一")), nextMon * dayMs + 50, partial = false)
        assertNull(p.dueWeek(nextMon, waitIfOwed, noSkip))
        val back = pool(p.data())
        assertNull(back.dueWeek(nextMon, waitIfOwed, noSkip))
        assertEquals(setOf(mon), back.removedSpans(SpanKind.Week))
        // A weekly digest never made has nothing to delete
        assertFalse(p.deleteSpan(SpanKind.Week, nextMon))
        // The user asks for it again
        week(p, mon, at = nextMon * dayMs + 60, partial = true)
        assertTrue(p.removedSpans(SpanKind.Week).isEmpty())
        assertEquals(listOf("周:重做的周一"), p.span(SpanKind.Week, mon)!!.lines.map { it.text })
    }

    // To the monthly digest a deleted week simply isn't there: the monthly digest doesn't wait for it, doesn't use it as input, and isn't redone because of it; a deleted monthly digest is not made automatically again either
    @Test fun aDeletedWeekIsInvisibleToItsMonthAndADeletedMonthStaysDeleted() {
        val p = pool()
        twoWeeksAndAMonth(p)
        assertTrue(p.deleteSpan(SpanKind.Week, nextMon))
        assertEquals(listOf("月:周:第一周聊天的事", "月:周:第一周邮件的事"), p.span(SpanKind.Month, oct)!!.lines.map { it.text })
        assertNull(p.dueMonth(nov, waitIfOwed, noSkip))
        assertEquals(listOf(mon, mon), p.spanInput(SpanKind.Month, oct, withPartial = true).map { it.from })
        // When the monthly digest isn't made yet: a deleted week doesn't keep it waiting forever
        val q = pool()
        dayWith(q, mon, "第一周的事")
        dayWith(q, nextMon, "第二周的事")
        week(q, mon, at = nextMon * dayMs)
        week(q, nextMon, at = (nextMon + 7) * dayMs)
        q.deleteSpan(SpanKind.Week, nextMon)
        assertEquals(oct, q.dueMonth(nov, waitIfOwed, noSkip))
        assertEquals(listOf("周:第一周的事"), q.spanInput(SpanKind.Month, oct, withPartial = false).map { it.line.text })
        // The only week in a month was deleted: this month has nothing to make and is not recorded as "made, with nothing"
        val r = pool()
        dayWith(r, mon, "第一周的事")
        week(r, mon, at = nextMon * dayMs)
        r.deleteSpan(SpanKind.Week, mon)
        assertNull(r.dueMonth(nov, noWait, noSkip))
        assertTrue(r.spanInput(SpanKind.Month, oct, withPartial = true).isEmpty())
        // Deleting a monthly digest: even if a week is redone later, it is not made automatically again; it stays that way after reading back
        assertTrue(p.deleteSpan(SpanKind.Month, oct))
        assertEquals(setOf(oct), p.removedSpans(SpanKind.Month))
        week(p, mon, at = nov * dayMs + 5)
        assertNull(p.dueMonth(nov, noWait, noSkip))
        assertNull(pool(p.data()).dueMonth(nov, noWait, noSkip))
        assertTrue(p.spans(SpanKind.Month).isEmpty())
    }

    // Today's daily digest was deleted: asking for this week or month so far doesn't bring it back along the way; the marks are kept as long as their level and are cleared together when everything is cleared
    @Test fun deletedMarkersDoNotDragTodayBackAndExpireWithTheirLevel() {
        val p = pool()
        dayWith(p, mon, "今天的事", partial = true)
        p.deleteDay(mon)
        notes(p, mon, "后来的", madeAt = mon * dayMs + 23 * 3_600_000L + 5)
        assertFalse(p.todayStale(mon))
        assertTrue(p.dayRemoved(mon))
        assertTrue(p.expire(mon + LearnTuning.DAYS_KEEP + 1))
        assertFalse(p.dayRemoved(mon))
        val q = pool()
        dayWith(q, mon, "周一的事")
        week(q, mon, at = nextMon * dayMs)
        q.deleteSpan(SpanKind.Week, mon)
        q.deleteDay(mon)
        assertTrue(q.clear())
        assertTrue(q.removedSpans(SpanKind.Week).isEmpty() && !q.dayRemoved(mon))
    }


    // Summaries of weekly and monthly digests: stored; when a day (week) they are grounded on is deleted or an app is cleared, the summary of the digest that lost lines is cleared too
    @Test fun spanBriefsAreStoredAndClearedWithTheLinesTheyDescribed() {
        fun fresh() = pool().also { p ->
            dayWith(p, mon, "周一的事")
            dayWith(p, mon + 1, "周二的事", pkg = "com.mail")
            val w = p.spanInput(SpanKind.Week, mon, withPartial = false)
            p.setSpan(SpanKind.Week, mon, w, w.indices.map { NoteSignal(listOf(it), "周:" + w[it].line.text) }, (mon + 7) * dayMs, partial = false, brief = "这一周两件事")
            val m = p.spanInput(SpanKind.Month, oct, withPartial = true)
            p.setSpan(SpanKind.Month, oct, m, m.indices.map { NoteSignal(listOf(it), "月:" + m[it].line.text) }, (mon + 8) * dayMs, partial = true, brief = "这个月两件事")
        }
        fresh().let { p ->
            assertEquals("这一周两件事", p.span(SpanKind.Week, mon)!!.brief)
            assertEquals("这个月两件事", p.span(SpanKind.Month, oct)!!.brief)
            assertEquals("这一周两件事", pool(p.data()).span(SpanKind.Week, mon)!!.brief)
        }
        // Deleting a day's daily digest: lines in weeks and months grounded on it are removed, and summaries cleared
        fresh().let { p ->
            assertTrue(p.deleteDay(mon))
            assertEquals(listOf("周:周二的事"), p.span(SpanKind.Week, mon)!!.lines.map { it.text })
            assertEquals("", p.span(SpanKind.Week, mon)!!.brief)
            assertEquals("", p.span(SpanKind.Month, oct)!!.brief)
        }
        // Deleting a weekly digest: monthly-digest lines grounded on it are removed, and the summary cleared
        fresh().let { p ->
            assertTrue(p.deleteSpan(SpanKind.Week, mon))
            assertEquals("", p.span(SpanKind.Month, oct)!!.brief)
        }
        // Clear an app
        fresh().let { p ->
            assertTrue(p.removePackages { it != "com.mail" })
            assertEquals("", p.span(SpanKind.Week, mon)!!.brief)
            assertEquals("", p.span(SpanKind.Month, oct)!!.brief)
        }
        // Deleting a segment-digest line: the weekly and monthly summaries covering that day are cleared, even if no line is removed because of it (when segment digests have expired and lines no longer record them)
        fresh().let { p ->
            val extra = notes(p, mon + 2, "没进当日归纳的一句").single()
            assertTrue(p.delete(extra.id))
            assertEquals(2, p.span(SpanKind.Week, mon)!!.lines.size)
            assertEquals("", p.span(SpanKind.Week, mon)!!.brief)
            assertEquals("", p.span(SpanKind.Month, oct)!!.brief)
        }
        // Fewer lines accepted than given: not kept
        fresh().let { p ->
            val w = p.spanInput(SpanKind.Week, mon, withPartial = false)
            p.setSpan(SpanKind.Week, mon, w, listOf(NoteSignal(listOf(0), "只有一句"), NoteSignal(listOf(9), "没依据")), (mon + 9) * dayMs, partial = false, brief = "两件事")
            assertEquals("", p.span(SpanKind.Week, mon)!!.brief)
        }
    }
}
