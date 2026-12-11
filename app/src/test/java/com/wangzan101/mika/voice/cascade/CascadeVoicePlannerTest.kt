// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice.cascade

import com.wangzan101.mika.calls.VolcRealtimeEvent
import com.wangzan101.mika.core.agent.Turn
import com.wangzan101.mika.core.frontdesk.DeskBrain
import com.wangzan101.mika.core.frontdesk.ReplyContext
import com.wangzan101.mika.voice.Pcm16
import com.wangzan101.mika.voice.SpeechEvent
import com.wangzan101.mika.voice.SpeechSession
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Outgoing persona calls: the planner decides first how to answer each line, and a model reply with the "skip" mark is not spoken. */
@OptIn(ExperimentalCoroutinesApi::class)
class CascadeVoicePlannerTest {
    private class Listen(vararg texts: String) : (FeedRecorder) -> SpeechSession {
        private val queue = ArrayDeque(texts.toList())
        override fun invoke(feed: FeedRecorder): SpeechSession {
            feed.start()
            val text = queue.removeFirstOrNull() ?: ""
            return object : SpeechSession {
                val out = Channel<SpeechEvent>(Channel.UNLIMITED)
                override val events: Flow<SpeechEvent> = out.receiveAsFlow()
                override val live = false
                override fun release() { feed.stop(); out.trySend(SpeechEvent.Final(text)); out.close() }
                override fun cancel() { feed.cancel(); out.close() }
            }
        }
    }

    private class Brain(val answer: String) : DeskBrain {
        val replied = mutableListOf<String>()
        val heard = mutableListOf<String>()
        val remembered = mutableListOf<String>()
        override suspend fun reply(userText: String, ctx: ReplyContext) { replied += userText; ctx.say(answer) }
        override suspend fun lateResult(name: String, result: JsonObject, ctx: ReplyContext) {}
        override suspend fun notice(text: String, ctx: ReplyContext) {}
        override fun remember(assistantText: String) { remembered += assistantText }
        override fun heard(userText: String) { heard += userText }
        override fun seed(prior: List<Turn>) {}
    }

    private class Planner(val decision: PlannedTurn) : TurnPlanner {
        val said = mutableListOf<String>()
        val prepared = mutableListOf<String>()
        override fun bind(prepare: (String) -> Unit) { prepare("준비한 말입니다."); prepared += "준비한 말입니다." }
        override suspend fun turn(heard: String) = decision
        override fun said(text: String) { said += text }
        override fun close() {}
    }

    private val synthesized = mutableListOf<String>()

    private fun TestScope.session(brain: DeskBrain, listen: Listen, planner: TurnPlanner? = null, marks: List<String> = emptyList()):
        Pair<CascadeVoiceSession, MutableList<VolcRealtimeEvent>> {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val session = CascadeVoiceSession(
            brain = brain, listen = listen,
            speak = { synthesized += it; CascadeVoiceSession.PcmAudioOut(ByteArray(16_000), 16_000) },
            silenceMs = 500, bargeIn = true, dispatcher = dispatcher, clock = { testScheduler.currentTime },
            planner = planner, ignoreMarks = marks,
        )
        val events = mutableListOf<VolcRealtimeEvent>()
        launch(dispatcher) { session.events.collect { events += it } }
        return session to events
    }

    private fun CascadeVoiceSession.talk() {
        val pcm = Pcm16.toBytes(tone(400)) + ByteArray(16 * 2 * 700)
        pcm.toList().chunked(640).forEach { sendPcm16(it.toByteArray()) }
    }

    private fun List<VolcRealtimeEvent>.spoken() = filterIsInstance<VolcRealtimeEvent.AssistantTranscript>().joinToString("") { it.delta }

    @Test
    fun `a prepared line is spoken without asking the model and both sides are remembered`() = runTest {
        val brain = Brain("모델의 말입니다.")
        val planner = Planner(PlannedTurn.Say("준비한 말입니다."))
        val (session, events) = session(brain, Listen("자리 있어요"), planner)
        advanceUntilIdle()
        assertTrue("준비한 말입니다." in synthesized) // synthesized as soon as it is attached
        session.talk()
        advanceUntilIdle()
        assertEquals("준비한 말입니다.", events.spoken())
        assertEquals(emptyList<String>(), brain.replied)
        assertEquals(listOf("자리 있어요"), brain.heard)
        assertEquals(listOf("준비한 말입니다."), brain.remembered)
        assertEquals(listOf("준비한 말입니다."), planner.said)
        assertEquals(1, synthesized.count { it == "준비한 말입니다." })
        session.close()
    }

    @Test
    fun `a quiet turn says nothing but keeps what was heard`() = runTest {
        val brain = Brain("모델의 말입니다.")
        val (session, events) = session(brain, Listen("네"), Planner(PlannedTurn.Quiet))
        session.talk()
        advanceUntilIdle()
        assertEquals("", events.spoken())
        assertEquals(listOf("네"), brain.heard)
        assertEquals(emptyList<String>(), brain.replied)
        session.close()
    }

    @Test
    fun `a live turn speaks the filler then the model's reply`() = runTest {
        val brain = Brain("일곱 시 반에 자리 있어요.")
        val planner = Planner(PlannedTurn.Live("음, 잠시만요."))
        val (session, events) = session(brain, Listen("몇 시에 자리 있어요?"), planner)
        session.talk()
        advanceUntilIdle()
        assertEquals("음, 잠시만요.일곱 시 반에 자리 있어요.", events.spoken())
        assertEquals(listOf("몇 시에 자리 있어요?"), brain.replied)
        assertEquals(listOf("음, 잠시만요. 일곱 시 반에 자리 있어요."), planner.said)
        session.close()
    }

    @Test
    fun `a reply that starts with the ignore mark is not spoken`() = runTest {
        val (session, events) = session(Brain("[무시]"), Listen("엄마 TV 소리 좀 줄여 줘"), marks = listOf("[무시]", "【무시】"))
        session.talk()
        advanceUntilIdle()
        assertEquals("", events.spoken())
        session.close()
    }

    @Test
    fun `replies that only look like the mark at first are still spoken`() = runTest {
        val (session, events) = session(Brain("[무] 좋습니다."), Listen("안녕하세요"), marks = listOf("[무시]"))
        session.talk()
        advanceUntilIdle()
        assertEquals("[무] 좋습니다.", events.spoken())
        session.close()
    }
}
