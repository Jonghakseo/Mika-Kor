// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice

/**
 * Generation tokens for playback requests: each new playback request (begin) invalidates all earlier generations, and so does an explicit stop (invalidate).
 * The file-write completion callback and MediaPlayer callbacks (prepared/completion/error/focus) of an old request are checked with [owns] first,
 * and dropped if they don't match, so when switching pages or switching quickly an old request never leaks into a new one.
 * Read and written on the main thread only.
 */
internal class PlaybackTickets {
    private var generation = 0L

    /** New playback request: invalidates all earlier generations and returns this one's generation. */
    fun begin(): Long = ++generation

    /** Explicit stop: callbacks already sent and still on their way (e.g. prepare completed) are all invalidated. */
    fun invalidate() {
        generation++
    }

    /** Whether [ticket] is the current generation: only then may it change the player state. */
    fun owns(ticket: Long): Boolean = ticket == generation
}
