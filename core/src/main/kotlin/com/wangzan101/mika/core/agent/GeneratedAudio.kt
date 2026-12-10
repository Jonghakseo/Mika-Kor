// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

/**
 * A piece of audio Mika generated in one turn and left in the workspace. The path is a sandbox path `/workspace/out/audio/…`;
 * [durationMs] is null when it can't be read; [text] is the script synthesized at the time (only for the UI); [atMs] is when it was generated.
 * Only the path is recorded; the audio bytes are not stored in the conversation file.
 */
@kotlinx.serialization.Serializable
data class GeneratedAudio(
    val path: String,
    val durationMs: Long? = null,
    val text: String? = null,
    val atMs: Long? = null,
)
