// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.model

/** Video generation model: submit an asynchronous job, poll until there is a result, and return a downloadable video. */
interface VideoModel {
    val name: String
    val capabilities: VideoCapabilities

    /**
     * Submit and wait until downloadable; [onProgress] is called each time the job moves forward (the app side turns it into a short sentence in the user's language shown on the task card).
     * Throws [ModelError] (provider HTTP) or [VideoModelError] on failure. When cancelled while waiting, try to also cancel the provider job if it hasn't started yet.
     */
    suspend fun generate(request: VideoRequest, onProgress: suspend (VideoJobStage) -> Unit = {}): VideoOutput
}

/** Which stage the asynchronous video job has reached. */
enum class VideoJobStage { Submitted, Queued, Running }

/**
 * What a video model can do. Declared model by model by each provider's [VideoBackend.capabilities] according to the provider docs; the tool and the settings page only look at this, not at the provider.
 * [firstFrameKeepsAspect]: with a first frame, the output keeps the first frame's aspect ratio and the requested aspect ratio has no effect (the adapter doesn't send it).
 * [supportsAudio]: can generate sound in sync with the picture (the adapter asks for sound based on this); false for uncertain models, leaving it to the provider default.
 */
data class VideoCapabilities(
    val durations: IntRange = 4..15,
    val aspects: Set<String> = setOf("16:9", "9:16", "1:1"),
    val resolutions: Set<String> = setOf("480p", "720p"),
    val supportsFirstFrame: Boolean = true,
    val firstFrameKeepsAspect: Boolean = false,
    val supportsAudio: Boolean = false,
)

/** One generation request; reference images are read into bytes from the workspace by the app side, the core only sends them. */
data class VideoRequest(
    val prompt: String,
    val durationSec: Int,
    val aspect: String,
    val resolution: String,
    val firstFrame: ByteArray? = null,
    val firstFrameMime: String? = null,
)

/** The generation result: either inline bytes or a download address that expires (the caller must download it immediately). */
class VideoOutput(
    val bytes: ByteArray? = null,
    val url: String? = null,
    val mime: String = "video/mp4",
    val jobId: String? = null,
    val durationMs: Long? = null,
)

/**
 * The video model's own errors; HTTP/provider errors still use [ModelError].
 * [Failed] means the provider explicitly reported the job failed or cancelled (no output); [Timeout] means waiting locally took too long or the provider reported the job expired;
 * [Unconfirmed] means the connection dropped after the submit request was sent, so it is unknown whether the provider created the job (it may still be billing): the caller must not treat it as not submitted and retry.
 */
sealed class VideoModelError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class Unsupported(message: String) : VideoModelError(message)
    class BadResponse(message: String) : VideoModelError(message)
    class Timeout(message: String) : VideoModelError(message)
    class Failed(message: String) : VideoModelError(message)
    class Unconfirmed(cause: Throwable) : VideoModelError("could not confirm whether the video job was created", cause)
}
