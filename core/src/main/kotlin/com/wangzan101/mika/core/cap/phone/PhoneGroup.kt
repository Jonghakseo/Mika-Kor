// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.phone

import com.wangzan101.mika.core.screen.uistate.ScreenFamily
import com.wangzan101.mika.core.screen.uistate.tools.ScreenTool
import com.wangzan101.mika.core.tool.AgentTool

/** The id of the phone capability, also the prefix of the names of the phone set of tools. */
const val PHONE = "phone"

/** snapshotIds of phone screen reads start with this (both the port's random IDs and stable IDs), so the ID alone tells it is the phone's. */
const val PHONE_SNAPSHOT_PREFIX = "p"

/** The phone set of screen tools: learned routes only record how things are done on the phone. */
internal val PHONE_FAMILY = ScreenFamily(PHONE, snapshotPrefix = PHONE_SNAPSHOT_PREFIX, routable = true, sandboxCallable = true, ownPrompts = setOf("observe", "back", "scroll", "type_text", "clear_text"))

/** Tools specific to the phone. */
internal interface PhoneTool : AgentTool {
    override val capability: String get() = PHONE
    override val sandboxCallable: Boolean get() = true
}

/**
 * The phone group: the set of screen tools (read the screen, view image, tap, swipe, input, key press, diagnose the screen), plus listing and opening Apps and links,
 * marking whether an App is kept or closed when the task ends, setting alarms, timers and calendar events through the system's standard interfaces, and turning wheels. In the order sent to the model.
 */
internal object PhoneGroup {
    val tools: List<AgentTool> = ScreenTool.of(PHONE_FAMILY) + listOf(
        PhoneQuery, PhoneFind, PhoneExtract, PhoneCollect, PhoneWait, PhoneEventTool,
        PhoneDialog, PhoneGesture, PhoneSmsLogin, SetWheel, PhoneRun, DoEach, PhoneCommand, ListApps, LaunchApp, TakeUserApp, PresentToUser, AppAfterTask, ShareText, ShareAudio, ShareImage, ShareVideo, OpenLink,
        SetAlarm, SetTimer, ShowAlarms, AddCalendarEvent, BulkAddCalendarEvents,
    )
}
