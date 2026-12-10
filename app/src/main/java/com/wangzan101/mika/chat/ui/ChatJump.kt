// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat.ui

/** A locatable message position in the chat screen. Turns start at 0; steerIndex is the number of the steer within this turn. */
sealed interface ChatTarget {
    /** User bubble; steerIndex null means the first user message of this turn. */
    data class Message(val turnIndex: Int, val steerIndex: Int?) : ChatTarget

    /** An answer completed or interrupted after a steer. */
    data class Reply(val turnIndex: Int, val steerIndex: Int, val interrupted: Boolean) : ChatTarget

    /** The file card of this turn. */
    data class Files(val turnIndex: Int) : ChatTarget

    /** The result card of this turn. */
    data class Status(val turnIndex: Int) : ChatTarget

    /** The line at the start of a voice call (jumped to from "Call history" on the call page). */
    data class Call(val callId: String) : ChatTarget
}

/** A one-shot jump request. serial makes two consecutive jumps to the same place count as new requests. */
data class ChatJump(val conversationId: String, val target: ChatTarget, val serial: Long)
