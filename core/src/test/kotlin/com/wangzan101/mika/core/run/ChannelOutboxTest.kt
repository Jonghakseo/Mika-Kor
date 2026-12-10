// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.run

import com.wangzan101.mika.core.action.ConfirmChoice
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class ChannelOutboxTest {
    private val peer = ChannelPeer("fake", "owner-peer", "thread")

    private class FakeChannel(override val confirms: Boolean = true) : Channel {
        override val id = "fake"
        val sent = mutableListOf<Delivery>()
        val acknowledged = mutableListOf<String>()
        var outcome = SendOutcome.Delivered
        var alive = true
        private var sink: ChannelInputSink? = null
        override fun isAlive(peer: ChannelPeer) = alive
        override fun start(sink: ChannelInputSink): AutoCloseable { this.sink = sink; return AutoCloseable { this.sink = null } }
        override fun acknowledge(messageId: String) { acknowledged += messageId }
        override suspend fun send(peer: ChannelPeer, delivery: Delivery): SendOutcome { sent += delivery; return outcome }
        suspend fun receive(input: ChannelInput) { sink?.receive(input) }
    }

    @Test fun askReplyConfirmAndResultRoundTrip() = runBlocking {
        val channel = FakeChannel()
        val outbox = Outbox()
        val owners = MemoryOwnerIdentity().also { it.bind(peer) }
        var active: Delivery.Ask? = null
        val received = mutableListOf<String>()
        val gateway = ChannelGateway(owners, { active }, object : ChannelGateway.Route {
            override suspend fun newTask(peer: ChannelPeer, messageId: String, text: String) { received += "new:$text" }
            override suspend fun answer(threadId: String, askId: String, text: String): Boolean { received += "answer:$text"; active = null; return true }
            override suspend fun confirm(threadId: String, askId: String, choice: ConfirmChoice): Boolean { received += "confirm:$choice"; active = null; return true }
            override suspend fun stop(runId: RunId) { received += "stop" }
            override suspend fun cancelAsk(threadId: String) { received += "cancelAsk"; active = null }
            override suspend fun paused(peer: ChannelPeer, messageId: String): Unit = error("not paused")
        })
        gateway.start(channel)
        val input = Delivery.Ask("d1", "thread", "a1", Delivery.Ask.Kind.Input, "which?")
        active = input
        assertEquals(DeliveryState.Delivered, outbox.deliver(channel, peer, input).state)
        channel.receive(ChannelInput.Text(peer, "m1", "A", replyToAskId = "a1"))
        val confirm = Delivery.Ask("d2", "thread", "a2", Delivery.Ask.Kind.Confirm, "order?")
        active = confirm
        outbox.deliver(channel, peer, confirm)
        channel.receive(ChannelInput.Confirm(peer, "a2", ConfirmChoice.Once))
        outbox.deliver(channel, peer, Delivery.Result("d3", "thread", "done"))
        assertEquals(listOf("answer:A", "confirm:Once"), received)
        assertEquals(listOf("m1"), channel.acknowledged)
        assertEquals(listOf(input, confirm, Delivery.Result("d3", "thread", "done")), channel.sent)
        assertEquals(DeliveryState.Delivered, outbox.deliver(channel, peer, input).state)
        assertEquals(3, channel.sent.size)
    }

    @Test fun ownerAndChannelRulesBlockUntrustedApproval() = runBlocking {
        val channel = FakeChannel(confirms = false)
        val payment = Delivery.Ask("d", "thread", "a", Delivery.Ask.Kind.Confirm, "payment?")
        val events = mutableListOf<String>()
        val gateway = ChannelGateway(MemoryOwnerIdentity().also { it.bind(peer) }, { payment }, object : ChannelGateway.Route {
            override suspend fun newTask(peer: ChannelPeer, messageId: String, text: String) { events += "new" }
            override suspend fun answer(threadId: String, askId: String, text: String) = true
            override suspend fun confirm(threadId: String, askId: String, choice: ConfirmChoice): Boolean { events += "confirm"; return true }
            override suspend fun stop(runId: RunId) = Unit
            override suspend fun cancelAsk(threadId: String) = Unit
            override suspend fun paused(peer: ChannelPeer, messageId: String): Unit = error("not paused")
        })
        gateway.start(channel)
        channel.receive(ChannelInput.Confirm(peer, "a", ConfirmChoice.Once))
        channel.receive(ChannelInput.Confirm(peer.copy(peerId = "stranger"), "a", ConfirmChoice.Once))
        assertEquals(emptyList<String>(), events)
    }

    @Test fun unmarkedTextStartsNewTaskEvenWhileAskIsActive() = runBlocking {
        val channel = FakeChannel()
        val ask = Delivery.Ask("d", "thread", "a1", Delivery.Ask.Kind.Input, "which?")
        val events = mutableListOf<String>()
        val gateway = ChannelGateway(MemoryOwnerIdentity().also { it.bind(peer) }, { ask }, object : ChannelGateway.Route {
            override suspend fun newTask(peer: ChannelPeer, messageId: String, text: String) { events += "new:$text" }
            override suspend fun answer(threadId: String, askId: String, text: String): Boolean { events += "answer:$text"; return true }
            override suspend fun confirm(threadId: String, askId: String, choice: ConfirmChoice) = false
            override suspend fun stop(runId: RunId) = Unit
            override suspend fun cancelAsk(threadId: String) { events += "cancelAsk" }
            override suspend fun paused(peer: ChannelPeer, messageId: String): Unit = error("not paused")
        })
        gateway.start(channel)

        channel.receive(ChannelInput.Text(peer, "m-new", "a different task"))
        channel.receive(ChannelInput.Text(peer, "m-old", "another task", replyToAskId = "old-ask"))

        assertEquals(listOf("cancelAsk", "new:a different task", "cancelAsk", "new:another task"), events)
        assertEquals(emptyList<String>(), channel.acknowledged)
    }

    @Test fun rejectedAnswerStaysUnacknowledgedForRedelivery() = runBlocking {
        val channel = FakeChannel()
        val ask = Delivery.Ask("d", "thread", "a1", Delivery.Ask.Kind.Input, "which?")
        var answerCalls = 0
        val gateway = ChannelGateway(MemoryOwnerIdentity().also { it.bind(peer) }, { ask }, object : ChannelGateway.Route {
            override suspend fun newTask(peer: ChannelPeer, messageId: String, text: String) = Unit
            override suspend fun answer(threadId: String, askId: String, text: String): Boolean { answerCalls++; return false }
            override suspend fun confirm(threadId: String, askId: String, choice: ConfirmChoice) = false
            override suspend fun stop(runId: RunId) = Unit
            override suspend fun cancelAsk(threadId: String) = Unit
            override suspend fun paused(peer: ChannelPeer, messageId: String): Unit = error("not paused")
        })
        gateway.start(channel)

        channel.receive(ChannelInput.Text(peer, "m1", "A", replyToAskId = "a1"))

        assertEquals(1, answerCalls)
        assertEquals(emptyList<String>(), channel.acknowledged)
    }

    @Test fun newMessageWhilePausedGetsPausedReplyAndIsNotQueuedForResume() = runBlocking {
        val channel = FakeChannel()
        val outbox = Outbox()
        var paused = true
        val events = mutableListOf<String>()
        val gateway = ChannelGateway(MemoryOwnerIdentity().also { it.bind(peer) }, { null }, object : ChannelGateway.Route {
            override suspend fun newTask(peer: ChannelPeer, messageId: String, text: String) { events += "new:$text" }
            override suspend fun answer(threadId: String, askId: String, text: String) = false
            override suspend fun confirm(threadId: String, askId: String, choice: ConfirmChoice) = false
            override suspend fun stop(runId: RunId) = Unit
            override suspend fun cancelAsk(threadId: String) = Unit
            override suspend fun paused(peer: ChannelPeer, messageId: String) {
                events += "paused:$messageId"
                outbox.deliver(channel, peer, Delivery.Notice("paused:$messageId", peer.threadId, "Mika is paused"))
            }
        }, paused = PauseFlag { paused })
        gateway.start(channel)

        channel.receive(ChannelInput.Text(peer, "m1", "order lunch"))
        // Acknowledged: the channel won't keep this one for redelivery, so no task starts automatically after resuming
        assertEquals(listOf("m1"), channel.acknowledged)
        assertEquals(listOf<Delivery>(Delivery.Notice("paused:m1", "thread", "Mika is paused")), channel.sent)

        paused = false
        channel.receive(ChannelInput.Text(peer, "m2", "check weather"))
        assertEquals(listOf("paused:m1", "new:check weather"), events)
    }

    @Test fun pausedMessageIsAcknowledgedEvenWhenThePausedReplyFails() = runBlocking {
        val channel = FakeChannel()
        val gateway = ChannelGateway(MemoryOwnerIdentity().also { it.bind(peer) }, { null }, object : ChannelGateway.Route {
            override suspend fun newTask(peer: ChannelPeer, messageId: String, text: String): Unit = error("must not start while paused")
            override suspend fun answer(threadId: String, askId: String, text: String) = false
            override suspend fun confirm(threadId: String, askId: String, choice: ConfirmChoice) = false
            override suspend fun stop(runId: RunId) = Unit
            override suspend fun cancelAsk(threadId: String) = Unit
            override suspend fun paused(peer: ChannelPeer, messageId: String): Unit = error("reply could not be recorded")
        }, paused = PauseFlag { true })
        gateway.start(channel)

        // The reply is best-effort only: it is acknowledged even if it can't be sent, the channel doesn't redeliver, and nothing runs by itself after resuming
        channel.receive(ChannelInput.Text(peer, "m1", "order lunch"))
        assertEquals(listOf("m1"), channel.acknowledged)
    }

    /** #861: when an earlier task is stuck waiting for someone to handle it on the phone, the owner sending "停止" (stop) must stop this conversation's task instead of queueing another task. */
    @Test fun stopCommandStopsThreadInsteadOfQueueingANewTask() = runBlocking {
        val channel = FakeChannel()
        val events = mutableListOf<String>()
        var ask: Delivery.Ask? = Delivery.Ask("ask-1", "thread", "a1", Delivery.Ask.Kind.Input, "Which account?")
        val gateway = ChannelGateway(MemoryOwnerIdentity().also { it.bind(peer) }, { ask }, object : ChannelGateway.Route {
            override suspend fun newTask(peer: ChannelPeer, messageId: String, text: String) { events += "new:$text" }
            override suspend fun answer(threadId: String, askId: String, text: String) = true.also { events += "answer:$text" }
            override suspend fun confirm(threadId: String, askId: String, choice: ConfirmChoice) = false
            override suspend fun stop(runId: RunId) = Unit
            override suspend fun cancelAsk(threadId: String) { events += "cancelAsk" }
            override suspend fun paused(peer: ChannelPeer, messageId: String) = Unit
            override suspend fun stopThread(peer: ChannelPeer, messageId: String, text: String) { events += "stop:${peer.threadId}" }
        })
        gateway.start(channel)

        channel.receive(ChannelInput.Text(peer, "m1", " 停止 "))
        channel.receive(ChannelInput.Text(peer, "m2", "/STOP"))
        assertEquals(listOf("stop:thread", "stop:thread"), events)
        assertEquals(listOf("m1", "m2"), channel.acknowledged)

        // An explicit reply to Mika's question is still an answer; an ordinary message with "停止" (stop) inside a sentence starts a task as usual
        events.clear()
        channel.receive(ChannelInput.Text(peer, "m3", "停止", replyToAskId = "a1"))
        ask = null
        channel.receive(ChannelInput.Text(peer, "m4", "停止播放音乐"))
        assertEquals(listOf("answer:停止", "new:停止播放音乐"), events)
    }

    @Test fun stopCommandFromSomeoneElseIsIgnored() = runBlocking {
        val channel = FakeChannel()
        val events = mutableListOf<String>()
        val gateway = ChannelGateway(MemoryOwnerIdentity().also { it.bind(peer) }, { null }, object : ChannelGateway.Route {
            override suspend fun newTask(peer: ChannelPeer, messageId: String, text: String) { events += "new" }
            override suspend fun answer(threadId: String, askId: String, text: String) = false
            override suspend fun confirm(threadId: String, askId: String, choice: ConfirmChoice) = false
            override suspend fun stop(runId: RunId) = Unit
            override suspend fun cancelAsk(threadId: String) = Unit
            override suspend fun paused(peer: ChannelPeer, messageId: String) = Unit
            override suspend fun stopThread(peer: ChannelPeer, messageId: String, text: String) { events += "stop" }
        })
        gateway.start(channel)
        channel.receive(ChannelInput.Text(ChannelPeer("fake", "stranger", "thread"), "m1", "停止"))
        assertEquals(emptyList<String>(), events)
    }

    @Test fun stopWordsAreExactCommandsOnly() {
        listOf("停止", "停止任务", "取消任务", "全部停止", "stop", "/stop", "/停止", "Stop ").forEach {
            assertEquals(it, true, ChannelCommands.isStop(it))
        }
        listOf("取消", "停", "停止播放", "please stop the music", "").forEach {
            assertEquals(it, false, ChannelCommands.isStop(it))
        }
    }

    @Test fun koreanStopWordsAreExactCommandsOnly() {
        listOf("중지", "멈춰", "멈춰 줘", "그만", "작업 취소", "전부 중지", "/중지", " 중지 ").forEach {
            assertEquals(it, true, ChannelCommands.isStop(it))
        }
        // 문장 속의 말, 선택지에 답하는 「취소」는 명령이 아니다
        listOf("취소", "음악 중지해 줘", "알람 멈춰 줘", "그만 보내도 돼", "중지하지 마").forEach {
            assertEquals(it, false, ChannelCommands.isStop(it))
        }
    }

    @Test fun uncertainSendIsNeverBlindlyRetried() = runBlocking {
        val channel = FakeChannel().apply { outcome = SendOutcome.Uncertain }
        val outbox = Outbox()
        val result = Delivery.Result("one", "thread", "done")
        assertEquals(DeliveryState.Uncertain, outbox.deliver(channel, peer, result).state)
        assertEquals(DeliveryState.Uncertain, outbox.deliver(channel, peer, result).state)
        assertEquals(1, channel.sent.size)
    }

    @Test fun deadSessionIsNotSentTo() = runBlocking {
        val channel = FakeChannel().apply { alive = false }
        val record = Outbox().deliver(channel, peer, Delivery.Notice("n1", "thread", "hello"))
        assertEquals(DeliveryState.Failed, record.state)
        assertEquals(emptyList<Delivery>(), channel.sent)
    }
}
