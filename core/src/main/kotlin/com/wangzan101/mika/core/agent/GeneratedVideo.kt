// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

/**
 * A video Mika generated in one turn and left in the workspace. The path is a sandbox path `/workspace/out/video/…`;
 * [durationMs]/[width]/[height] are read from the finished file, null / 0 when they can't be read; [prompt] is the description at the time (only for the UI);
 * [atMs] is when it was generated. Only the path is recorded; the video bytes are not stored in the conversation file.
 */
@kotlinx.serialization.Serializable
data class GeneratedVideo(
    val path: String,
    val durationMs: Long? = null,
    val width: Int = 0,
    val height: Int = 0,
    val prompt: String? = null,
    val atMs: Long? = null,
)