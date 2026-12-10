// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.audio

import com.wangzan101.mika.core.model.SavedAudio
import com.wangzan101.mika.core.model.StoredAudio
import com.wangzan101.mika.core.model.TtsCapabilities
import com.wangzan101.mika.core.model.TtsRequest
import com.wangzan101.mika.core.model.TtsResponse

/**
 * App-side implementation of the audio capability: call TTS, write synthesis results into the workspace, save workspace audio into the music library.
 * Path normalization, symlink checks and file handle verification are all done on the App side; the core only accepts `/workspace/...`.
 */
interface AudioPort {
    val modelName: String
    val capabilities: TtsCapabilities

    /** Synthesize a passage; on failure throws [com.wangzan101.mika.core.model.ModelError] or [com.wangzan101.mika.core.model.TtsError]. */
    suspend fun synthesize(request: TtsRequest): TtsResponse

    /** Write the synthesis result into the workspace `/workspace/out/audio/` and return the final path; the write goes through the workspace gate. */
    suspend fun store(response: TtsResponse, nameHint: String?, text: String): StoredAudio

    /** Save audio from the workspace into `Music/Mika` (MediaStore.Audio). */
    suspend fun saveToMusic(path: String, name: String?): SavedAudio

    /** Synthesize a passage and play it on this phone (not written to the workspace, not sent); on failure throws the same errors. */
    suspend fun speak(request: TtsRequest)
}
