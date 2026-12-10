// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice.ondevice

import java.io.File

/** An on-device inference backend, such as sherpa-onnx. Found by a pack's [VoicePackEntry.backend] in the manifest. */
interface OnDeviceSttBackend {
    /** Matches the manifest's `backend` field, e.g. `sherpa-onnx`. */
    val id: String

    /** Whether this backend recognizes this kind of model ([VoicePackEntry.family]). */
    fun supports(family: String): Boolean

    /** Whether this device can run it (CPU architecture). */
    fun abiSupported(): Boolean

    /** Loads an installed, verified pack; throws [OnDeviceSttException] on failure. May be slow, call on a background thread. */
    fun load(pack: InstalledVoicePack, options: EngineOptions): OnDeviceSttEngine
}

/** A loaded model, resident in memory until [close]. */
interface OnDeviceSttEngine : AutoCloseable {
    /** 16 kHz mono PCM in, text out. [language] is the ISO 639 language part, null means auto-detect. */
    suspend fun transcribe(pcm: ShortArray, language: String?): String
}

data class EngineOptions(val threads: Int) {
    companion object {
        /** Thread count is the smaller of the CPU core count and 4. */
        fun default() = EngineOptions(minOf(Runtime.getRuntime().availableProcessors(), 4))
    }
}

/** A pack in the manifest plus its install location; file paths are looked up by role, not by file name. */
data class InstalledVoicePack(val entry: VoicePackEntry, val dir: File) {
    /** The file for [role]; throws [OnDeviceSttException.Kind.Missing] when this pack in the manifest has no such role. */
    fun file(role: String): File {
        val f = entry.files.firstOrNull { it.role == role }
            ?: throw OnDeviceSttException(OnDeviceSttException.Kind.Missing, "voice pack ${entry.id} has no '$role' file")
        return File(dir, f.name)
    }
}

/** On-device recognition failure, classified by [kind], converted to `VoiceModelError` when wired into the voice catalog. */
class OnDeviceSttException(val kind: Kind, message: String, cause: Throwable? = null) : Exception(message, cause) {
    /**
     * [Corrupt] is only for load failures (files unreadable, model can't be built); the UI asks the user to download again;
     * [Failed] means the model is loaded but this decode hit something unexpected; downloading again won't help, the user is only asked to retry.
     */
    enum class Kind { Missing, Corrupt, OutOfMemory, Timeout, Unsupported, Failed }
}

/** Backend registry: the list is passed in at construction, tests swap in fakes. */
class OnDeviceBackends(private val backends: List<OnDeviceSttBackend> = listOf(SherpaOnnxBackend())) {
    fun find(id: String): OnDeviceSttBackend? = backends.firstOrNull { it.id == id }

    /** The backend exists and recognizes this kind of model; used when parsing the manifest to filter out packs the current version can't run. */
    fun supports(backend: String, family: String): Boolean = find(backend)?.supports(family) == true
}
