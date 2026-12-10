// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.calls

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonObject

interface CallRealtimeSession : AutoCloseable {
    val events: Flow<VolcRealtimeEvent>
    val playbackTruncation: CallPlaybackTruncation? get() = null
    val inputSampleRate: Int get() = VolcRealtimeClient.INPUT_SAMPLE_RATE
    val outputSampleRate: Int get() = VolcRealtimeClient.OUTPUT_SAMPLE_RATE
    /** Cap on audio waiting to play; 20 seconds is enough for protocols that generate in realtime, ones faster than realtime (OpenAI) need more. */
    val playbackBufferBytes: Int get() = CallPlaybackQueue.MAX_PENDING_BYTES
    val inputChunkBytes: Int get() = VolcRealtimeClient.INPUT_CHUNK_BYTES
    fun sendPcm16(bytes: ByteArray, byteCount: Int = bytes.size): Boolean
    fun sendGreeting(text: String): Boolean
    fun setMuted(muted: Boolean): Boolean
    fun sendToolResult(callId: String, result: JsonObject): Boolean = false
    /**
     * A message came from a background task: say it after the current sentence is done and the user is not talking, without interrupting; returns false when it can't be said (the caller takes another path).
     * An accepted message always gets exactly one [ended] call at the end: true when it was said; false when interrupted by a steer, or the call ended before its turn came.
     */
    fun sendNotice(text: String, ended: (spoken: Boolean) -> Unit = {}): Boolean = false
    /**
     * A hint for the model (not something the other party said, and not read verbatim): after reading it the model continues in its own words. Queueing and the [ended] contract are as in [sendNotice].
     * Returns false when the protocol has no text input that lets the model reply, and the caller takes another path.
     */
    fun sendCue(text: String, ended: (spoken: Boolean) -> Unit = {}): Boolean = false

    /** A hint for the model as background only: added to the context without making it speak; returns false when the protocol has no such input. */
    fun sendContext(text: String): Boolean = false

    /** Whether the session wants the playback side to report real playback progress ([playbackPending]); protocols that generate in realtime and don't estimate playback progress themselves don't. */
    val tracksPlayback: Boolean get() = false

    /** Playback side report: of the audio sent since the last flush, [ms] milliseconds have not actually played yet (queued in the bridge queue, pipe or playback track). */
    fun playbackPending(ms: Long) {}

    /** The next sentence to say can be prepared in advance (synthesized first, so there is no wait when saying it); protocols that generate their own audio do nothing. */
    fun prepareSpeech(text: String) {}

    /** What the user typed, treated as one spoken exchange; returns false when not supported. */
    fun sendUserText(text: String): Boolean = false
    override fun close()
}

interface CallRealtimeProvider {
    /** Local validation only: invalid config must fail before an outgoing carrier call is placed. */
    fun validate(profile: CallVoiceProfile, systemPrompt: String, enablePhoneDtmf: Boolean = false) {}

    suspend fun connect(
        profile: CallVoiceProfile,
        credentials: VolcRealtimeCredentials,
        systemPrompt: String,
        enablePhoneDtmf: Boolean = false,
        /** Language of the call tool descriptions, the same as [systemPrompt]; null means Chinese. */
        languageTag: String? = null,
    ): CallRealtimeSession
}

class ProfileRealtimeProvider : CallRealtimeProvider {
    private fun config(profile: CallVoiceProfile, systemPrompt: String, enablePhoneDtmf: Boolean, languageTag: String? = null): VolcRealtimeConfig {
        return VolcRealtimeConfig(systemPrompt = systemPrompt, speaker = profile.speaker, model = profile.model, enablePhoneDtmf = enablePhoneDtmf, protocol = profile.protocol, languageTag = languageTag)
    }

    override fun validate(profile: CallVoiceProfile, systemPrompt: String, enablePhoneDtmf: Boolean) {
        config(profile, systemPrompt, enablePhoneDtmf)
    }

    override suspend fun connect(
        profile: CallVoiceProfile,
        credentials: VolcRealtimeCredentials,
        systemPrompt: String,
        enablePhoneDtmf: Boolean,
        languageTag: String?,
    ): CallRealtimeSession {
        return VolcRealtimeClient(endpoint = profile.endpoint).connect(credentials, config(profile, systemPrompt, enablePhoneDtmf, languageTag))
    }
}
