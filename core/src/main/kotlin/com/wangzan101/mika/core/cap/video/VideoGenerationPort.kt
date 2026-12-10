// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.video

import com.wangzan101.mika.core.model.VideoCapabilities
import com.wangzan101.mika.core.model.VideoJobStage

/** A generated video: workspace path, size/duration, cover (JPEG, may be empty). */
class VideoTake(
    val path: String,
    val durationMs: Long?,
    val width: Int,
    val height: Int,
    val poster: ByteArray? = null,
)

/** One generation request; firstFramePath is a workspace path, read into bytes on the App side and handed to the model. */
class VideoGenerationRequest(
    val prompt: String,
    val durationSec: Int,
    val aspect: String,
    val resolution: String,
    val firstFramePath: String? = null,
)

/**
 * App-side implementation of generation: calls VideoModel, downloads into the workspace, extracts a frame as the cover; the port reports progress to the task card itself.
 * The port doesn't know providers: which one and what protocol is decided by [com.wangzan101.mika.core.model.VideoBackend].
 */
interface VideoGenerationPort {
    val modelName: String
    val capabilities: VideoCapabilities

    /**
     * Submits, waits until downloadable, saves into the workspace. Throws ModelError/VideoModelError/VideoError on failure.
     * Each step forward of the job is also reported to [onStage]: from [VideoJobStage.Submitted] the tool knows the provider has accepted it (billing has started), and later failures don't refund the allowance.
     */
    suspend fun generate(request: VideoGenerationRequest, onStage: suspend (VideoJobStage) -> Unit = {}): VideoTake
}
