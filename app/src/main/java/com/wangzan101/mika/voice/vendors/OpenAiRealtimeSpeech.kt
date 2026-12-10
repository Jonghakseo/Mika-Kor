// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice.vendors

import com.wangzan101.mika.calls.OpenAiCallProtocol
import com.wangzan101.mika.calls.VolcRealtimeException
import com.wangzan101.mika.calls.VolcRealtimeProtocol
import com.wangzan101.mika.calls.VolcRealtimeProtocol.string
import com.wangzan101.mika.core.model.ModelError
import com.wangzan101.mika.core.model.StreamingTtsModel
import com.wangzan101.mika.core.model.TtsAudioPart
import com.wangzan101.mika.core.model.TtsCapabilities
import com.wangzan101.mika.core.model.TtsError
import com.wangzan101.mika.core.model.TtsRequest
import com.wangzan101.mika.core.model.TtsResponse
import com.wangzan101.mika.voice.Pcm16
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import java.io.ByteArrayOutputStream

/**
 * OpenAI read-aloud goes through Realtime (text in, audio out): open one Realtime connection, set the voice and speech rate with [OpenAiCallProtocol.speechSession],
 * send one [OpenAiCallProtocol.readAloud] per piece of text, and hand the 24 kHz PCM of `response.output_audio.delta` to playback as it arrives.
 * The frame format is shared with calls in [OpenAiCallProtocol]; [url] is the connection address built by [OpenAiCallProtocol.url].
 */
internal class OpenAiRealtimeSpeechModel(
    override val name: String,
    override val capabilities: TtsCapabilities,
    private val url: String,
    private val headers: Map<String, String>,
    private val defaultVoice: String,
    private val http: OkHttpClient = VendorHttp.client,
) : StreamingTtsModel {
    override fun streamAudio(request: TtsRequest): Flow<TtsAudioPart> = flow {
        val text = request.text.trim()
        if (text.isEmpty()) throw TtsError.Unsupported("text is empty")
        val voice = OpenAiCallProtocol.speechVoice(request.voice?.takeIf { it.isNotBlank() } ?: defaultVoice)
        val socket = VendorHttp.openSocket(url, http, headers = headers)
        try {
            socket.ws.send(OpenAiCallProtocol.speechSession(voice, request.speed ?: 1f))
            for (piece in VendorTts.pieces(text, PIECE_CHARS)) {
                socket.ws.send(OpenAiCallProtocol.readAloud(piece))
                while (true) {
                    val frame = VendorHttp.within(IDLE_MS, "synthesis") {
                        val next = socket.frames.receiveCatching()
                        next.getOrNull() ?: throw (next.exceptionOrNull() ?: ModelError.StreamCut())
                    }
                    when (val event = OpenAiRealtimeSpeech.event(frame)) {
                        is OpenAiRealtimeSpeech.Event.Audio ->
                            emit(TtsAudioPart.Pcm(event.pcm, OpenAiCallProtocol.SPEECH_RATE, 1))
                        OpenAiRealtimeSpeech.Event.Done -> break
                        null -> Unit
                    }
                }
            }
        } finally {
            socket.ws.close(1000, null)
        }
    }

    override suspend fun synthesize(request: TtsRequest): TtsResponse {
        val out = ByteArrayOutputStream()
        streamAudio(request).collect { (it as? TtsAudioPart.Pcm)?.let { pcm -> out.write(pcm.bytes) } }
        if (out.size() == 0) throw TtsError.BadAudio("no audio returned")
        return TtsResponse(Pcm16.wav(out.toByteArray(), OpenAiCallProtocol.SPEECH_RATE), "audio/wav", OpenAiCallProtocol.SPEECH_RATE)
    }

    private companion object {
        /** Number of characters read per response; overly long responses would be cut off by the output limit, so they are split by sentence and read in several parts. */
        const val PIECE_CHARS = 1000
        /** Longest wait between two frames. */
        const val IDLE_MS = 30_000L
    }
}

/** Server events received by Realtime read-aloud: only audio chunks, response done and errors are recognized; everything else (session, transcript) is skipped. */
internal object OpenAiRealtimeSpeech {
    sealed interface Event {
        class Audio(val pcm: ByteArray) : Event
        data object Done : Event
    }

    fun event(text: String): Event? {
        val frame = VolcRealtimeProtocol.parse(text, VolcRealtimeProtocol.OPENAI_MAX_FRAME_CHARS)
            ?: throw ModelError.BadResponse("not a realtime event")
        return when (frame.string("type")) {
            "response.output_audio.delta" -> Event.Audio(
                VolcRealtimeProtocol.pcm(frame, VolcRealtimeProtocol.OPENAI_MAX_OUTPUT_BYTES)
                    ?: throw TtsError.BadAudio("audio delta is not valid PCM"),
            )
            "response.done" -> {
                val response = frame["response"] as? JsonObject
                // incomplete: stopped at the output limit while reading; what was received is still played
                if (response?.string("status") in setOf("completed", "incomplete")) Event.Done
                else throw error((response?.get("status_details") as? JsonObject)?.get("error") as? JsonObject)
            }
            "error" -> throw error(frame["error"] as? JsonObject)
            else -> null
        }
    }

    private fun error(error: JsonObject?): ModelError = when (OpenAiCallProtocol.errorKind(error)) {
        VolcRealtimeException.Kind.AUTH -> ModelError.Auth()
        VolcRealtimeException.Kind.RATE_LIMITED ->
            if (error?.string("code") == "insufficient_quota") ModelError.QuotaExceeded() else ModelError.RateLimited(null)
        else -> if (error?.string("code") == "model_not_found") ModelError.ModelNotFound(detail = error.string("message").orEmpty())
        else ModelError.Server(0, error?.string("message") ?: error?.string("code"))
    }
}
