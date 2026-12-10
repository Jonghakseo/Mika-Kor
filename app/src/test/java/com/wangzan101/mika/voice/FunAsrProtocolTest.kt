// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Messages of a self-hosted Fun-ASR real-time service; samples are taken from a real service's responses (the speech is one Chinese sentence). */
class FunAsrProtocolTest {
    @Test fun openingAndClosingAreThePlainTextCommands() {
        val p = FunAsrProtocol()
        assertEquals(listOf("START"), p.opening())
        assertEquals(listOf("STOP"), p.closing())
        assertEquals(0L, p.packetGapMs)
    }

    // When a language is specified, send LANGUAGE first (the server prompt uses the Chinese language name), then START; in auto mode it is not sent
    @Test fun languageIsSentBeforeStart() {
        assertEquals(listOf("LANGUAGE:中文", "START"), FunAsrProtocol(AsrLanguage.Chinese).opening())
        assertEquals(listOf("LANGUAGE:英文", "START"), FunAsrProtocol(AsrLanguage.English).opening())
        assertEquals(listOf("LANGUAGE:粤语", "START"), FunAsrProtocol(AsrLanguage.Cantonese).opening())
        assertEquals(listOf("START"), FunAsrProtocol(AsrLanguage.Auto).opening())
        // The server's acknowledgement of LANGUAGE comes before started and does not count as the start
        assertEquals(LiveAsrUpdate.None, FunAsrProtocol(AsrLanguage.Chinese).read("""{"event": "language_set", "language": "中文"}"""))
    }

    @Test fun snapshotsReplaceTheWholeTextAndFinalWaitsForStopped() {
        val p = FunAsrProtocol()
        assertEquals(LiveAsrUpdate.Started, p.read("""{"event": "started"}"""))
        assertEquals(LiveAsrUpdate.Text("", ""), p.read("""{"sentences": [], "partial": "", "partial_start_ms": 0, "duration_ms": 500, "is_final": false}"""))
        assertEquals(LiveAsrUpdate.Text("", "你好，帮。"), p.read("""{"sentences": [], "partial": "你好，帮。", "partial_start_ms": 0, "duration_ms": 1000, "is_final": false}"""))
        assertEquals(
            LiveAsrUpdate.Text("先打开微信。", "给张三发消息"),
            p.read("""{"sentences": [{"text": "先打开微信。", "start": 0, "end": 1800, "spk": 0}], "partial": "给张三发消息", "partial_start_ms": 1800, "duration_ms": 3000, "is_final": false}"""),
        )
        val final = """{"sentences": [{"text": "先打开微信。", "start": 0, "end": 1800}, {"text": "给张三发一条消息。", "start": 1800, "end": 6867}], "partial": "", "partial_start_ms": 0, "duration_ms": 6867, "is_final": true}"""
        assertEquals(LiveAsrUpdate.Text("先打开微信。给张三发一条消息。", ""), p.read(final))
        assertEquals(LiveAsrUpdate.Ended("先打开微信。给张三发一条消息。"), p.read("""{"event": "stopped"}"""))
    }

    // When a stretch of speech is long and not yet cut into sentences, the server only decodes the last 15 seconds: characters that drop out as the window moves forward stay in the preview and are not deleted; for how they are joined see PartialStitchTest
    @Test fun textThatSlidesOutOfThePartialWindowIsKept() {
        val p = FunAsrProtocol()
        fun partial(text: String, start: Long, duration: Long) =
            p.read("""{"sentences": [], "partial": "$text", "partial_start_ms": $start, "duration_ms": $duration, "is_final": false}""")
        assertEquals(LiveAsrUpdate.Text("", "今天我们来聊一聊语音识别的问题，首先需要打开设置页面。"), partial("今天我们来聊一聊语音识别的问题，首先需要打开设置页面。", 0, 15000))
        // The window moved: the new part starts at "我们" (we); the start of the overlap keeps what is already shown, and switches to the new part only where both parts agree
        assertEquals(
            LiveAsrUpdate.Text("今天我们来聊一聊语音", "识别的问题，首先需要打开设置页面，然后"),
            partial("我们来聊一聊语音识别的问题，首先需要打开设置页面，然后", 1000, 16000),
        )
        assertEquals(
            LiveAsrUpdate.Text("今天我们来聊一聊语音识别的问题，", "首先需要打开设置页面，然后找到"),
            partial("聊语音识别的问题。首先需要打开设置页面，然后找到", 2000, 17000),
        )
        // The window did not move and the same stretch was decoded again: what is kept stays put, followed by the new text
        assertEquals(
            LiveAsrUpdate.Text("今天我们来聊一聊语音识别的问题，", "首先需要打开设置页面，然后找到模型"),
            partial("聊语音识别的问题，首先需要打开设置页面，然后找到模型", 2000, 17500),
        )
        // This stretch is put whole into sentences: the kept characters are discarded and only the server's sentences are used; the next stretch starts fresh and is not aligned with the previous one
        val whole = "今天我们来聊一聊语音识别的问题，首先需要打开设置页面，然后找到模型。"
        assertEquals(
            LiveAsrUpdate.Text(whole, ""),
            p.read("""{"sentences": [{"text": "$whole", "start": 0, "end": 17800}], "partial": "", "partial_start_ms": 18000, "duration_ms": 18500, "is_final": false}"""),
        )
        assertEquals(
            LiveAsrUpdate.Text(whole, "第二段"),
            p.read("""{"sentences": [{"text": "$whole", "start": 0, "end": 17800}], "partial": "第二段", "partial_start_ms": 19000, "duration_ms": 20000, "is_final": false}"""),
        )
    }

    // Released while dropped-out characters are kept: the final result uses only the sentences the server re-decoded for the whole stretch, without joining the kept part
    @Test fun finalIgnoresCarriedText() {
        val p = FunAsrProtocol()
        p.read("""{"sentences": [], "partial": "今天我们来聊一聊", "partial_start_ms": 0, "duration_ms": 15000, "is_final": false}""")
        assertEquals(
            LiveAsrUpdate.Text("今天", "我们来聊一聊语音"),
            p.read("""{"sentences": [], "partial": "我们来聊一聊语音", "partial_start_ms": 1000, "duration_ms": 16000, "is_final": false}"""),
        )
        assertEquals(
            LiveAsrUpdate.Text("今天我们来聊一聊语音识别。", ""),
            p.read("""{"sentences": [{"text": "今天我们来聊一聊语音识别。", "start": 0, "end": 16500}], "partial": "", "partial_start_ms": 0, "duration_ms": 16500, "is_final": true}"""),
        )
        assertEquals(LiveAsrUpdate.Ended("今天我们来聊一聊语音识别。"), p.read("""{"event": "stopped"}"""))
    }

    // The window moved but this part is empty (no speech at this moment): the kept characters remain, with nothing after them
    @Test fun emptyPartialKeepsCarriedText() {
        val p = FunAsrProtocol()
        p.read("""{"sentences": [], "partial": "今天我们来聊一聊", "partial_start_ms": 0, "duration_ms": 15000, "is_final": false}""")
        p.read("""{"sentences": [], "partial": "我们来聊一聊语音", "partial_start_ms": 1000, "duration_ms": 16000, "is_final": false}""")
        assertEquals(
            LiveAsrUpdate.Text("今天", ""),
            p.read("""{"sentences": [], "partial": "", "partial_start_ms": 16500, "duration_ms": 16500, "is_final": false}"""),
        )
    }

    // All responses of a real service to 40+ seconds of speech without a pause (audio recorded on a phone): until the server settles this stretch, every preview with punctuation removed is a prefix of the final text -
    // no characters repeated at the seams, and no misdecoded characters at the window start; once it is settled, both it and the final text use only the server's sentences
    @Test fun recordedLongUtterancePreviewNeverStraysFromTheFinalText() {
        val lines = FunAsrProtocolTest::class.java.getResource("/voice/funasr-long-utterance.jsonl")!!.readText().trim().lines()
        fun letters(text: String) = text.filter(Char::isLetterOrDigit).lowercase()
        val final = (FunAsrProtocol().read(lines.last()) as LiveAsrUpdate.Text).stable
        val p = FunAsrProtocol()
        var stitched = 0
        for (line in lines.dropLast(1)) {
            val locked = "\"sentences\": []" !in line
            val text = p.read(line) as LiveAsrUpdate.Text
            if (locked) { assertTrue(text.stable, final.startsWith(text.stable.take(20))); continue }
            if (text.stable.isEmpty()) continue
            stitched++
            assertTrue("${text.stable}|${text.tail}", letters(final).startsWith(letters(text.stable + text.tail)))
        }
        assertEquals(18, stitched)
        assertEquals(LiveAsrUpdate.Text(final, ""), p.read(lines.last()))
        assertEquals(LiveAsrUpdate.Ended(final), p.read("""{"event": "stopped"}"""))
    }

    // The "Deployment guide" on the settings page opens this doc in the repository: if the doc moves, change this too
    @Test fun deployGuidePointsAtADocInThisRepo() {
        val path = FunAsrProtocol.DEPLOY_GUIDE.substringAfter("/blob/main/", "")
        assertTrue(path, path.isNotEmpty() && java.io.File("..", path).isFile)
    }

    // When no audio was sent (or it was too short) the server gives no final result and replies stopped directly: treat it as not caught
    @Test fun stoppedWithoutFinalIsEmpty() {
        assertEquals(LiveAsrUpdate.Ended(""), FunAsrProtocol().read("""{"event": "stopped"}"""))
    }

    @Test fun acknowledgementsDoNotChangeText() {
        val p = FunAsrProtocol()
        assertEquals(LiveAsrUpdate.None, p.read("""{"event": "hotwords_set", "hotwords": ["Mika"]}"""))
        assertEquals(LiveAsrUpdate.None, p.read("""{"event": "language_set", "language": "中文"}"""))
    }

    @Test fun latinSentencesAreJoinedWithASpace() {
        val p = FunAsrProtocol()
        val update = p.read("""{"sentences": [{"text": "Open WeChat"}, {"text": "and send a message"}], "partial": "", "is_final": true}""")
        assertEquals(LiveAsrUpdate.Text("Open WeChat and send a message", ""), update)
    }

    @Test fun addressesAreNormalized() {
        assertEquals("ws://192.168.1.10:10095", FunAsrProtocol.normalize("192.168.1.10"))
        assertEquals("ws://192.168.1.10:10095", FunAsrProtocol.normalize(" 192.168.1.10:10095 "))
        assertEquals("ws://asr.lan", FunAsrProtocol.normalize("ws://asr.lan/"))
        assertEquals("ws://asr.lan:8080/asr", FunAsrProtocol.normalize("http://asr.lan:8080/asr/"))
        assertEquals("wss://asr.example.com/ws?room=1", FunAsrProtocol.normalize("https://asr.example.com/ws?room=1"))
        assertEquals("ws://[fd00::5]:10095", FunAsrProtocol.normalize("ws://[fd00::5]:10095"))
        // Normalizing an already normalized address again leaves it unchanged
        for (url in listOf("ws://192.168.1.10:10095", "wss://asr.example.com/ws?room=1", "ws://[fd00::5]:10095")) {
            assertEquals(url, FunAsrProtocol.normalize(url))
        }
    }

    @Test fun badAddressesAreRejected() {
        for (bad in listOf("", "  ", "ftp://host", "ws://", "ws://user:pass@host:10095", "two words", "ws://host:port")) {
            assertNull(bad, FunAsrProtocol.normalize(bad))
        }
    }

    @Test fun hostOfDropsPathAndQuery() {
        assertEquals("192.168.1.10:10095", FunAsrProtocol.hostOf("ws://192.168.1.10:10095"))
        assertEquals("asr.example.com", FunAsrProtocol.hostOf("wss://asr.example.com/ws?token=x"))
    }
}
