// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import com.wangzan101.mika.core.run.RunOrigin

/**
 * Task origin -> which capabilities it gets, defined only here. [RunToolStage] consults this table when installing tools,
 * then adds this run's conditions that don't depend on origin (condition check, read-only, whether someone is present, feature switches, the user's own words).
 *
 * | Origin  | Always ask payments | Subagent | Self port | Device import | SMS login | Create schedule | Manage schedule | Notification text | Push to owner channel |
 * |---------|---------|-------|---------|---------|---------|-------|-------|---------|-----------|
 * | Ui      |         | ✓     | ✓       | ✓       | ✓       | ✓     | ✓     | ✓       | ✓         |
 * | Channel |         |       |         |         |         | ✓     | ✓     |         |           |
 * | Trigger |         |       |         |         |         |       |       |         |           |
 * | Mcp     | ✓       | ✓     |         |         |         |       |       |         |           |
 * | Child   |         |       |         |         |         |       |       |         |           |
 */
data class OriginCapabilities(
    /** Payments are always asked first, whether or not "Autonomous mode" is on. */
    val alwaysAskPayments: Boolean = false,
    /** spawn_agent subagents. */
    val childAgents: Boolean = false,
    /** View/operate Mika's own UI. */
    val selfPort: Boolean = false,
    /** Import device files and files in authorized folders into the workspace (gallery imports don't depend on origin). */
    val deviceImports: Boolean = false,
    /** Read verification code SMS to complete sign-in. */
    val smsLogin: Boolean = false,
    /** Create scheduled plans; for a channel origin the channel is recorded and the result is sent back when due. */
    val schedule: Boolean = false,
    /** List, pause and delete scheduled plans. */
    val scheduleAdmin: Boolean = false,
    /** Notification text and digests collected by Proactive. */
    val notices: Boolean = false,
    /** channel_send_owner: push results to the owner's messaging channel. */
    val channelOwner: Boolean = false,
) {
    companion object {
        fun of(origin: RunOrigin): OriginCapabilities = when (origin) {
            RunOrigin.Ui -> OriginCapabilities(childAgents = true, selfPort = true, deviceImports = true,
                smsLogin = true, schedule = true, scheduleAdmin = true, notices = true, channelOwner = true)
            RunOrigin.Channel -> OriginCapabilities(schedule = true, scheduleAdmin = true)
            RunOrigin.Mcp -> OriginCapabilities(alwaysAskPayments = true, childAgents = true)
            RunOrigin.Trigger, RunOrigin.Child -> OriginCapabilities()
        }
    }
}
