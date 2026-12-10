// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

/**
 * An image Mika generated in one turn and left in the workspace. The path is a sandbox path `/workspace/out/images/…`;
 * [width]/[height] are 0 when they can't be read; [prompt] is the prompt given to the model at the time (only for the UI); [atMs] is when it was generated.
 * Only the path is recorded; the image bytes are not stored in the conversation file.
 */
@kotlinx.serialization.Serializable
data class GeneratedPhoto(
    val path: String,
    val width: Int = 0,
    val height: Int = 0,
    val prompt: String? = null,
    val atMs: Long? = null,
)
