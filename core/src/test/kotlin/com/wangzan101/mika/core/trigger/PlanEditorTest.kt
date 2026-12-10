// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.trigger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class PlanEditorTest {
    private val now = Instant.parse("2026-11-06T00:00:00Z").toEpochMilli()
    private val zone = "Asia/Shanghai"

    private fun draft() = newPlanDraft(now, java.time.ZoneId.of(zone)).copy(content = "check the weather")

    @Test fun copyingWeeklyPlanKeepsRulesButStartsPausedWithFreshHistory() {
        val original = TriggerDefinition(
            "plan", "thread", "goal", now, conditionGoal = "condition", idleOnly = true,
            calendarTime = "08:00", calendarTimes = listOf("08:00", "20:00"),
            calendarDays = listOf(1, 5), calendarZone = zone, notifyWhen = ConditionNotify.EachTimeMet,
            cooldownMs = 300_000, lastConditionMet = true, lastValue = "observed", baselineValue = "base",
            baselineAtMs = now, lastFiredAtMs = now, source = TriggerSource.External,
        )
        val copy = editedTrigger(original.toCopyPlanDraft(now), null, "copy", original.threadId, now)

        assertEquals("copy", copy.id)
        assertEquals(original.threadId, copy.threadId)
        assertEquals(original.goal, copy.goal)
        assertEquals(original.conditionGoal, copy.conditionGoal)
        assertEquals(original.calendarClocks(), copy.calendarClocks())
        assertEquals(original.calendarDays, copy.calendarDays)
        assertEquals(original.calendarZone, copy.calendarZone)
        assertEquals(original.notifyWhen, copy.notifyWhen)
        assertEquals(original.cooldownMs, copy.cooldownMs)
        assertEquals(TriggerSource.User, copy.source)
        assertTrue(copy.idleOnly)
        assertFalse(copy.enabled)
        assertNull(copy.lastConditionMet)
        assertNull(copy.lastValue)
        assertNull(copy.baselineValue)
        assertNull(copy.baselineAtMs)
        assertNull(copy.lastFiredAtMs)
    }

    @Test fun copyingAnExpiredReminderSuggestsAFutureTime() {
        val original = TriggerDefinition("plan", "thread", "remind me", now - 1, reminderText = "remind me")
        val copy = editedTrigger(original.toCopyPlanDraft(now), null, "copy", original.threadId, now)

        assertTrue(copy.nextAtMs > now)
        assertEquals(original.reminderText, copy.reminderText)
        assertFalse(copy.enabled)
    }

    @Test fun copyingAFutureIntervalKeepsItsFirstTimeAndCadence() {
        val original = TriggerDefinition("plan", "thread", "goal", now + 180_000, intervalMs = 900_000)
        val copy = editedTrigger(original.toCopyPlanDraft(now), null, "copy", original.threadId, now)

        assertEquals(original.nextAtMs, copy.nextAtMs)
        assertEquals(original.intervalMs, copy.intervalMs)
        assertFalse(copy.enabled)
    }

    /** "First run" on the copy page must be shown in local time; the UTC ISO string must not be stuffed into the yyyy-MM-dd HH:mm input field. */
    @Test fun copyingAFutureOncePlanShowsLocalTimeInsteadOfIso() {
        val original = TriggerDefinition("plan", "thread", "goal", now + 600_000)
        val draft = original.toCopyPlanDraft(now)

        assertEquals(formatPlanEditorTime(original.nextAtMs, draft.zone), draft.firstAt)
        assertFalse(draft.firstAt.contains('T'))
        val copy = editedTrigger(draft, null, "copy", original.threadId, now)
        assertEquals(original.nextAtMs, copy.nextAtMs)
    }

    /** A plan with seconds rounds up to the next minute: after dropping the seconds it must not fall before the current moment, or saving would be judged "time is not in the future". */
    @Test fun copyingAPlanWithSecondsRoundsUpToAWholeLocalMinute() {
        val original = TriggerDefinition("plan", "thread", "goal", now + 30_000)
        val draft = original.toCopyPlanDraft(now)
        val copy = editedTrigger(draft, null, "copy", original.threadId, now)

        assertTrue(copy.nextAtMs > now)
        assertTrue(copy.nextAtMs <= now + 90_000)
        assertEquals(formatPlanEditorTime(copy.nextAtMs, draft.zone), draft.firstAt)
        assertFalse(draft.firstAt.contains('T'))
    }

    /** An expired fixed-interval plan starts from its next scheduled run, and likewise the ISO string must not be stuffed into the input field. */
    @Test fun copyingAnExpiredIntervalStartsAtItsNextOccurrenceInLocalTime() {
        val original = TriggerDefinition("plan", "thread", "goal", now - 60_000, intervalMs = 300_000)
        val draft = original.toCopyPlanDraft(now)
        val copy = editedTrigger(draft, null, "copy", original.threadId, now)

        assertEquals(now + 240_000, copy.nextAtMs)
        assertEquals(original.intervalMs, copy.intervalMs)
        assertEquals(formatPlanEditorTime(copy.nextAtMs, draft.zone), draft.firstAt)
        assertFalse(draft.firstAt.contains('T'))
    }

    @Test fun createsOneShotWithIndependentIdentityAndMatchingPreview() {
        val input = draft().copy(firstAt = "2026-11-07 08:30")
        val plan = editedTrigger(input, null, "new-plan", "new-thread", now)

        assertEquals("new-plan", plan.id)
        assertEquals("new-thread", plan.threadId)
        assertEquals("check the weather", plan.goal)
        assertEquals(Instant.parse("2026-11-07T00:30:00Z").toEpochMilli(), plan.nextAtMs)
        assertNull(plan.intervalMs)
        assertNull(plan.calendarTime)
        assertTrue(plan.enabled)
        assertEquals(listOf(plan.nextAtMs), upcoming(plan, now, 3))
    }

    @Test fun createsIntervalAndCalendarRulesInTheirOwnZone() {
        val interval = editedTrigger(draft().copy(
            repeat = PlanRepeat.Interval,
            firstAt = "2026-11-07 08:30",
            intervalMinutes = "90",
        ), null, "interval", "thread", now)
        assertEquals(90 * 60_000L, interval.intervalMs)
        assertEquals(
            listOf(interval.nextAtMs, interval.nextAtMs + 90 * 60_000L, interval.nextAtMs + 180 * 60_000L),
            upcoming(interval, now, 3),
        )

        val weekly = editedTrigger(draft().copy(
            repeat = PlanRepeat.Weekly,
            clock = "09:15",
            weekdays = setOf(1, 5),
            zone = "America/New_York",
        ), null, "weekly", "thread", now)
        assertEquals("09:15", weekly.calendarTime)
        assertEquals("America/New_York", weekly.calendarZone)
        assertEquals(listOf(1, 5), weekly.calendarDays)
        assertEquals(3, upcoming(weekly, now, 3).size)
        assertNull(weekly.intervalMs)
    }

    @Test fun editsWithoutChangingOwnershipOrUnrelatedConditionHistory() {
        val original = TriggerDefinition(
            "plan", "thread", "old", now + 60_000,
            conditionGoal = "price is below 10",
            enabled = false,
            idleOnly = true,
            lastConditionMet = false,
            lastValue = "12",
            baselineValue = "11",
            baselineAtMs = 123,
            lastFiredAtMs = 100,
            cooldownMs = 300_000,
        )
        val edited = editedTrigger(original.toPlanDraft().copy(
            content = "new goal",
            firstAt = "2026-11-08 10:00",
        ), original, "ignored", "ignored", now)

        assertEquals("plan", edited.id)
        assertEquals("thread", edited.threadId)
        assertEquals("new goal", edited.goal)
        assertFalse(edited.enabled)
        assertTrue(edited.idleOnly)
        assertEquals(false, edited.lastConditionMet)
        assertEquals("12", edited.lastValue)
        assertEquals("11", edited.baselineValue)
        assertEquals(123L, edited.baselineAtMs)
        assertEquals(100L, edited.lastFiredAtMs)
    }

    @Test fun changedConditionStartsWithFreshComparisonState() {
        val original = TriggerDefinition(
            "plan", "thread", "goal", now + 60_000,
            conditionGoal = "old condition",
            lastConditionMet = true,
            lastValue = "old",
            baselineValue = "base",
            baselineAtMs = 123,
            lastFiredAtMs = 100,
        )
        val edited = editedTrigger(original.toPlanDraft().copy(condition = "new condition"), original, "x", "y", now)

        assertEquals("new condition", edited.conditionGoal)
        assertNull(edited.lastConditionMet)
        assertNull(edited.lastValue)
        assertNull(edited.baselineValue)
        assertNull(edited.baselineAtMs)
        assertNull(edited.lastFiredAtMs)
    }

    @Test fun fixedReminderUsesOneTextAndRejectsCondition() {
        val reminder = editedTrigger(draft().copy(
            content = "take a break",
            reminder = true,
            firstAt = "2026-11-07 08:30",
        ), null, "reminder", "thread", now)
        assertEquals("take a break", reminder.goal)
        assertEquals("take a break", reminder.reminderText)
        assertNull(reminder.conditionGoal)

        assertInvalid(draft().copy(reminder = true, condition = "something changed"), PlanValidation.ReminderWithCondition)
    }

    /**
     * 한국향 포크: 원본의 「할인 시간대」 선택으로 저장된 예약(UTC 기준 창 네 개)을 편집 화면에 올리면 시간대 제한이 없는 것으로 보이고,
     * 그대로 저장하면 창이 없어진다. 창 하나만 남아 하루 한 시간만 도는 예약이 되어서는 안 된다.
     */
    @Test fun plansSavedWithTheRetiredOffPeakChoiceAreEditedAsAnytime() {
        val retired = listOf(
            ExecutionWindow(0, 60, listOf(1, 2, 3, 4, 5)),
            ExecutionWindow(4 * 60, 6 * 60, listOf(1, 2, 3, 4, 5)),
            ExecutionWindow(10 * 60, 24 * 60, listOf(1, 2, 3, 4, 5)),
            ExecutionWindow(0, 24 * 60, listOf(6, 7)),
        )
        assertTrue(isRetiredOffPeakWindow("UTC", retired))
        val saved = TriggerDefinition("old", "thread", "check prices", now + 60_000, executionWindowZone = "UTC", executionWindows = retired)
        val draft = saved.toPlanDraft()
        assertEquals(PlanExecutionWindow.Anytime, draft.executionWindow)
        val resaved = editedTrigger(draft, saved, saved.id, saved.threadId, now)
        assertTrue(resaved.executionWindows.isEmpty())
        assertNull(resaved.executionWindowZone)
        // 사용자가 직접 정한 창은 꼴이 비슷해도 그대로다
        assertFalse(isRetiredOffPeakWindow("Asia/Seoul", retired))
        assertFalse(isRetiredOffPeakWindow("UTC", retired.take(1)))
        assertFalse(isRetiredOffPeakWindow("UTC", listOf(ExecutionWindow(0, 60))))
        assertFalse(isRetiredOffPeakWindow(null, emptyList()))
        val custom = TriggerDefinition("mine", "thread", "check", now + 60_000, executionWindowZone = "UTC", executionWindows = listOf(ExecutionWindow(0, 60)))
        assertEquals(PlanExecutionWindow.Custom, custom.toPlanDraft().executionWindow)
    }

    @Test fun executionWindowPresetsAndCustomTimesSurviveEditing() {
        // 한국향 포크: 원본에는 여기에 「할인 시간대」 선택이 저장되고 다시 읽히는지 보는 부분이 있었다. 그 선택은 뺐다.
        // 그 선택으로 저장돼 있던 예약이 어떻게 보이는지는 [plansSavedWithTheRetiredOffPeakChoiceAreEditedAsAnytime]이 본다
        assertEquals(listOf(PlanExecutionWindow.Anytime, PlanExecutionWindow.Custom), PlanExecutionWindow.entries.toList())

        val custom = editedTrigger(draft().copy(
            executionWindow = PlanExecutionWindow.Custom,
            windowStart = "22:00", windowEnd = "02:00",
        ), null, "custom", "thread", now)
        assertEquals(zone, custom.executionWindowZone)
        assertEquals(listOf(ExecutionWindow(22 * 60, 2 * 60)), custom.executionWindows)
        assertEquals("22:00", custom.toPlanDraft().windowStart)
        assertEquals("02:00", custom.toPlanDraft().windowEnd)

        val copy = editedTrigger(custom.toCopyPlanDraft(now), null, "copy", "thread", now)
        assertEquals(custom.executionWindows, copy.executionWindows)
        assertEquals(custom.executionWindowZone, copy.executionWindowZone)
    }

    @Test fun unchangedOneShotKeepsSecondsWithIndependentCustomZone() {
        val customZone = if (java.time.ZoneId.systemDefault().id == "UTC") "Asia/Shanghai" else "UTC"
        val nextAt = Instant.parse("2026-11-07T01:30:45.123Z").toEpochMilli()
        val original = TriggerDefinition(
            "plan", "thread", "goal", nextAt,
            executionWindowZone = customZone, executionWindows = listOf(ExecutionWindow(22 * 60, 2 * 60)),
        )

        val edited = editedTrigger(original.toPlanDraft().copy(content = "new goal"), original, "ignored", "ignored", now)

        assertEquals(nextAt, edited.nextAtMs)
        assertEquals(customZone, edited.executionWindowZone)
    }

    @Test fun calendarAndCustomExecutionZonesSurviveEditingIndependently() {
        val original = TriggerDefinition(
            "plan", "thread", "goal", now,
            calendarTime = "09:00", calendarZone = "UTC",
            executionWindowZone = "Asia/Shanghai", executionWindows = listOf(ExecutionWindow(22 * 60, 2 * 60)),
        )

        val edited = editedTrigger(original.toPlanDraft(), original, "ignored", "ignored", now)

        assertEquals("UTC", edited.calendarZone)
        assertEquals("Asia/Shanghai", edited.executionWindowZone)
    }

    @Test fun remindersClearExecutionWindowsAndInvalidCustomTimesAreRejected() {
        val original = editedTrigger(draft().copy(
            executionWindow = PlanExecutionWindow.Custom,
            windowStart = "22:00", windowEnd = "02:00",
        ), null, "windowed", "thread", now)
        val reminder = editedTrigger(original.toPlanDraft().copy(reminder = true), original, "ignored", "ignored", now)
        assertTrue(reminder.executionWindows.isEmpty())
        assertNull(reminder.executionWindowZone)

        assertInvalid(draft().copy(executionWindow = PlanExecutionWindow.Custom, windowStart = "22:00", windowEnd = "22:00"), PlanValidation.InvalidExecutionWindow)
        assertInvalid(draft().copy(executionWindow = PlanExecutionWindow.Custom, windowStart = "24:00"), PlanValidation.InvalidExecutionWindow)
        assertInvalid(draft().copy(executionWindow = PlanExecutionWindow.Custom, windowEnd = "25:00"), PlanValidation.InvalidExecutionWindow)
    }

    @Test fun rejectsInvalidTimesRangesAndWeekdays() {
        assertInvalid(draft().copy(content = " "), PlanValidation.MissingContent)
        assertInvalid(draft().copy(firstAt = "2026-02-30 08:30"), PlanValidation.InvalidFirstTime)
        assertInvalid(draft().copy(firstAt = "2026-11-05 08:30"), PlanValidation.TimeNotFuture)
        assertInvalid(draft().copy(zone = "not/a zone"), PlanValidation.InvalidZone)
        assertInvalid(draft().copy(repeat = PlanRepeat.Interval, intervalMinutes = "0"), PlanValidation.InvalidInterval)
        assertInvalid(draft().copy(repeat = PlanRepeat.Daily, clock = "25:00"), PlanValidation.InvalidClock)
        assertInvalid(draft().copy(repeat = PlanRepeat.Weekly, weekdays = emptySet()), PlanValidation.InvalidWeekdays)
        assertInvalid(draft().copy(condition = "ready", cooldownMinutes = "-1"), PlanValidation.InvalidCooldown)
    }

    @Test fun conditionOptionsAreClearedWithCondition() {
        val original = TriggerDefinition(
            "plan", "thread", "goal", now + 60_000,
            conditionGoal = "ready",
            notifyWhen = ConditionNotify.EachTimeMet,
            cooldownMs = 600_000,
            lastValue = "yes",
        )
        val edited = editedTrigger(original.toPlanDraft().copy(condition = ""), original, "x", "y", now)

        assertNull(edited.conditionGoal)
        assertNull(edited.cooldownMs)
        assertNull(edited.lastValue)
    }

    @Test fun preauthorizedCallNumberIsNormalizedAndRejectsCodesOrJunk() {
        val base = draft().copy(firstAt = "2026-11-07 08:30")
        assertEquals("+12025550123", editedTrigger(base.copy(preauthorizedCallNumber = " +1 (202) 555-0123 "), null, "id", "t", now).preauthorizedCallNumber)
        assertNull(editedTrigger(base.copy(preauthorizedCallNumber = "  "), null, "id", "t", now).preauthorizedCallNumber)
        assertNull(editedTrigger(base.copy(reminder = true, preauthorizedCallNumber = "+12025550123"), null, "id", "t", now).preauthorizedCallNumber)
        assertInvalid(base.copy(preauthorizedCallNumber = "*#06#"), PlanValidation.InvalidCallNumber)
        assertInvalid(base.copy(preauthorizedCallNumber = "call mom"), PlanValidation.InvalidCallNumber)
    }

    private fun assertInvalid(input: PlanDraft, expected: PlanValidation) {
        val error = runCatching { editedTrigger(input, null, "id", "thread", now) }.exceptionOrNull()
        assertTrue("expected $expected but got $error", error is PlanValidationException)
        assertEquals(expected, (error as PlanValidationException).reason)
    }
}
