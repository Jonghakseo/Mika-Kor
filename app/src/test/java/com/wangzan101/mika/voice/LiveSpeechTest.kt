// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice

import com.wangzan101.mika.core.model.ModelError
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Transcribe-while-speaking session: uploads and receives results while held, wraps up after release, and emits Final only when the server says it has ended. Runs with the self-hosted Fun-ASR protocol. */
class LiveSpeechTest {
    private class Capture(private val starts: Boolean = true) : StreamingRecorder {
        override val level = MutableStateFlow(0f)
        override val chunks = Channel<ShortArray>(100)
        var cancelled = false
        override fun start() = starts
        override fun stop(): ShortArray { chunks.close(); return shortArrayOf() }
        override fun cancel() { cancelled = true; chunks.cancel() }
    }

    private sealed interface Out {
        data class Text(val text: String) : Out
        class Audio(val pcm: ByteArray) : Out
    }

    private class Socket : LiveAsrSocket {
        override val incoming = Channel<String>(32)
        val sent = Channel<Out>(64)
        var closed = false
        override fun sendText(text: String) { check(sent.trySend(Out.Text(text)).isSuccess) }
        override fun sendAudio(pcm: ByteArray) { check(sent.trySend(Out.Audio(pcm)).isSuccess) }
        override fun close() { closed = true; incoming.cancel() }
    }

    private fun test(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(5_000) { block() } }

    private fun CoroutineScope.collect(session: SpeechSession): Channel<SpeechEvent> = Channel<SpeechEvent>(32).also { output ->
        launch { session.events.filter { it !is SpeechEvent.Level }.collect { output.send(it) }; output.close() }
    }

    private suspend fun Socket.text() = (sent.receive() as Out.Text).text
    private suspend fun Socket.audio() = (sent.receive() as Out.Audio).pcm

    @Test fun uploadsWhileHeldAndGivesFinalOnlyAfterStopped() = test {
        val capture = Capture(); val socket = Socket()
        val session = LiveSpeech(capture, FunAsrProtocol(), { socket }, this)
        val events = collect(session)
        assertTrue(session.live)
        // Streams while speaking: holding for any length is fine
        assertTrue(session.unlimited)
        assertEquals("START", socket.text())
        // Audio recorded before the server confirms is held for now
        repeat(2) { capture.chunks.send(ShortArray(800) { 7 }) }
        yield()
        assertTrue(socket.sent.tryReceive().isFailure)
        socket.incoming.send("""{"event": "started"}""")
        val first = socket.audio()
        assertEquals(LiveSpeech.PACKET_SAMPLES * 2, first.size)
        assertEquals(7.toByte(), first[0]); assertEquals(0.toByte(), first[1]) // Little-endian
        socket.incoming.send("""{"sentences": [], "partial": "你好", "is_final": false}""")
        assertEquals(SpeechEvent.Partial("", "你好"), events.receive())
        // An identical snapshot is not sent twice
        socket.incoming.send("""{"sentences": [], "partial": "你好", "is_final": false}""")
        socket.incoming.send("""{"sentences": [{"text": "你好。"}], "partial": "打开", "is_final": false}""")
        assertEquals(SpeechEvent.Partial("你好。", "打开"), events.receive())
        capture.chunks.send(shortArrayOf(1, 2, 3))
        session.release(); session.release()
        assertEquals(SpeechEvent.Converting, events.receive())
        // A tail shorter than one packet is still sent, followed by the closing message
        assertArrayEquals(byteArrayOf(1, 0, 2, 0, 3, 0), socket.audio())
        assertEquals("STOP", socket.text())
        socket.incoming.send("""{"sentences": [{"text": "你好。"}, {"text": "打开微信。"}], "partial": "", "is_final": true}""")
        assertEquals(SpeechEvent.Partial("你好。打开微信。", ""), events.receive())
        assertTrue(events.tryReceive().isFailure) // After the final result arrives it still has to wait for stopped
        socket.incoming.send("""{"event": "stopped"}""")
        assertEquals(SpeechEvent.Final("你好。打开微信。"), events.receive())
        assertTrue(events.receiveCatching().isClosed)
        yield()
        assertTrue(socket.closed); assertTrue(capture.cancelled)
    }

    // Disconnected without reaching the end: fails, and does not take the unfinished interim result as the final text (the handed-over text is sent to the model)
    @Test fun disconnectBeforeEndFails() = test {
        val capture = Capture(); val socket = Socket()
        val session = LiveSpeech(capture, FunAsrProtocol(), { socket }, this)
        val events = collect(session)
        socket.text(); socket.incoming.send("""{"event": "started"}""")
        socket.incoming.send("""{"sentences": [], "partial": "一半", "is_final": false}""")
        assertEquals(SpeechEvent.Partial("", "一半"), events.receive())
        socket.incoming.close()
        assertEquals(SpeechEvent.Failed(SpeechFailure.Network), events.receive())
    }

    @Test fun finalWaitTimesOut() = test {
        val capture = Capture(); val socket = Socket()
        val session = LiveSpeech(capture, FunAsrProtocol(), { socket }, this, finalTimeoutMs = 30)
        val events = collect(session)
        socket.text(); socket.incoming.send("""{"event": "started"}""")
        session.release()
        assertEquals(SpeechEvent.Converting, events.receive())
        assertEquals("STOP", socket.text())
        assertEquals(SpeechEvent.Failed(SpeechFailure.Network), events.receive())
        yield()
        assertTrue(socket.closed)
    }

    @Test fun serviceErrorsAndAuthAreReported() = test {
        val socket = Socket()
        val session = LiveSpeech(Capture(), BailianProtocol("fun-asr-realtime"), { socket }, this)
        val events = collect(session)
        socket.text()
        socket.incoming.send("""{"header":{"event":"task-failed","error_code":"InvalidApiKey","error_message":"x"},"payload":{}}""")
        val failed = events.receive() as SpeechEvent.Failed
        assertTrue((failed.why as SpeechFailure.Provider).error is ModelError.Auth)

        val handshake = LiveSpeech(Capture(), FunAsrProtocol(), { throw ModelError.Auth() }, this)
        val second = collect(handshake).receive() as SpeechEvent.Failed
        assertTrue((second.why as SpeechFailure.Provider).error is ModelError.Auth)
    }

    @Test fun micThatDoesNotStartFailsAtOnce() = test {
        val events = collect(LiveSpeech(Capture(starts = false), FunAsrProtocol(), { error("not called") }, this))
        assertEquals(SpeechEvent.Failed(SpeechFailure.MicUnavailable), events.receive())
    }

    @Test fun cancelDropsLateResults() = test {
        val capture = Capture(); val socket = Socket(); val ready = CompletableDeferred<Unit>()
        val session = LiveSpeech(capture, FunAsrProtocol(), { ready.await(); socket }, this)
        val events = collect(session)
        session.cancel(); session.cancel()
        ready.complete(Unit)
        assertTrue(events.receiveCatching().isClosed)
        assertTrue(capture.cancelled)
    }

    @Test fun bailianPacketsArePacedAndFunAsrIsNot() {
        assertEquals(50L, BailianProtocol("fun-asr-realtime").packetGapMs)
        assertEquals(0L, FunAsrProtocol().packetGapMs)
    }

    @Test fun probePassesOnStartAndSendsClosing() = test {
        val socket = Socket()
        val done = launch { probeLiveAsr(FunAsrProtocol(), { socket }) }
        assertEquals("START", socket.text())
        socket.incoming.send("""{"event": "started"}""")
        assertEquals("STOP", socket.text())
        done.join()
        assertTrue(socket.closed)
    }

    @Test fun probeReportsRefusalAndEarlyClose() {
        runBlocking {
            val refused = Socket()
            refused.incoming.send("""{"header":{"event":"task-failed","error_code":"Arrearage"},"payload":{}}""")
            val e = runCatching { probeLiveAsr(BailianProtocol("fun-asr-realtime"), { refused }) }.exceptionOrNull()
            assertTrue((e as LiveAsrError).auth)
            val closed = Socket().also { it.incoming.close() }
            assertTrue(runCatching { probeLiveAsr(FunAsrProtocol(), { closed }) }.exceptionOrNull() is IOException)
        }
        assertThrows(Exception::class.java) { runBlocking { probeLiveAsr(FunAsrProtocol(), { Socket() }, timeoutMs = 20) } }
    }

    @Test fun joinAddsSpacesOnlyBetweenLatinWords() {
        assertEquals("你好世界", joinAsr(listOf("你好", "世界")))
        assertEquals("hello world", joinAsr(listOf("hello", "", "world")))
        assertEquals("hello.World", joinAsr(listOf("hello.", "World")))
        assertEquals("", joinAsr(emptyList()))
        // 한글은 띄어 쓴다: 문장 조각 사이, 영문과 한글 사이에 공백을 넣는다. 문장부호로 끝난 조각 뒤는 영문과 같이 그대로 붙인다
        assertEquals("안녕하세요 오늘 날씨 알려줘", joinAsr(listOf("안녕하세요", "오늘 날씨 알려줘")))
        assertEquals("iPhone 사 줘", joinAsr(listOf("iPhone", "사 줘")))
        // 문장부호로 끝난 조각 뒤에 한글이 오면 띄운다(인식 서비스는 대개 문장부호를 붙여 준다). 이미 공백으로 시작하면 더 넣지 않는다
        assertEquals("안녕하세요. 오늘", joinAsr(listOf("안녕하세요.", "오늘")))
        assertEquals("네, 알겠습니다", joinAsr(listOf("네,", "알겠습니다")))
        assertEquals("뭐라고요? 다시 말해 줘", joinAsr(listOf("뭐라고요?", "다시 말해 줘")))
        assertEquals("안녕하세요. 오늘", joinAsr(listOf("안녕하세요.", " 오늘")))
        assertEquals("버전 3.5", joinAsr(listOf("버전 3.", "5")))
        assertEquals("你好안녕", joinAsr(listOf("你好", "안녕")))
    }
}
