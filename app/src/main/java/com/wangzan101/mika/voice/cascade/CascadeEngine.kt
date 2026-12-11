// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice.cascade

import android.content.Context
import android.util.Log
import com.wangzan101.mika.core.agent.Turn
import com.wangzan101.mika.core.frontdesk.DeskBackground
import com.wangzan101.mika.core.frontdesk.LlmBrain
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.StreamingTtsModel
import com.wangzan101.mika.core.model.ToolSpec
import com.wangzan101.mika.core.model.TtsAudioPart
import com.wangzan101.mika.core.model.TtsCapabilities
import com.wangzan101.mika.core.model.TtsRequest
import com.wangzan101.mika.core.model.usage.ConversationMeter
import com.wangzan101.mika.frontdesk.deskModel
import com.wangzan101.mika.frontdesk.phoneEffortCap
import com.wangzan101.mika.settings.VoiceSettings
import com.wangzan101.mika.voice.Pcm16
import com.wangzan101.mika.voice.model.CallEngine
import com.wangzan101.mika.voice.model.SttSelection
import com.wangzan101.mika.voice.model.SttSelectionController
import com.wangzan101.mika.voice.model.VoiceErrorCategory
import com.wangzan101.mika.voice.model.VoiceModelEnvironment
import com.wangzan101.mika.voice.model.VoiceModelError
import com.wangzan101.mika.voice.model.VoiceModelRef
import com.wangzan101.mika.voice.model.VoiceSelections
import com.wangzan101.mika.voice.model.adapters.SttHooks
import com.wangzan101.mika.voice.ondevice.OnDeviceCatalog
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** Which call is asking: the in-app voice call or an AI phone call (which may have its own models). */
enum class CallUse { InApp, Phone }

/** Why a standard call cannot start; each one has a settings page that fixes it. */
enum class StandardBlocker { NoListenModel, ListenNotConfigured, NoSpeakModel, SpeakNotConfigured, NoThinkModel }

/**
 * Builds standard (listen → think → speak) calls from the voice selections. Device speech recognition cannot hear
 * a call's audio, so listening always uses a service model.
 */
class CascadeEngine(private val context: Context, private val environment: VoiceModelEnvironment = VoiceModelEnvironment.get(context)) {
    private val selections: VoiceSelections get() = environment.catalog.state.value.selections

    fun engine(use: CallUse): CallEngine = when (use) {
        CallUse.InApp -> selections.resolvedEngine
        CallUse.Phone -> selections.resolvedCallEngine
    }

    /**
     * Which model listens during a call. The phone's built-in recognition cannot hear call audio; of the voice packs only those that output a whole sentence at once are used ([OnDeviceCatalog.callCapable]);
     * token-by-token models like Whisper are too slow (about 4 seconds for 5 seconds of speech); when only those exist the result is [StandardBlocker.NoListenModel].
     */
    fun listenRef(use: CallUse): VoiceModelRef? {
        val shared = (selections.stt as? SttSelection.Model)?.ref
            ?.takeIf { it != SttSelectionController.SYSTEM_STT_REF && listenableInCall(it) }
        return when (use) {
            CallUse.InApp -> shared
            CallUse.Phone -> when (val own = selections.callStt) {
                null -> shared
                // AI calls picked its own voice pack that cannot be used in calls: say plainly that none is available, do not silently switch to the voice input one
                else -> own.takeIf(::listenableInCall)
            }
        }
    }

    private fun listenableInCall(ref: VoiceModelRef) = !OnDeviceCatalog.isOnDevice(ref) || OnDeviceCatalog.callCapable(ref)

    /**
     * Fallback chain for listening in calls: follows the voice input chain, voice packs that cannot be used in calls stay out. When the chain head is a voice pack, the cloud models picked for voice input follow it;
     * if local loading fails, a sentence times out (see [SttSelectionController.CALL_ON_DEVICE_BUDGET_MS]) or the pack was deleted, that sentence goes to the cloud and the call keeps going.
     */
    private fun listenBackups(listen: VoiceModelRef): List<VoiceModelRef> {
        val chain = environment.stt.backupsFor(listen).filter(::listenableInCall)
        if (!OnDeviceCatalog.isOnDevice(listen)) return chain
        val cloud = (selections.stt as? SttSelection.Model)?.ref
            ?.takeIf { it != listen && it != SttSelectionController.SYSTEM_STT_REF && !OnDeviceCatalog.isOnDevice(it) && configured(it) }
        return (chain + listOfNotNull(cloud)).distinct()
    }

    fun speakRef(use: CallUse): VoiceModelRef? = when (use) {
        CallUse.InApp -> selections.tts
        CallUse.Phone -> selections.callTts ?: selections.tts
    }

    /** The phone's own voice when calls have their own speak model, else the voice chosen for reading aloud. */
    private fun voice(use: CallUse): String? =
        selections.callTtsVoice.takeIf { use == CallUse.Phone && selections.callTts != null && it.isNotBlank() }
            ?: VoiceSettings.get(context).state.value.voice.takeIf { it.isNotBlank() && !(use == CallUse.Phone && selections.callTts != null) }

    /** Uses the same thinking model as the front desk (see [deskModel]). */
    private fun thinkModel(): ChatModel? = deskModel(context)

    /** The first thing missing, or null when a standard call can start. Reads no secrets. */
    fun blocker(use: CallUse): StandardBlocker? {
        val listen = listenRef(use) ?: return StandardBlocker.NoListenModel
        if (!configured(listen)) return StandardBlocker.ListenNotConfigured
        val speak = speakRef(use) ?: return StandardBlocker.NoSpeakModel
        if (!configured(speak)) return StandardBlocker.SpeakNotConfigured
        if (thinkModel() == null) return StandardBlocker.NoThinkModel
        return null
    }

    private fun configured(ref: VoiceModelRef): Boolean = runCatching {
        val snapshot = environment.catalog.state.value
        val service = snapshot.services.firstOrNull { it.id == ref.serviceId } ?: return false
        snapshot.models.any { it.serviceId == ref.serviceId && it.id == ref.modelId } &&
            environment.accountResolver.credentialsConfigured(service)
    }.getOrDefault(false)

    /**
     * Opens a standard call. [instructions] are the call's own rules (phone policy, or the in-app voice rules);
     * [tools] are offered to the thinking model and surface as function calls. Throws [VoiceModelError] when
     * something is missing. [prior] seeds the thinking model's history with the conversation so far (only when the
     * brain has none yet); [background] is fetched before every model call (the front desk's task board and memory).
     */
    fun open(
        use: CallUse,
        instructions: String,
        tools: List<ToolSpec>,
        language: String?,
        prior: List<Turn> = emptyList(),
        background: DeskBackground? = null,
        meter: ConversationMeter? = null,
        /** Line picking of outgoing persona calls (see [TurnPlanner]); closed by the caller. */
        planner: TurnPlanner? = null,
        /** A model reply that starts with one of these marks is not spoken (the persona focus rule). */
        ignoreMarks: List<String> = emptyList(),
    ): CascadeVoiceSession {
        blocker(use)?.let { throw VoiceModelError.IncompleteConfig("Standard call is not ready: $it") }
        val listen = listenRef(use)!!
        val speakRef = speakRef(use)!!
        // In AI calls the other party is waiting on the line: thinking level capped at low (keeps the model picked under "Call mode › Think", see phoneEffortCap)
        val think = (if (use == CallUse.Phone) deskModel(context, effortCap = phoneEffortCap) else thinkModel())
            ?: throw VoiceModelError.IncompleteConfig("No chat model")
        // When the pick is the read-aloud / voice input one, bring its fallback chain (see backupsFor); a model AI calls picked separately gets none
        val tts = environment.tts.createSpeaker(context, speakRef, TtsCapabilities())
        val listenBackups = listenBackups(listen)
        // Voice packs load the model in the background right now (about 2 seconds), so it does not delay the other party's first sentence
        environment.stt.prewarm(listen)
        val voice = voice(use)
        val speed = VoiceSettings.get(context).state.value.speed.takeIf { it > 0f && it != 1f }
        // The spoken-style instructions go in only once: the front desk's spoken prompt already includes them.
        val system = if (instructions.startsWith(LlmBrain.SPOKEN_STYLE)) instructions else LlmBrain.SPOKEN_STYLE + "\n\n" + instructions
        val brain = LlmBrain(think, system, tools, background = background, log = { Log.w(TAG, it) }, recordRequest = use == CallUse.InApp)
        brain.seed(prior)
        val s = selections
        return CascadeVoiceSession(
            brain = brain,
            listen = { feed -> environment.stt.start(context, listen, language, SttHooks(recorder = feed), listenBackups) },
            speak = { text ->
                val response = tts.synthesize(TtsRequest(text, voice = voice, speed = speed, format = "wav"))
                val wav = Pcm16.parseWav(response.bytes)
                    ?: throw VoiceModelError.Protocol(VoiceErrorCategory.UNSUPPORTED, "Speech is not WAV audio")
                CascadeVoiceSession.PcmAudioOut(Pcm16.toBytes(wav.samples), wav.sampleRate)
            },
            // In phone calls synthesise and play at the same time (when the read-aloud service supports streaming PCM and speed is default), start speaking as soon as the first chunk arrives
            speakStream = if (use == CallUse.Phone) streamSpeaker(speakRef, voice, speed) else null,
            // The silence length in settings is for in-app voice calls; on a phone call 0.7 seconds after the other party stops counts as a sentence, and a shorter user setting is used as is
            silenceMs = (if (use == CallUse.Phone) minOf(s.silenceMs, PHONE_SILENCE_MS) else s.silenceMs)
                .coerceIn(VoiceSelections.MIN_SILENCE_MS, VoiceSelections.MAX_SILENCE_MS),
            bargeIn = s.bargeIn,
            // Carrier calls send Mika's own voice back a little late: for this long after playback really ends (reported by the player), sound is still judged as Mika speaking,
            // then for [PHONE_STRICT_TAIL_MS] only louder, longer sound counts (with the lower start threshold, a late echo is more easily taken as the other party speaking)
            echoTailMs = if (use == CallUse.Phone) PHONE_ECHO_TAIL_MS else 0L,
            strictTailMs = if (use == CallUse.Phone) PHONE_STRICT_TAIL_MS else 0L,
            listenLevels = if (use == CallUse.Phone) PHONE_LEVELS else null,
            meter = meter,
            planner = planner,
            ignoreMarks = ignoreMarks,
        )
    }

    /**
     * Read-aloud that can play while synthesising (the service returns PCM chunks, see [StreamingTtsModel]); null when streaming is not supported or speed is not default, then whole sentences are synthesised as before.
     * When the streaming request is refused, [StreamingTtsModel.streamAudio] falls back to whole-sentence synthesis itself and hands over one complete audio.
     */
    private fun streamSpeaker(ref: VoiceModelRef, voice: String?, speed: Float?): ((String) -> Flow<CascadeVoiceSession.PcmAudioOut>)? {
        if (speed != null) return null
        val tts = runCatching { environment.tts.createSpeaker(context, ref, TtsCapabilities(formats = setOf("wav", "mp3", "pcm"))) }
            .getOrNull() as? StreamingTtsModel ?: return null
        return { text ->
            flow {
                tts.streamAudio(TtsRequest(text, voice = voice, format = "wav")).collect { part ->
                    when (part) {
                        is TtsAudioPart.Pcm -> emit(CascadeVoiceSession.PcmAudioOut(Pcm16.toBytes(Pcm16.downmix(Pcm16.toSamples(part.bytes), part.channels)), part.sampleRate))
                        is TtsAudioPart.Complete -> {
                            val wav = Pcm16.parseWav(part.response.bytes)
                                ?: throw VoiceModelError.Protocol(VoiceErrorCategory.UNSUPPORTED, "Speech is not WAV audio")
                            emit(CascadeVoiceSession.PcmAudioOut(Pcm16.toBytes(wav.samples), wav.sampleRate))
                        }
                    }
                }
            }
        }
    }

    internal companion object {
        const val TAG = "MikaCascade"
        /**
         * How late line echo arrives. Playback progress refers to the local playback track; the sound still goes through baseband encoding and the network to the other party (reflected at their handset or a 2-to-4-wire hybrid in the network) and back:
         * one-way mouth-to-ear delay on mobile networks is often 150–250ms (ITU-T G.114 recommends no more than 150ms one way), 300–500ms round trip,
         * plus the downlink recording buffer and the progress report interval (about 100ms), so 600ms. The other party speaking 600ms after Mika finishes is not affected.
         */
        const val PHONE_ECHO_TAIL_MS = 600L
        /**
         * Phone downlink recording (VOICE_DOWNLINK / redirect) is much quieter than the phone mic; measured speech from the other party is often 0.004–0.02, and the default 0.012 misses a quiet speaker.
         * The downlink is a digital signal on the line with no room noise; when line noise is high the adaptive floor (floor × multiplier) still raises the threshold. Hold threshold / keep ratio stay the same as the default.
         */
        /**
         * Phone downlink recording (VOICE_DOWNLINK / redirect) is much quieter than the phone mic: line noise floor is about 3e-5, and the other party speaking softly is only around 0.0015;
         * a 0.004 start threshold drops the soft second half of a sentence entirely. Start at 0.0008 (still more than 25 times the noise floor), keep at 0.00056;
         * TV or street noise on the other end is held off by the relative threshold: during speech, below 5% of this sentence's own volume counts as silence, so a sentence is not dragged on forever.
         * The noise floor minimum is set to 2e-5 so the adaptive floor can follow the line's real noise floor. The unit test UtterancePhoneLevelsTest checks this against measured levels.
         */
        val PHONE_LEVELS = UtteranceDetector.Levels(start = 0.0008f, keep = 0.00056f, relativeKeep = 0.05f, minFloor = 0.00002f)
        /** Phone segmentation: this long after the other party stops counts as one sentence. */
        const val PHONE_SILENCE_MS = 700
        /** For this long after the echo tail, only louder, longer sound counts (the strict threshold of UtteranceDetector). */
        const val PHONE_STRICT_TAIL_MS = 1_500L
    }
}
