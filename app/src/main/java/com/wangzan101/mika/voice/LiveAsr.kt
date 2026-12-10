// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice

import com.wangzan101.mika.core.model.ModelError
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Streaming recognition with text control frames + binary PCM audio (self-hosted Fun-ASR, Bailian realtime recognition).
 * Services differ only in [LiveAsrProtocol]: what to send at the start, what to send at the end, how to read server messages; connecting, uploading and waiting for the final result live in [StreamingAsrSession].
 */
internal interface LiveAsrProtocol {
    /** Text messages sent first after connecting; after sending them, wait for [LiveAsrUpdate.Started] before sending audio. */
    fun opening(): List<String>

    /** Text messages sent after recording ends and the last audio packet is sent; then wait for [LiveAsrUpdate.Ended]. */
    fun closing(): List<String>

    /** Minimum milliseconds between two audio packets; 0 means send whatever arrives (audio buffered before connecting catches up as fast as possible). */
    val packetGapMs: Long get() = 0

    /** Reads one server message (binary messages are read as UTF-8 text). Throws [LiveAsrError] when the server reports an error. */
    fun read(message: String): LiveAsrUpdate
}

internal sealed interface LiveAsrUpdate {
    /** The server is ready to receive audio. */
    data object Started : LiveAsrUpdate

    /** Full text up to this moment: [stable] is the settled sentences, [tail] the sentence still changing. Each one replaces the whole, not an increment. */
    data class Text(val stable: String, val tail: String) : LiveAsrUpdate

    /** This recognition has ended; when [text] is null, use the full text of the last [Text]. */
    data class Ended(val text: String? = null) : LiveAsrUpdate

    /** Heartbeats, acknowledgements and the like; the text does not change. */
    data object None : LiveAsrUpdate
}

/** An error reported by the server: carries only the error code, not the server's own wording (which may echo credentials or what was said). [auth] covers authentication, quota and the like; the UI points to settings. */
internal class LiveAsrError(val code: String, val auth: Boolean = false) : IOException("ASR error $code")

internal interface LiveAsrSocket {
    /** Server messages; closed when the connection drops (with the cause on an abnormal disconnect). */
    val incoming: ReceiveChannel<String>
    fun sendText(text: String)
    fun sendAudio(pcm: ByteArray)
    fun close()
}

/** Recognition connection with text control frames + binary audio; binary messages from the server are read as UTF-8 text. */
internal class LiveAsrTransport(private val client: OkHttpClient = streamingAsrHttp) {
    suspend fun connect(url: String, headers: Map<String, String> = emptyMap()): LiveAsrSocket {
        val request = Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        val socket = openAsrWebSocket(client, request, 64, fromText = { it }, fromBytes = { it.utf8() }, size = String::length)
        return object : LiveAsrSocket {
            override val incoming = socket.incoming
            override fun sendText(text: String) = socket.sendText(text)
            override fun sendAudio(pcm: ByteArray) = socket.sendBinary(pcm)
            override fun close() = socket.close()
        }
    }
}

/**
 * Tells the service which language is spoken in live transcription; [Auto] does not specify and lets the service decide. What is stored is [code] (also the language code Bailian `language_hints` uses),
 * append-only. The prompt of the self-hosted Fun-ASR service is written with the Chinese language name ("语音转写成中文" (transcribe speech into Chinese)), hence the separate [funAsrName].
 * Whether the service can recognize a language depends on the model it runs (Fun-ASR-Nano only has Chinese, English and Japanese; multilingual versions have more).
 */
enum class AsrLanguage(val code: String, val funAsrName: String) {
    Auto("", ""),
    Chinese("zh", "中文"),
    English("en", "英文"),
    Japanese("ja", "日文"),
    Cantonese("yue", "粤语"),
    Korean("ko", "韩文"),
    ;

    companion object {
        /** Anything unreadable or unknown is always treated as [Auto], so the whole choice does not become invalid. */
        fun of(code: String?): AsrLanguage = entries.firstOrNull { it.code == code } ?: Auto
    }
}

/**
 * Joins text: when both pieces are Latin letters or digits at the junction, insert a space; Chinese joins directly.
 * 한글도 띄어 쓰는 글자라 영문처럼 다룬다. 조각은 문장 단위로 오므로, 붙여 버리면 「안녕하세요오늘」처럼 두 문장의 낱말이 하나가 된다.
 * 인식 서비스는 대개 문장부호를 붙여 주므로, 문장부호로 끝난 조각 뒤에 한글이 오는 경우도 띄운다(「안녕하세요.」「오늘」).
 */
internal fun joinAsr(parts: List<String>): String = parts.filter(String::isNotEmpty).fold("") { acc, s ->
    val apart = acc.isNotEmpty() && ((spacedLetter(acc.last()) && spacedLetter(s.first())) || (acc.last() in SENTENCE_MARKS && hangul(s.first())))
    if (apart) "$acc $s" else acc + s
}

private const val SENTENCE_MARKS = ".,?!…"

private fun hangul(c: Char) = c in '\uAC00'..'\uD7A3'

/** 띄어 쓰는 글자의 낱자(영문·숫자·한글 음절). 두 조각이 이런 글자로 맞닿으면 사이에 공백을 넣는다. */
private fun spacedLetter(c: Char) = (c.isLetterOrDigit() && c.code < 128) || hangul(c)

/** One hold-to-talk with live transcription, run by [StreamingAsrSession]; can be held as long as you like (uploads while speaking, does not buffer the whole recording). */
internal class LiveSpeech(
    recorder: StreamingRecorder,
    protocol: LiveAsrProtocol,
    connect: suspend () -> LiveAsrSocket,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    connectTimeoutMs: Long = 10_000,
    finalTimeoutMs: Long = 10_000,
    packetSamples: Int = PACKET_SAMPLES,
) : SpeechSession by StreamingAsrSession(
    recorder, LiveAsrStream(protocol, connect, packetSamples), scope, connectTimeoutMs, finalTimeoutMs, unlimited = true,
) {
    companion object {
        /** One packet per 100 ms (16 kHz mono). */
        const val PACKET_SAMPLES = 1600
    }
}

/** Connects [LiveAsrProtocol] to the session: text at the start and end, audio sent as binary, results are full texts that replace the whole. */
private class LiveAsrStream(
    private val protocol: LiveAsrProtocol,
    private val connector: suspend () -> LiveAsrSocket,
    override val packetSamples: Int,
) : AsrStream {
    private var socket: LiveAsrSocket? = null
    private var text = LiveAsrUpdate.Text("", "")
    override val packetGapMs get() = protocol.packetGapMs
    override val invalidResponse = "Invalid ASR response"

    override fun serviceError(e: Exception): ModelError? =
        (e as? LiveAsrError)?.let { if (it.auth) ModelError.Auth() else ModelError.BadResponse("ASR error ${it.code}") }

    override suspend fun connect() { socket = connector() }
    override fun open() { protocol.opening().forEach(socket!!::sendText) }

    override suspend fun awaitStart(partial: (String, String) -> Unit): String? {
        while (true) {
            when (val u = protocol.read(socket!!.incoming.receive())) {
                LiveAsrUpdate.Started -> return null
                is LiveAsrUpdate.Text -> text = u
                is LiveAsrUpdate.Ended -> throw IOException("ASR ended before start")
                LiveAsrUpdate.None -> Unit
            }
        }
    }

    override suspend fun awaitFinal(partial: (String, String) -> Unit): String {
        for (message in socket!!.incoming) {
            when (val u = protocol.read(message)) {
                is LiveAsrUpdate.Text -> if (u != text) {
                    text = u
                    if (u.stable.isNotEmpty() || u.tail.isNotEmpty()) partial(u.stable, u.tail)
                }
                is LiveAsrUpdate.Ended -> return (u.text ?: joinAsr(listOf(text.stable, text.tail))).trim()
                LiveAsrUpdate.Started, LiveAsrUpdate.None -> Unit
            }
        }
        throw IOException("ASR closed before final result")
    }

    override fun sendAudio(pcm: ShortArray, count: Int, last: Boolean) = socket!!.sendAudio(Pcm16.toBytes(pcm, count))
    override fun endAudio() { protocol.closing().forEach(socket!!::sendText) }
    override fun close() { socket?.close() }
}

/**
 * Runs only the opening without speech: it counts as working if it connects and the server answers "started" (address, authentication and model all accepted); then it sends the closing messages and disconnects.
 * Used by the settings page before saving; sends no audio and incurs no recognition time; does not wait for the server's closing reply to an empty recognition (services differ in how they close a recognition with no audio).
 * On failure throws [LiveAsrError], [ModelError] or IOException.
 */
internal suspend fun probeLiveAsr(protocol: LiveAsrProtocol, connect: suspend () -> LiveAsrSocket, timeoutMs: Long = 8_000) {
    withTimeout(timeoutMs) {
        val socket = connect()
        try {
            protocol.opening().forEach(socket::sendText)
            for (message in socket.incoming) {
                when (protocol.read(message)) {
                    LiveAsrUpdate.Started -> {
                        runCatching { protocol.closing().forEach(socket::sendText) }
                        return@withTimeout
                    }
                    is LiveAsrUpdate.Ended -> throw IOException("ASR ended before start")
                    else -> Unit
                }
            }
            throw IOException("ASR closed during probe")
        } finally { socket.close() }
    }
}
