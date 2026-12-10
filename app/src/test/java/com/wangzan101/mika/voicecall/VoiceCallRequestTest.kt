// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voicecall

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Execution safety gate: each of the 5 rules has positive and negative cases, plus cross-turn replay, several offers in the same turn, echo judged by whole sentence, and the ring boundary of the echo window. */
class VoiceCallRequestTest {

    // Rule ①: no transcript for the current turn → Reject
    @Test
    fun offerWithoutTranscriptRejects() {
        val gate = VoiceCallRequest(RingBuffer(10))
        assertEquals(VoiceCallDecision.Reject, gate.offer("c1", "打开微信"))
    }

    // Rule ⑤ positive: match → Accept (the user's whole original sentence, not the normalized result)
    @Test
    fun matchingUtteranceAcceptsWithOriginalTranscript() {
        val gate = VoiceCallRequest(RingBuffer(10))
        gate.onUserTranscript("Open WeChat, please")
        assertEquals(
            VoiceCallDecision.Accept("Open WeChat, please"),
            gate.offer("c1", "open wechat please"),
        )
    }

    // Rule ③ positive: passes if one is a substring of the other after normalizing punctuation/whitespace/case (CJK punctuation counts too)
    @Test
    fun punctuationWhitespaceAndCaseAreNormalized() {
        val gate = VoiceCallRequest(RingBuffer(10))
        gate.onUserTranscript("你好,世界!")
        assertEquals(VoiceCallDecision.Accept("你好,世界!"), gate.offer("c1", "你好 世界"))
    }

    // Rule ③ positive: one-way containment, equal length not required - an utterance that is a fragment of the transcript also passes; what gets executed is the user's complete own words
    @Test
    fun partialOverlapAccepts() {
        val gate = VoiceCallRequest(RingBuffer(10))
        gate.onUserTranscript("帮我打开微信好吗")
        assertEquals(VoiceCallDecision.Accept("帮我打开微信好吗"), gate.offer("c1", "打开微信"))
    }

    // Rule ⑤: the model picking only a fragment can't change what the user meant - a negation can't be cut off; what is handed to the background is always the whole sentence
    @Test
    fun aFragmentCannotDropANegation() {
        val gate = VoiceCallRequest(RingBuffer(10))
        gate.onUserTranscript("千万别帮我给他转账")
        assertEquals(VoiceCallDecision.Accept("千万别帮我给他转账"), gate.offer("c1", "帮我给他转账"))
        assertEquals("千万别帮我给他转账", gate.said("千万别帮我给他转账"))
        assertNull(gate.said("帮我给他转账"))
    }

    // Rule ③ negative: utterance longer than the current turn's transcript - the model added words the user didn't say → Reject, and the transcript is not consumed
    @Test
    fun utteranceLongerThanTranscriptRejectsAndKeepsTranscript() {
        val gate = VoiceCallRequest(RingBuffer(10))
        gate.onUserTranscript("打开微信")
        assertEquals(VoiceCallDecision.Reject, gate.offer("c1", "打开微信再发个红包"))
        assertEquals(VoiceCallDecision.Accept("打开微信"), gate.offer("c2", "打开微信"))
    }

    // Rule ③ negative: no match → Reject and the transcript is not consumed; a later matching offer can still use this transcript
    @Test
    fun mismatchedUtteranceRejectsAndKeepsTranscript() {
        val gate = VoiceCallRequest(RingBuffer(10))
        gate.onUserTranscript("打开微信")
        assertEquals(VoiceCallDecision.Reject, gate.offer("c1", "打开支付宝"))
        assertEquals(VoiceCallDecision.Accept("打开微信"), gate.offer("c2", "打开微信"))
    }

    // Rule ②: a callId that has been offered is void - even if it was rejected last time and the transcript matches this time, a replay is still Reject
    @Test
    fun seenCallIdRejectsEvenWithMatchingTranscript() {
        val gate = VoiceCallRequest(RingBuffer(10))
        gate.onUserTranscript("打开微信")
        assertEquals(VoiceCallDecision.Reject, gate.offer("c1", "打开支付宝"))
        assertEquals(VoiceCallDecision.Reject, gate.offer("c1", "打开微信"))
        // A rejected replay does not consume the transcript; a new callId can still pass normally
        assertEquals(VoiceCallDecision.Accept("打开微信"), gate.offer("c2", "打开微信"))
    }

    // Rule ② across turns: a callId accepted in the previous turn is still Reject when replayed after the new turn's transcript is registered
    @Test
    fun replayedCallIdAcrossTurnsRejects() {
        val gate = VoiceCallRequest(RingBuffer(10))
        gate.onUserTranscript("打开微信")
        assertEquals(VoiceCallDecision.Accept("打开微信"), gate.offer("c1", "打开微信"))
        gate.onUserTranscript("打开支付宝")
        assertEquals(VoiceCallDecision.Reject, gate.offer("c1", "打开支付宝"))
        assertEquals(VoiceCallDecision.Accept("打开支付宝"), gate.offer("c2", "打开支付宝"))
    }

    // Rule ⑤: one sentence can get several things done - the same turn's transcript is not consumed on acceptance, and each call carries its own part of the user's words
    @Test
    fun oneUtteranceAuthorizesSeveralCalls() {
        val gate = VoiceCallRequest(RingBuffer(10))
        gate.onUserTranscript("帮我订晚饭,再叫个车")
        // Each one carries the whole sentence (the user's own words); which part each one handles is explained by the front desk's title and note
        assertEquals(VoiceCallDecision.Accept("帮我订晚饭,再叫个车"), gate.offer("c1", "帮我订晚饭"))
        assertEquals(VoiceCallDecision.Accept("帮我订晚饭,再叫个车"), gate.offer("c2", "再叫个车"))
        assertEquals("帮我订晚饭,再叫个车", gate.said("帮我订晚饭,再叫个车"))
        // Words the user never said are still rejected within the same turn
        assertEquals(VoiceCallDecision.Reject, gate.offer("c3", "顺便转账"))
    }

    // Rule ⑤: when the user speaks in the next turn, the previous turn's transcript is void
    @Test
    fun nextUserTurnExpiresTheTranscript() {
        val gate = VoiceCallRequest(RingBuffer(10))
        gate.onUserTranscript("打开微信")
        assertEquals(VoiceCallDecision.Accept("打开微信"), gate.offer("c1", "打开微信"))
        gate.onUserTurnStart()
        assertEquals(VoiceCallDecision.Reject, gate.offer("c2", "打开微信"))
    }

    // onUserTranscript overwrites each turn, keeping only the latest: an old transcript can no longer be used to pass the check
    @Test
    fun newerTranscriptOverwritesOlder() {
        val gate = VoiceCallRequest(RingBuffer(10))
        gate.onUserTranscript("你好")
        gate.onUserTranscript("打开微信")
        assertEquals(VoiceCallDecision.Reject, gate.offer("c1", "你好"))
        assertEquals(VoiceCallDecision.Accept("打开微信"), gate.offer("c2", "打开微信"))
    }

    // Rule ④ negative: utterance is a substring of assistant content within the echo window → Reject (still counts as echo after punctuation differences are normalized)
    @Test
    fun utteranceInsideEchoWindowRejects() {
        val window = RingBuffer<String>(20)
        val gate = VoiceCallRequest(window)
        window.append("好的,马上帮你打开微信")
        // The assistant's playback is taken by the server VAD as a user transcript and flows back, and the model calls mika_request with it verbatim
        gate.onUserTranscript("马上帮你打开微信")
        assertEquals(VoiceCallDecision.Reject, gate.offer("c1", "马上帮你打开微信"))
    }

    // Rule ④ positive: the echo covers only a small part of this sentence → not echo (the user went on to say something else)
    @Test
    fun echoCoveringOnlyPartOfTheTurnDoesNotBlock() {
        val window = RingBuffer<String>(10)
        val gate = VoiceCallRequest(window)
        window.append("你好")
        gate.onUserTranscript("你好世界")
        assertEquals(VoiceCallDecision.Accept("你好世界"), gate.offer("c1", "你好世界"))
    }

    // Rule ④ positive: the question just read out contains options and the user answers by picking one → not echo
    @Test
    fun answeringWithAnOptionFromTheSpokenQuestionPasses() {
        val window = RingBuffer<String>(ECHO_WINDOW_CAPACITY_CHARS)
        val gate = VoiceCallRequest(window)
        window.append("订日料那件,在问你:七点还是八点?")
        gate.onUserTranscript("七点吧")
        assertEquals(VoiceCallDecision.Accept("七点吧"), gate.offer("c1", "七点"))
        gate.onUserTranscript("七点")
        assertEquals(VoiceCallDecision.Accept("七点"), gate.offer("c2", "七点"))
    }

    // Rule ④ negative: the whole sentence is almost entirely what was just read out (playback flowed back as a user transcript) → Reject, even if only a part is picked
    @Test
    fun aTurnMostlyMadeOfEchoRejectsEvenForAFragment() {
        val window = RingBuffer<String>(ECHO_WINDOW_CAPACITY_CHARS)
        val gate = VoiceCallRequest(window)
        window.append("好的,马上帮你打开微信")
        gate.onUserTranscript("马上帮你打开微信吧")
        assertEquals(VoiceCallDecision.Reject, gate.offer("c1", "打开微信"))
    }

    // Rule ④ positive: the echo window has unrelated content, and the utterance matches the transcript and is not in the window → Accept
    @Test
    fun unrelatedEchoWindowContentDoesNotBlock() {
        val window = RingBuffer<String>(20)
        val gate = VoiceCallRequest(window)
        window.append("今天天气真不错")
        gate.onUserTranscript("打开微信")
        assertEquals(VoiceCallDecision.Accept("打开微信"), gate.offer("c1", "打开微信"))
    }

    // Echo window ring boundary: content that exactly fills the capacity still takes part in echo detection in full
    @Test
    fun echoWindowKeepsFullCapacityContent() {
        val window = RingBuffer<String>(ECHO_WINDOW_CAPACITY_CHARS)
        val gate = VoiceCallRequest(window)
        window.append("甲".repeat(ECHO_WINDOW_CAPACITY_CHARS))
        gate.onUserTranscript("甲甲甲甲")
        assertEquals(VoiceCallDecision.Reject, gate.offer("c1", "甲甲甲甲"))
    }

    // Echo window 500-character ring boundary: beyond capacity the oldest entries are dropped one by one; dropped content no longer counts as echo, retained content still does
    @Test
    fun echoWindowEvictsOldestEntryBeyondCapacity() {
        val window = RingBuffer<String>(ECHO_WINDOW_CAPACITY_CHARS)
        val gate = VoiceCallRequest(window)
        window.append("甲".repeat(ECHO_WINDOW_CAPACITY_CHARS))
        window.append("乙乙乙乙")
        assertEquals(listOf("乙乙乙乙"), window.snapshot())
        gate.onUserTranscript("甲甲甲甲")
        assertEquals(VoiceCallDecision.Accept("甲甲甲甲"), gate.offer("c1", "甲甲甲甲"))
        gate.onUserTranscript("乙乙乙乙")
        assertEquals(VoiceCallDecision.Reject, gate.offer("c2", "乙乙乙乙"))
    }

    // Echo window ring boundary: a single entry over capacity keeps only its most recent tail
    @Test
    fun oversizedEntryKeepsOnlyTail() {
        val window = RingBuffer<String>(ECHO_WINDOW_CAPACITY_CHARS)
        val gate = VoiceCallRequest(window)
        window.append("丙".repeat(100) + "丁".repeat(ECHO_WINDOW_CAPACITY_CHARS))
        assertEquals(listOf("丁".repeat(ECHO_WINDOW_CAPACITY_CHARS)), window.snapshot())
        gate.onUserTranscript("丙丙")
        assertEquals(VoiceCallDecision.Accept("丙丙"), gate.offer("c1", "丙丙"))
        gate.onUserTranscript("丁丁丁丁")
        assertEquals(VoiceCallDecision.Reject, gate.offer("c2", "丁丁丁丁"))
    }

    // Hardening: an utterance that is empty after normalization (punctuation only) is refused for execution - the empty string is a substring of every string and must not pass
    @Test
    fun emptyNormalizedUtteranceRejects() {
        val gate = VoiceCallRequest(RingBuffer(10))
        gate.onUserTranscript("……")
        assertEquals(VoiceCallDecision.Reject, gate.offer("c1", "……"))
    }

    // Cancel only accepts the most recently accepted sentence: after the user says another sentence, the previous one can no longer be used to stop a task
    @Test
    fun cancelOnlyTakesTheLatestAcceptedWords() {
        val gate = VoiceCallRequest(RingBuffer(10))
        gate.onUserTranscript("别订了")
        assertEquals(VoiceCallDecision.Accept("别订了"), gate.offer("c1", "别订了"))
        assertEquals("别订了", gate.saidNow("别订了"))
        gate.onUserTurnStart()
        gate.onUserTranscript("明天天气怎么样")
        assertEquals(VoiceCallDecision.Accept("明天天气怎么样"), gate.offer("c2", "天气"))
        assertEquals("别订了", gate.said("别订了"))
        assertNull(gate.saidNow("别订了"))
    }
    // Rule ③: the realtime model hears audio, so a restatement that changes the written form (digits, dropped words, language variants) still passes; what is handed over is still the whole transcript
    @Test
    fun aParaphraseOfTheTranscriptAccepts() {
        val gate = VoiceCallRequest(RingBuffer(10))
        gate.onUserTranscript("Weck mich morgen um 7 Uhr")
        assertEquals(VoiceCallDecision.Accept("Weck mich morgen um 7 Uhr"), gate.offer("c1", "Weck mich morgen um sieben"))
        gate.onUserTranscript("Schick die Rechnung an Max")
        assertEquals(VoiceCallDecision.Accept("Schick die Rechnung an Max"), gate.offer("c2", "Schick mir die Rechnung an Max"))
        gate.onUserTranscript("帮我把明天早上七点的闹钟取消掉")
        assertEquals(VoiceCallDecision.Accept("帮我把明天早上七点的闹钟取消掉"), gate.offer("c3", "取消明天早上7点的闹钟"))
        // Completely unrelated words are still rejected
        assertEquals(VoiceCallDecision.Reject, gate.offer("c4", "给张三转账五百元"))
    }

    // Rule ① exception: when the server has never returned a transcript (a compatible service without transcription turned on), once the user has spoken, the words the model gives are taken as the user's words, rather than rejecting forever
    @Test
    fun withoutAnyProviderTranscriptionTheModelsWordsAreTheRecord() {
        val gate = VoiceCallRequest(RingBuffer(10))
        assertEquals(VoiceCallDecision.Reject, gate.offer("c1", "打开微信"))
        gate.onUserTurnStart()
        assertEquals(VoiceCallDecision.Accept("打开微信"), gate.offer("c2", "打开微信"))
        assertEquals("打开微信", gate.said("打开微信"))
        // The server has returned a transcription result, which shows it is transcribing: a current turn without a transcript is still rejected as before
        gate.onTranscriptionObserved()
        gate.onUserTurnStart()
        assertEquals(VoiceCallDecision.Reject, gate.offer("c3", "打开微信"))
    }
}
