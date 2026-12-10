// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.memory

import kotlinx.serialization.Serializable

@Suppress("EnumEntryName")
enum class MemoryKind { fact, preference, procedure }

/** Only how-tos can be pending (awaiting the user's approval). */
@Suppress("EnumEntryName")
enum class MemoryStatus { active, pending }

/**
 * [type]: `user_said` (with the user's own words in [quote]), `manual` (written by the user in settings), or `inferred`: the user asked Mika to remember, but the content was
 * summed up by Mika itself (it contains specific values the user never said); here [quote] is the sentence in which the user made the request, not the source of the content. This kind only exists
 * when the user has turned on "Let Mika write its own conclusions to memory" (see [MemoryStore.inferenceAllowed]); when handed to tasks and the UI it is always marked as not said by the user.
 */
@Serializable
data class MemorySource(
    val type: String,
    val quote: String? = null,
    val conversationId: String? = null,
    val atMs: Long,
    val channel: String? = null,
)

/** [replaces]: the old content replaced by this update; only one version is kept (UI "Was: ..."). */
@Serializable
data class MemoryItem(
    val id: String,
    val kind: MemoryKind,
    val content: String,
    val keywords: List<String>,
    val source: MemorySource,
    val status: MemoryStatus,
    val pinned: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long,
    val lastUsedAt: Long? = null,
    val useCount: Int = 0,
    val replaces: String? = null,
)
