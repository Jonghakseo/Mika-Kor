// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.i18n

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalTime
import java.time.ZoneOffset
import java.util.Locale

class ClockFormatTest {
    private fun plain(s: String) = s.replace(' ', ' ').replace(' ', ' ')

    @After fun reset() {
        ClockFormat.uses24Hour = { true }
        UiText.source = null
    }

    @Test
    fun secondsFollowTheHourCycle() {
        val t = LocalTime.of(21, 30, 5)
        assertEquals("21:30:05", ClockFormat.formatTime(t, use24Hour = true, Locale.US, withSeconds = true))
        assertEquals("9:30:05 PM", plain(ClockFormat.formatTime(t, use24Hour = false, Locale.US, withSeconds = true)))
    }

    /** Clock times in the UI follow the system hour cycle and the UI language, no longer hard-coded to 24-hour. */
    @Test
    fun clockUsesSystemHourCycleAndUiLanguage() {
        val at = 21L * 3_600_000 + 30 * 60_000 // 1970-01-01 21:30 UTC
        UiText.source = ResFileTexts.english
        ClockFormat.uses24Hour = { false }
        assertEquals("9:30 PM", plain(ClockFormat.clock(at, ZoneOffset.UTC)))
        assertEquals("1970-01-01 9:30 PM", plain(ClockFormat.dateTime(at, ZoneOffset.UTC)))
        UiText.source = ResFileTexts.chinese
        assertEquals("下午9:30", ClockFormat.clock(at, ZoneOffset.UTC))
        ClockFormat.uses24Hour = { true }
        assertEquals("21:30", ClockFormat.clock(at, ZoneOffset.UTC))
    }
}
