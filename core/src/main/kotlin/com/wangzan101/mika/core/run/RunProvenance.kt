// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.run

/** Who starts this run; completely separate from the Invoker of a single action. */
enum class RunOrigin { Ui, Channel, Trigger, Mcp, Child }

/** Whether the user can handle questions or confirmations in time during this run. */
enum class Attendance { Present, Reachable, Unattended }

data class RunProvenance(
    val origin: RunOrigin = RunOrigin.Ui,
    val attendance: Attendance = Attendance.Present,
)
