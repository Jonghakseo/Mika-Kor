// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.trigger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class ExecutionWindowTest {
    /**
     * 요일이 붙은 창 여러 개: 평일에는 세 구간에서만, 주말에는 종일 열린다.
     * 한국향 포크: 원본은 이 동작을 「할인 시간대」 선택의 창으로 봤다. 그 선택을 빼서 같은 꼴의 창을 여기에 직접 적는다.
     */
    @Test fun weekdayWindowsOpenInTheirSlotsAndWeekendWindowsAllDay() {
        val windows = listOf(
            ExecutionWindow(0, 60, listOf(1, 2, 3, 4, 5)),
            ExecutionWindow(4 * 60, 6 * 60, listOf(1, 2, 3, 4, 5)),
            ExecutionWindow(10 * 60, 24 * 60, listOf(1, 2, 3, 4, 5)),
            ExecutionWindow(0, 24 * 60, listOf(6, 7)),
        )
        fun at(text: String) = Instant.parse(text).toEpochMilli()

        assertTrue(isWithinExecutionWindow(windows, "UTC", at("2026-11-02T00:59:00Z")))
        assertFalse(isWithinExecutionWindow(windows, "UTC", at("2026-11-02T01:00:00Z")))
        assertFalse(isWithinExecutionWindow(windows, "UTC", at("2026-11-02T03:59:00Z")))
        assertTrue(isWithinExecutionWindow(windows, "UTC", at("2026-11-02T04:00:00Z")))
        assertFalse(isWithinExecutionWindow(windows, "UTC", at("2026-11-02T06:00:00Z")))
        assertFalse(isWithinExecutionWindow(windows, "UTC", at("2026-11-02T09:59:00Z")))
        assertTrue(isWithinExecutionWindow(windows, "UTC", at("2026-11-02T10:00:00Z")))
        assertTrue(isWithinExecutionWindow(windows, "UTC", at("2026-11-07T01:00:00Z")))
        assertTrue(isWithinExecutionWindow(windows, "UTC", at("2026-11-08T06:00:00Z")))
        assertEquals(at("2026-11-02T04:00:00Z"), nextExecutionWindowAt(windows, "UTC", at("2026-11-02T01:00:00Z")))
    }

    @Test fun customWindowCrossesMidnightAndResumesAtNextOpening() {
        val windows = listOf(ExecutionWindow(22 * 60, 2 * 60))
        fun at(text: String) = Instant.parse(text).toEpochMilli()

        assertEquals(at("2026-11-06T22:00:00Z"), nextExecutionWindowAt(windows, "UTC", at("2026-11-06T21:00:00Z")))
        assertEquals(at("2026-11-06T23:00:00Z"), nextExecutionWindowAt(windows, "UTC", at("2026-11-06T23:00:00Z")))
        assertEquals(at("2026-11-07T01:00:00Z"), nextExecutionWindowAt(windows, "UTC", at("2026-11-07T01:00:00Z")))
        assertEquals(at("2026-11-07T22:00:00Z"), nextExecutionWindowAt(windows, "UTC", at("2026-11-07T02:00:00Z")))
    }

    @Test fun dstGapSkipsNonExecutableOpening() {
        val windows = listOf(ExecutionWindow(2 * 60 + 30, 3 * 60))
        val at = Instant.parse("2026-03-08T05:00:00Z").toEpochMilli()

        val next = nextExecutionWindowAt(windows, "America/New_York", at)

        assertEquals(Instant.parse("2026-03-09T06:30:00Z").toEpochMilli(), next)
        assertTrue(isWithinExecutionWindow(windows, "America/New_York", next))
    }

    @Test fun previewShowsDeferredIntervalRunsRatherThanRawTriggerTimes() {
        val start = Instant.parse("2026-11-06T08:00:00Z").toEpochMilli()
        val plan = TriggerDefinition(
            "interval", "thread", "check", start, intervalMs = 3_600_000,
            executionWindowZone = "UTC", executionWindows = listOf(ExecutionWindow(9 * 60, 10 * 60)),
        )

        assertEquals(
            listOf("2026-11-06T09:00:00Z", "2026-11-07T09:00:00Z"),
            upcoming(plan, start, 2).map { Instant.ofEpochMilli(it).toString() },
        )
    }

    @Test fun upcomingKeepsPendingCalendarAndIntervalRunsUntilTheirWindowOpens() {
        val due = Instant.parse("2026-11-06T08:00:00Z").toEpochMilli()
        val window = listOf(ExecutionWindow(9 * 60, 10 * 60))
        val interval = TriggerDefinition(
            "interval", "thread", "check", due, intervalMs = 6 * 3_600_000,
            executionWindowZone = "UTC", executionWindows = window,
        )
        val calendar = TriggerDefinition(
            "calendar", "thread", "check", due, calendarTime = "08:00", calendarZone = "UTC",
            executionWindowZone = "UTC", executionWindows = window,
        )

        assertEquals(
            listOf("2026-11-06T09:00:00Z", "2026-11-07T09:00:00Z"),
            upcoming(interval, Instant.parse("2026-11-06T09:00:00Z").toEpochMilli(), 2).map { Instant.ofEpochMilli(it).toString() },
        )
        assertEquals(
            listOf("2026-11-06T09:00:00Z", "2026-11-07T09:00:00Z"),
            upcoming(calendar, Instant.parse("2026-11-06T08:30:00Z").toEpochMilli(), 2).map { Instant.ofEpochMilli(it).toString() },
        )
    }

    @Test fun upcomingOneShotNeverReturnsAPastDeferredRun() {
        val plan = TriggerDefinition(
            "once", "thread", "check", Instant.parse("2026-11-06T08:00:00Z").toEpochMilli(),
            executionWindowZone = "UTC", executionWindows = listOf(ExecutionWindow(9 * 60, 10 * 60)),
        )

        assertEquals(
            listOf("2026-11-06T09:30:00Z"),
            upcoming(plan, Instant.parse("2026-11-06T09:30:00Z").toEpochMilli(), 1).map { Instant.ofEpochMilli(it).toString() },
        )
        assertEquals(
            listOf("2026-11-07T09:00:00Z"),
            upcoming(plan, Instant.parse("2026-11-06T10:30:00Z").toEpochMilli(), 1).map { Instant.ofEpochMilli(it).toString() },
        )
    }
}
