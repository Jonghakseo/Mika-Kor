// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.video

/** Metadata of a workspace video. 0/null when it can't be read. */
class VideoInfo(
    val path: String,
    val durationMs: Long?,
    val width: Int,
    val height: Int,
    val mime: String,
    val bytes: Long,
    val hasAudio: Boolean,
)

/** One frame taken from a video; the JPEG is already scaled to a size the model can view. */
class VideoFrame(val atMs: Long, val jpeg: ByteArray)

/** A video saved to the Movies library. */
class SavedVideo(val savedAs: String, val uri: String, val bytes: Long)

/**
 * App-side implementation of the video capability: reads metadata of workspace videos, extracts frames for the model to view, saves videos to the Movies library.
 * Path normalization, symlink checks and media decoding are all done on the App side; the core only accepts `/workspace/...`.
 */
interface VideoPort {
    suspend fun info(path: String): VideoInfo

    /** Takes [count] frames evenly (1-12); frames that can't be taken are skipped. */
    suspend fun frames(path: String, count: Int): List<VideoFrame>

    suspend fun saveToMovies(path: String, name: String?): SavedVideo
}

/** Video's own errors: can't read / can't decode / too large. */
sealed class VideoError(message: String) : Exception(message) {
    class Unsupported(message: String) : VideoError(message)
    class TooLarge(val bytes: Long) : VideoError("video is too large")
    class BadVideo(message: String) : VideoError(message)
}
