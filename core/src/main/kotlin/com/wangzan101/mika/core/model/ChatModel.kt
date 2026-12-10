// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.model

interface ChatModel {
    val capabilities: Capabilities

    /** Model name, used only for records. */
    val name: String get() = ""

    /** Throws [ModelError] on failure. */
    suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply
}

/** A model that supports text in chunks; implementations that don't keep using [ChatModel.complete]. */
interface StreamingChatModel : ChatModel {
    /** [onText] receives the full visible text generated so far for this request; it doesn't include the model's private thinking or tool arguments. */
    suspend fun completeStreaming(
        system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit,
    ): ModelReply
}
