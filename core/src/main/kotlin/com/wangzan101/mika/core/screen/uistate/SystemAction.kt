// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.uistate

/**
 * System actions done through standard Android interfaces (intents): set an alarm or timer, open the alarm list, open a prefilled new calendar event.
 * Handled by the clock or calendar app installed on the phone; when no app handles it, the port reports [SystemActionResult.NOT_SUPPORTED] and the model goes back to operating the UI.
 */
sealed interface SystemAction {
    /** [days] the days of the week to repeat on, as java.util.Calendar writes them (1 = Sunday ... 7 = Saturday); empty = ring only once. */
    data class SetAlarm(val hour: Int, val minute: Int, val label: String? = null, val days: List<Int> = emptyList(), val vibrate: Boolean? = null) : SystemAction
    data class SetTimer(val seconds: Int, val label: String? = null) : SystemAction
    data object ShowAlarms : SystemAction
    /** Start and end are millisecond timestamps; with [allDay] only the date counts. */
    data class AddCalendarEvent(
        val title: String, val beginMs: Long, val endMs: Long? = null, val allDay: Boolean = false,
        val location: String? = null, val description: String? = null,
    ) : SystemAction

    /** Leaves no UI after handing it to the app (alarm, timer); the others open that app's page on Mika's screen. */
    val silent: Boolean get() = this is SetAlarm || this is SetTimer
}

/**
 * Result of a system action. When [result] fails, the reason is [NOT_SUPPORTED] (no app handles this action), app_in_use_by_user, launch_failed and so on;
 * [handledBy] is the package name of the app that took it over; [nextAlarmBefore] / [nextAlarmAfter] are the next alarm the system reported before and after the action (millisecond timestamp, null if none),
 * and could not be read when [alarmReadable] is false; [showing]: after the action, a page of [handledBy] is open on Mika's screen (it should have been set quietly, but the app opened a UI).
 */
data class SystemActionResult(
    val result: ActionResult,
    val handledBy: String? = null,
    val nextAlarmBefore: Long? = null,
    val nextAlarmAfter: Long? = null,
    val alarmReadable: Boolean = false,
    val showing: Boolean = false,
    /** After a batch of events is written directly, the event URIs the calendar provider returns one by one. */
    val eventUris: List<String> = emptyList(),
) {
    companion object {
        const val NOT_SUPPORTED = "not_supported"
    }
}
