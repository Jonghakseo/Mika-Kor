// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat

import com.wangzan101.mika.settings.ModelChoice

/**
 * A conversation's own run settings, stored in `<id>.settings.json` in the conversation directory.
 * A null [main] means follow the global main model; [effort] is the main model's thinking effort level, null follows the global setting. Conversation settings only affect the next task.
 */
data class ConversationSettings(
    val main: ModelChoice? = null,
    val effort: String? = null,
)
