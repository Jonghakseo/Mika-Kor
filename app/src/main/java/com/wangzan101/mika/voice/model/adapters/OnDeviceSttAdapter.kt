// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice.model.adapters

import android.content.Context
import com.wangzan101.mika.voice.FailedSession
import com.wangzan101.mika.voice.PcmRecorder
import com.wangzan101.mika.voice.ProviderSpeech
import com.wangzan101.mika.voice.SpeechEngineSpec
import com.wangzan101.mika.voice.SpeechFailure
import com.wangzan101.mika.voice.SpeechSession
import com.wangzan101.mika.voice.Wav
import com.wangzan101.mika.voice.model.ResolvedVoiceModel
import com.wangzan101.mika.voice.model.SttProtocol
import com.wangzan101.mika.voice.model.VoiceCapability
import com.wangzan101.mika.voice.model.VoiceModelError
import com.wangzan101.mika.voice.ondevice.InstalledVoicePack
import com.wangzan101.mika.voice.ondevice.OnDeviceBackends
import com.wangzan101.mika.voice.ondevice.OnDeviceCatalog
import com.wangzan101.mika.voice.ondevice.OnDeviceEngines
import com.wangzan101.mika.voice.ondevice.OnDeviceLanguage
import com.wangzan101.mika.voice.ondevice.OnDeviceSttException
import com.wangzan101.mika.voice.ondevice.OnDeviceTimeout
import com.wangzan101.mika.voice.ondevice.VoicePackCatalog
import com.wangzan101.mika.voice.ondevice.VoicePackEntry
import com.wangzan101.mika.voice.ondevice.VoicePackStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Offline recognition on this phone (installed voice packs). Like whole-utterance upload recognition: record while held, transcribe the whole utterance after release, so it can be the head of a fallback chain
 * and can also follow cloud models. Only knows the two interfaces [com.wangzan101.mika.voice.ondevice.OnDeviceSttBackend] /
 * [com.wangzan101.mika.voice.ondevice.OnDeviceSttEngine], not which inference library is behind them.
 *
 * All failures become [VoiceModelError]: a missing pack is [VoiceModelError.PackMissing], everything else is [VoiceModelError.OnDeviceFailed];
 * both switch to the next in the chain, and neither is a network error. [budgetMs] is replaceable only for tests; by default it goes by recording length ([OnDeviceTimeout.budgetMs]).
 */
class OnDeviceSttAdapter(
    private val catalog: () -> VoicePackCatalog,
    private val store: VoicePackStore,
    private val engines: OnDeviceEngines,
    private val backends: OnDeviceBackends,
    private val budgetMs: (samples: Int) -> Long = { OnDeviceTimeout.budgetMs(it) },
) : SttAdapter {
    override val protocol = SttProtocol.OnDevice

    override fun spec(model: ResolvedVoiceModel): SpeechEngineSpec {
        val packId = packId(model)
        val entry = entry(packId)
        if (backends.find(entry.backend)?.abiSupported() != true) {
            throw VoiceModelError.Unsupported(VoiceCapability.STT, protocol.name)
        }
        installed(entry)
        return SpeechEngineSpec.OnDevice(packId)
    }

    override fun start(context: Context, model: ResolvedVoiceModel, language: String?, hooks: SttHooks): SpeechSession {
        spec(model)
        // Call audio is fed in from outside; only model families that output a whole sentence at once are fast enough (see OnDeviceCatalog.CALL_FAMILIES), Whisper and the like are not used in calls
        val recorder = hooks.recorder
        if (recorder != null && entry(packId(model)).family !in OnDeviceCatalog.CALL_FAMILIES) {
            return FailedSession(SpeechFailure.Unavailable(SpeechEngineSpec.Why.OnDeviceUnsupported))
        }
        prewarm(model)
        val transcribe = utterance(context, model, languageTag(context, language))
        // The transcription limit is computed by utterance itself from recording length, without the 30 seconds of whole-utterance upload (which, when reached, would be treated as "can't connect")
        return categorizedSession { ProviderSpeech(recorder ?: PcmRecorder(), transcribe, timeoutMs = Long.MAX_VALUE) }
    }

    /** Starts loading the model in the background on press-to-talk, in parallel with recording; errors are left for transcription to report. */
    override fun prewarm(model: ResolvedVoiceModel) {
        val pack = runCatching { installed(entry(packId(model))) }.getOrNull() ?: return
        engines.prewarm(pack)
    }

    override fun utterance(context: Context, model: ResolvedVoiceModel, language: String?): UtteranceTranscribe {
        val packId = packId(model)
        return { wav ->
            // Looked up fresh every time: files downloaded later can be used right away, and a deleted pack reports "Needs download"
            val entry = entry(packId)
            val pack = installed(entry)
            try {
                val pcm = Wav.decode(wav)
                val code = OnDeviceLanguage.pick(language, entry.languages)
                // Waiting for the model to load (which has its own limit) does not count toward the recognition budget
                val engine = engines.engine(pack)
                val budget = budgetMs(pcm.size)
                // Native decoding runs separately in OnDeviceEngines, so this can return when time is up without waiting for it
                withTimeoutOrNull(budget) { engine.transcribe(pcm, code) }
                    // Recorded as an on-device failure, not a network timeout: a slow phone should not show "can't connect"
                    ?: throw VoiceModelError.OnDeviceFailed("On-device recognition took longer than $budget ms")
            } catch (e: OnDeviceSttException) {
                throw mapped(e, entry)
            } catch (e: VoiceModelError) {
                throw e
            } catch (e: CancellationException) {
                // If the caller itself was cancelled, propagate as usual; if the caller is still waiting but gets a cancellation (e.g. loading was cancelled), count it as an on-device failure this time and switch to the next
                currentCoroutineContext().ensureActive()
                throw VoiceModelError.OnDeviceFailed("On-device recognition was cancelled", e)
            } catch (e: Exception) {
                // Unexpected errors such as audio that can't be decoded or a language selection error: also an on-device failure, so it can always switch to the next (otherwise it would be treated as a protocol error and stop here)
                throw VoiceModelError.OnDeviceFailed("On-device recognition failed: ${e.message}", e)
            }
        }
    }

    /**
     * Missing files ([OnDeviceSttException.Kind.Missing]) mean "Needs download" only when the pack really is not installed at this point;
     * if the pack is still installed (model released, recognition running during a version change), it is an on-device failure this time, switch to the next, and don't send the user to download again.
     */
    private fun mapped(error: OnDeviceSttException, entry: VoicePackEntry): VoiceModelError =
        if (error.kind == OnDeviceSttException.Kind.Missing && store.installedAny(entry) != null) {
            VoiceModelError.OnDeviceFailed(error.message ?: "On-device model was released", error)
        } else {
            VoiceModelError.from(error, entry.id)
        }

    private fun packId(model: ResolvedVoiceModel): String =
        model.sttBinding(protocol).endpoint.ifBlank { model.model.id }

    private fun entry(packId: String): VoicePackEntry {
        val packs = try {
            catalog()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A manifest shipped with the APK that can't be read is a packaging problem: counts as on-device unavailable, not a network error
            throw VoiceModelError.OnDeviceFailed("Voice pack catalog is unavailable", e)
        }
        return packs.entry(packId) ?: throw VoiceModelError.PackMissing(packId)
    }

    private fun installed(entry: VoicePackEntry): InstalledVoicePack =
        store.installedAny(entry) ?: throw VoiceModelError.PackMissing(entry.id)
}
