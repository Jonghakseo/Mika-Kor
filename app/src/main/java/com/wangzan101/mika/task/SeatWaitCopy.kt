// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import com.wangzan101.mika.R
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.i18n.tr

/** The line written while waiting for a phone seat: name the conversation using the phone; if the title can't be obtained, say "another task". */
internal fun seatWaitCopy(title: String?): String =
    if (title.isNullOrBlank()) tr(R.string.task_waiting_seat_other) else tr(R.string.task_waiting_seat, title)

/** Which conversation tapping this task's notice opens: while waiting for a phone seat, the conversation holding the phone; otherwise its own conversation [own]. */
internal fun TaskState.jumpTarget(own: String): String = (this as? TaskState.Held)?.reason?.ref ?: own
