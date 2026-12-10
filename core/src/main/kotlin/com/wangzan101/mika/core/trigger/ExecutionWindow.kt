// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.trigger

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * Local time window in which model tasks may run, minutes from 0 to 1440; when [endMinute] is less than [startMinute] it crosses midnight.
 * [days] are the days the window starts on, 1 to 7 for Monday to Sunday, empty means every day. 00:00–24:00 can express the whole day.
 */
@Serializable
data class ExecutionWindow(
    val startMinute: Int,
    val endMinute: Int,
    val days: List<Int> = emptyList(),
)

fun isValidExecutionWindow(window: ExecutionWindow): Boolean =
    window.startMinute in 0..1439 && window.endMinute in 0..1440 &&
        window.startMinute != window.endMinute && window.days.all { it in 1..7 } &&
        window.days == window.days.distinct().sorted()

private val WEEKDAYS = (1..5).toList()
private val WEEKEND = listOf(6, 7)

// 한국향 포크: 원본에는 예약을 한 모델 서비스의 할인 시간대에만 돌리는 선택이 있었고, 그 선택은 아래의 창(UTC 기준 평일 세 구간과
// 주말 종일)으로 저장됐다. 그 선택을 뺐다. 창의 꼴은 그렇게 저장된 예약을 알아보는 데에만 쓴다([isRetiredOffPeakWindow])
private val RETIRED_OFF_PEAK_WINDOWS = listOf(
    ExecutionWindow(0, 60, WEEKDAYS),
    ExecutionWindow(4 * 60, 6 * 60, WEEKDAYS),
    ExecutionWindow(10 * 60, 24 * 60, WEEKDAYS),
    ExecutionWindow(0, 24 * 60, WEEKEND),
)
private const val RETIRED_OFF_PEAK_ZONE = "UTC"

/**
 * [zone]과 [windows]가 원본의 「할인 시간대」 선택으로 저장된 것인가. 이 포크에는 그 선택이 없고 편집 화면이 이 창들을 보여 줄 수도
 * 없으므로, 저장 파일을 읽는 쪽과 편집 초안을 만드는 쪽이 이런 예약을 시간대 제한이 없는 예약으로 다룬다.
 */
fun isRetiredOffPeakWindow(zone: String?, windows: List<ExecutionWindow>): Boolean =
    zone == RETIRED_OFF_PEAK_ZONE && windows == RETIRED_OFF_PEAK_WINDOWS

private fun localMinuteAt(date: LocalDate, minute: Int, zone: ZoneId): Long = when (minute) {
    0 -> date.atStartOfDay(zone).toInstant().toEpochMilli()
    24 * 60 -> date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    else -> date.atTime(LocalTime.of(minute / 60, minute % 60)).atZone(zone).toInstant().toEpochMilli()
}

/** Returns [atMs] unchanged when it is already inside a window, otherwise the next window opening; a window crossing midnight whose start day is the previous day also counts. */
fun nextExecutionWindowAt(windows: List<ExecutionWindow>, zone: String, atMs: Long): Long {
    require(windows.isNotEmpty() && windows.all(::isValidExecutionWindow))
    val zoneId = ZoneId.of(zone)
    val firstDate = Instant.ofEpochMilli(atMs).atZone(zoneId).toLocalDate().minusDays(1)
    var best: Long? = null
    repeat(11) { offset ->
        val openingDate = firstDate.plusDays(offset.toLong())
        for (window in windows) {
            if (window.days.isNotEmpty() && openingDate.dayOfWeek.value !in window.days) continue
            val opens = localMinuteAt(openingDate, window.startMinute, zoneId)
            val endDate = if (window.endMinute > window.startMinute) openingDate else openingDate.plusDays(1)
            val closes = localMinuteAt(endDate, window.endMinute, zoneId)
            if (opens >= closes) continue
            val candidate = when {
                atMs < opens -> opens
                atMs < closes -> atMs
                else -> null
            }
            if (candidate != null && (best == null || candidate < best!!)) best = candidate
        }
    }
    return checkNotNull(best) { "execution window has no future opening" }
}

fun isWithinExecutionWindow(windows: List<ExecutionWindow>, zone: String, atMs: Long): Boolean =
    windows.isNotEmpty() && nextExecutionWindowAt(windows, zone, atMs) == atMs

/** Custom HH:mm window shared by the UI and schedule_task; the end may be 24:00, and identical start and end are rejected. */
fun customExecutionWindow(start: String, end: String): ExecutionWindow {
    fun minute(raw: String, allowEndOfDay: Boolean): Int {
        val text = raw.trim()
        if (allowEndOfDay && text == "24:00") return 24 * 60
        val clock = normalizedCalendarTimes(listOf(text)).single()
        return LocalTime.parse(clock).let { it.hour * 60 + it.minute }
    }
    val startMinute = minute(start, allowEndOfDay = false)
    val endMinute = minute(end, allowEndOfDay = true)
    require(startMinute != endMinute) { "execution window must have a positive duration" }
    return ExecutionWindow(startMinute, endMinute)
}

fun formatExecutionWindowMinute(minute: Int): String =
    if (minute == 24 * 60) "24:00" else "%02d:%02d".format(java.util.Locale.ROOT, minute / 60, minute % 60)
