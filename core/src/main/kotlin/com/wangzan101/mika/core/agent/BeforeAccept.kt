// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

/**
 * The moment (seam) before a reply without calls is accepted as the final answer: the outside can still add something here, for example a message the user sent while the task was running.
 * [Accept] accepts as usual (then checks); [Continue] does not accept, hands [note] to the model as a reminder, and the task continues.
 */
sealed interface BeforeAccept {
    data object Accept : BeforeAccept
    data class Continue(val note: String) : BeforeAccept
}
