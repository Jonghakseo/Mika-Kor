// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.discord

import com.wangzan101.mika.core.cap.discord.DiscordApi
import com.wangzan101.mika.core.cap.discord.DiscordAttachment
import com.wangzan101.mika.core.cap.discord.DiscordMessage
import com.wangzan101.mika.core.cap.discord.DiscordReferencedMessage
import com.wangzan101.mika.core.cap.discord.DiscordUser
import com.wangzan101.mika.core.run.ChannelInput
import com.wangzan101.mika.core.run.ChannelInputSink
import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.core.run.Delivery
import com.wangzan101.mika.core.run.RunDeliveryIds
import com.wangzan101.mika.core.run.SendOutcome
import com.wangzan101.mika.channel.ChannelGroupPolicy
import com.wangzan101.mika.channel.groupPeer
import com.wangzan101.mika.settings.KeyCipher
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class DiscordStoreAndChannelTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @get:Rule
    val texts = com.wangzan101.mika.i18n.ChineseTexts()

    private val passthroughCipher = object : KeyCipher {
        override fun encrypt(plain: ByteArray) = plain
        override fun decrypt(data: ByteArray) = data
    }

    private val owner = DiscordUser("owner1", "alice")
    private val peer = ChannelPeer(DiscordChannel.ID, "owner1", "dm1")

    private fun sampleAccount() = DiscordAccount(
        botToken = "token",
        botUserId = "bot1",
        botUsername = "mika_bot",
        botDisplayName = "Mika",
        applicationId = "app1",
        ownerUserId = "owner1",
        ownerUsername = "alice",
        dmChannelId = "dm1",
        enabled = true,
    )

    private fun images(fail: Boolean) = object : DiscordImages {
        override suspend fun saveIncoming(message: DiscordMessage, peer: ChannelPeer, maxBytes: Long): List<SavedDiscordImage> =
            if (fail) throw IOException("too large") else listOf(SavedDiscordImage("/workspace/inbox/discord_${message.id}.png", 10L))
        override suspend fun verify(peer: ChannelPeer, image: Delivery.Image) = false
        override suspend fun read(peer: ChannelPeer, image: Delivery.Image) = ByteArray(0)
    }

    private class Harness(val store: DiscordStore, val channel: DiscordChannel) {
        val received = mutableListOf<ChannelInput>()
        val notices = mutableListOf<Delivery.Notice>()
    }

    private fun harness(ask: Delivery.Ask? = null, failImages: Boolean = false, asks: (String) -> Delivery.Ask? = { ask }): Harness {
        val store = DiscordStore(tmp.newFolder(), passthroughCipher).apply { saveAccount(sampleAccount()) }
        lateinit var h: Harness
        val channel = DiscordChannel(
            DiscordApi(OkHttpClient()), store, images(failImages), { 1024L }, { "images failed" },
            activeAsk = asks,
            reportImageFailure = { _, notice -> h.notices += notice },
        )
        h = Harness(store, channel)
        channel.start(ChannelInputSink { h.received += it })
        return h
    }

    private fun dm(id: String, text: String, quote: String? = null, image: Boolean = false) = DiscordMessage(
        id = id,
        channelId = "dm1",
        author = owner,
        content = text,
        attachments = if (image) listOf(DiscordAttachment("a$id", "photo.png", 10L, "https://cdn.example/photo.png", contentType = "image/png")) else emptyList(),
        referencedMessage = quote?.let { DiscordReferencedMessage("q$id", it) },
    )

    @Test fun storePersistsAccountUnlockGrantAndDeduplicatesMessages() {
        val dir = tmp.newFolder()
        val store = DiscordStore(dir, passthroughCipher)
        assertNull(store.current())
        assertFalse(store.canUnlock(peer))

        store.saveAccount(sampleAccount())
        assertTrue(store.isOwner("owner1", "dm1"))
        assertFalse(store.isOwner("other", "dm1"))
        assertFalse(store.isOwner("owner1", "other_dm"))

        store.setUnlockAllowed(true)
        assertTrue(store.canUnlock(peer))
        assertFalse(store.canUnlock(ChannelPeer(DiscordChannel.ID, "other", "dm1")))
        assertFalse(store.canUnlock(ChannelPeer("wechat", "owner1", "dm1")))

        assertNotNull(store.journal("m1", peer, "hello"))
        assertNull(store.journal("m1", peer, "hello"))
        store.acknowledge("m1")
        assertTrue(store.hasMessage("m1"))

        val reloaded = DiscordStore(dir, passthroughCipher)
        assertNotNull(reloaded.current())
        assertTrue(reloaded.canUnlock(peer))
        assertTrue(reloaded.hasMessage("m1"))

        // After receiving is turned off, no more unlocking
        reloaded.setEnabled(false)
        assertFalse(reloaded.canUnlock(peer))
    }

    @Test fun channelFiltersNonOwnerAndRoutesQuotedAndStopMessages() = runTest {
        val h = harness()
        h.channel.handleIncoming(DiscordMessage("m1", "dm1", null, DiscordUser("stranger", "bob"), "hello"))
        h.channel.handleIncoming(DiscordMessage("m2", "dm1", "guild1", owner, "hello"))
        h.channel.handleIncoming(dm("m3", "!pair ABC123"))
        assertTrue(h.received.isEmpty())

        h.channel.handleIncoming(dm("m4", "summarize this", quote = "old text"))
        h.channel.handleIncoming(dm("m4", "summarize this"))
        h.channel.handleIncoming(dm("m5", "/stop"))

        assertEquals(2, h.received.size)
        assertEquals("> old text\n\nsummarize this", (h.received[0] as ChannelInput.Text).text)
        assertEquals("/stop", (h.received[1] as ChannelInput.Text).text)
    }

    /** While a task waits for an answer, replies in DMs must carry the question ID for the gateway to treat them as the answer; a "stop" without a quote does not carry it and stops the whole thread. */
    @Test fun replyWhileAskIsOpenCarriesAskIdExceptBareStop() = runTest {
        val h = harness(ask = Delivery.Ask("d1", "dm1", "ask-1", Delivery.Ask.Kind.Input, "Which one?"))
        h.channel.handleIncoming(dm("m1", "the blue one"))
        h.channel.handleIncoming(dm("m2", "stop"))
        h.channel.handleIncoming(dm("m3", "stop", quote = "Which one?"))
        h.channel.handleIncoming(dm("m4", "this", image = true))

        val texts = h.received.map { it as ChannelInput.Text }
        assertEquals(listOf("ask-1", null, "ask-1", "ask-1"), texts.map { it.replyToAskId })
        assertEquals(listOf(false, false, false, true), texts.map { it.requireMatchingAsk })
    }

    @Test fun confirmAskIsNotAnsweredByChat() = runTest {
        val h = harness(ask = Delivery.Ask("d1", "dm1", "ask-1", Delivery.Ask.Kind.Confirm, "Pay?"))
        h.channel.handleIncoming(dm("m1", "yes"))
        assertNull((h.received.single() as ChannelInput.Text).replyToAskId)
    }

    /** Images could not be received: only send back one notice and acknowledge; do not start a task treating the notice as the user's words. */
    @Test fun imageFailureSendsNoticeAndNeverStartsTask() = runTest {
        val h = harness(failImages = true)
        h.channel.handleIncoming(dm("m1", "look at this", image = true))

        assertTrue(h.received.isEmpty())
        assertEquals("images failed", h.notices.single().text)
        assertTrue(h.store.hasMessage("m1"))
        assertTrue(h.store.pending().isEmpty())
    }

    /** Messages such as files or voice that cannot be received: reply that they are not supported and start no task; the same when text is included (it must not start running and drop the attachment). */
    @Test fun unsupportedAttachmentSendsNoticeAndNeverStartsTask() = runTest {
        val h = harness()
        val file = DiscordAttachment("f1", "report.pdf", 10L, "https://cdn.example/report.pdf", contentType = "application/pdf")
        h.channel.handleIncoming(dm("m1", "summarize this").copy(attachments = listOf(file)))

        assertTrue(h.received.isEmpty())
        assertEquals("这类消息暂不支持，请发文字或图片。", h.notices.single().text)
        assertTrue(h.store.pending().isEmpty())
    }

    @Test fun unacknowledgedMessagesAreReplayedAfterReconnect() = runTest {
        val h = harness()
        h.channel.handleIncoming(dm("m1", "first"))
        h.channel.replayPending()
        assertEquals(listOf("m1", "m1"), h.received.map { (it as ChannelInput.Text).messageId })

        h.channel.acknowledge("m1")
        h.channel.replayPending()
        assertEquals(2, h.received.size)
    }

    @Test fun resultGoesOutAsNewMessageAndDeletesItsRunsPlaceholder() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val store = DiscordStore(tmp.newFolder(), passthroughCipher).apply { saveAccount(sampleAccount()) }
            val channel = DiscordChannel(
                DiscordApi(OkHttpClient(), baseUrl = server.url("/api/v10").toString().trimEnd('/')),
                store, images(false), { 1024L }, { "images failed" },
            )
            server.enqueue(MockResponse().setBody("""{"id":"m1","channel_id":"dm1"}"""))
            server.enqueue(MockResponse().setBody("""{"id":"m2","channel_id":"dm1"}"""))
            channel.send(peer, Delivery.Notice(RunDeliveryIds.accepted("run-1"), peer.threadId, "Mika is thinking…"))
            channel.send(peer, Delivery.Notice(RunDeliveryIds.accepted("run-2"), peer.threadId, "Mika is thinking…"))
            server.takeRequest(); server.takeRequest()

            server.enqueue(MockResponse().setBody("""{"id":"m3","channel_id":"dm1"}"""))
            server.enqueue(MockResponse().setResponseCode(204))
            assertEquals(SendOutcome.Delivered, channel.send(peer, Delivery.Result(RunDeliveryIds.result("run-1"), peer.threadId, "All done")))

            val result = server.takeRequest()
            assertEquals("POST", result.method)
            assertTrue(result.body.readUtf8().contains("All done"))
            val delete = server.takeRequest()
            assertEquals("DELETE", delete.method)
            assertEquals("/api/v10/channels/dm1/messages/m1", delete.path)
        } finally {
            server.shutdown()
        }
    }

    @Test fun reconnectCatchesUpOwnerMessagesAfterTheLastOneSeen() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val store = DiscordStore(tmp.newFolder(), passthroughCipher).apply { saveAccount(sampleAccount()) }
            val received = mutableListOf<ChannelInput>()
            val channel = DiscordChannel(
                DiscordApi(OkHttpClient(), baseUrl = server.url("/api/v10").toString().trimEnd('/')),
                store, images(false), { 1024L }, { "images failed" },
            )
            channel.start(ChannelInputSink { received += it })
            channel.handleIncoming(dm("1000", "seen live"))
            channel.acknowledge("1000")
            store.groups.set(ChannelGroupPolicy(allowGroupMentions = true))
            channel.handleIncoming(guild("1004", owner, "<@bot1> another task"))
            channel.acknowledge("1004")
            received.clear()
            // The API returns newest to oldest; neither the bot's own messages nor other people's are accepted
            server.enqueue(MockResponse().setBody("""[
                {"id":"1003","channel_id":"dm1","author":{"id":"bot1","username":"mika","bot":true},"content":"reply"},
                {"id":"1002","channel_id":"dm1","author":{"id":"owner1","username":"alice"},"content":"second"},
                {"id":"999","channel_id":"dm1","author":{"id":"owner1","username":"alice"},"content":"old"},
                {"id":"1001","channel_id":"dm1","author":{"id":"owner1","username":"alice"},"content":"first"}
            ]"""))

            channel.catchUp()

            assertTrue(server.takeRequest().path!!.startsWith("/api/v10/channels/dm1/messages?after=1000"))
            assertEquals(listOf("1001", "1002"), received.map { (it as ChannelInput.Text).messageId })
        } finally {
            server.shutdown()
        }
    }

    @Test fun freshBindingDoesNotReplayHistory() = runTest {
        val h = harness()
        h.channel.catchUp()
        assertTrue(h.received.isEmpty())
    }

    private val stranger = DiscordUser("stranger", "bob")

    private fun guild(id: String, author: DiscordUser, text: String, image: Boolean = false) =
        dm(id, text, image = image).copy(channelId = "chan1", guildId = "guild1", author = author)

    @Test fun guildMessagesAreIgnoredAndNotSavedWhileTogglesAreOff() = runTest {
        val h = harness()
        h.channel.handleIncoming(guild("g1", owner, "<@bot1> check battery"))
        assertTrue(h.received.isEmpty())
        assertFalse(h.store.hasMessage("g1"))

        // Once enabled, group messages without an @ are still not recorded
        h.store.groups.set(ChannelGroupPolicy(allowGroupMentions = true))
        h.channel.handleIncoming(guild("g2", owner, "just chatting"))
        assertTrue(h.received.isEmpty())
        assertFalse(h.store.hasMessage("g2"))
    }

    /** One conversation thread per person in a group: while the owner's task waits for an answer, other people's messages are not taken as the answer, and another person saying "stop" only stops their own thread. */
    @Test fun guildMentionsAreKeyedPerSenderSoStrangersCannotAnswerOrStopOwnersTask() = runTest {
        val ownerThread = groupPeer(DiscordChannel.ID, "owner1", "chan1").threadId
        val ask = Delivery.Ask("d1", ownerThread, "ask-1", Delivery.Ask.Kind.Input, "Which one?")
        val h = harness(asks = { thread -> ask.takeIf { thread == ownerThread } })
        h.store.groups.set(ChannelGroupPolicy(allowGroupMentions = true, allowAnyone = true))

        h.channel.handleIncoming(guild("g1", stranger, "<@bot1> the second one"))
        h.channel.handleIncoming(guild("g2", stranger, "<@!bot1> /stop"))
        h.channel.handleIncoming(guild("g3", owner, "<@bot1> the first one"))

        val (a, b, c) = h.received.map { it as ChannelInput.Text }
        assertEquals("the second one", a.text)
        assertNull(a.replyToAskId)
        assertEquals("/stop", b.text)
        assertTrue(a.peer.threadId == b.peer.threadId && a.peer.threadId != ownerThread)
        assertEquals(ownerThread, c.peer.threadId)
        assertEquals("ask-1", c.replyToAskId)
        assertTrue(h.received.all { it.peer.group == "chan1" })
    }

    @Test fun ownerOnlyModeIgnoresOthersAndImageOnlyMentionStillCounts() = runTest {
        val h = harness()
        h.store.groups.set(ChannelGroupPolicy(allowGroupMentions = true))
        h.channel.handleIncoming(guild("g1", stranger, "<@bot1> hi"))
        h.channel.handleIncoming(guild("g2", owner, "<@bot1>"))
        assertTrue(h.received.isEmpty())

        h.channel.handleIncoming(guild("g3", owner, "<@bot1>", image = true))
        assertEquals(1, h.received.size)
        assertTrue((h.received[0] as ChannelInput.Text).text.contains("/workspace/inbox/discord_g3.png"))
    }

    @Test fun groupRepliesGoToTheGuildChannel() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val store = DiscordStore(tmp.newFolder(), passthroughCipher).apply { saveAccount(sampleAccount()) }
            val channel = DiscordChannel(
                DiscordApi(OkHttpClient(), baseUrl = server.url("/api/v10").toString().trimEnd('/')),
                store, images(false), { 1024L }, { "images failed" },
            )
            store.groups.set(ChannelGroupPolicy(allowGroupMentions = true, allowAnyone = true))
            val peer = groupPeer(DiscordChannel.ID, "stranger", "chan1")
            server.enqueue(MockResponse().setBody("""{"id":"m1","channel_id":"chan1"}"""))
            assertEquals(SendOutcome.Delivered, channel.send(peer, Delivery.Result(RunDeliveryIds.result("run-1"), peer.threadId, "Hello")))
            assertEquals("/api/v10/channels/chan1/messages", server.takeRequest().path)
        } finally {
            server.shutdown()
        }
    }

    /** In a channel, that turn's image results quote the @Mika message just like the text; in a DM there is no source to quote, so none is included. */
    @Test fun anotherMentionDoesNotRetargetEarlierTextOrImage() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val store = DiscordStore(tmp.newFolder(), passthroughCipher).apply { saveAccount(sampleAccount()) }
            store.groups.set(ChannelGroupPolicy(allowGroupMentions = true))
            val sent = object : DiscordImages {
                override suspend fun saveIncoming(message: DiscordMessage, peer: ChannelPeer, maxBytes: Long): List<SavedDiscordImage> = emptyList()
                override suspend fun verify(peer: ChannelPeer, image: Delivery.Image) = true
                override suspend fun read(peer: ChannelPeer, image: Delivery.Image) = byteArrayOf(1, 2, 3)
            }
            val channel = DiscordChannel(
                DiscordApi(OkHttpClient(), baseUrl = server.url("/api/v10").toString().trimEnd('/')),
                store, sent, { 1024L }, { "images failed" },
            )
            val received = mutableListOf<ChannelInput>()
            channel.start(ChannelInputSink { received += it })
            channel.handleIncoming(guild("g9", owner, "<@bot1> 画只猫"))
            val inGuild = received.single().peer
            channel.handleIncoming(guild("g10", owner, "<@bot1> another task"))
            assertEquals(inGuild.threadId, received.last().peer.threadId)
            server.enqueue(MockResponse().setBody("""{"id":"m1","channel_id":"chan1"}"""))
            assertEquals(SendOutcome.Delivered, channel.send(inGuild, Delivery.Result("result:first", inGuild.threadId, "First result")))
            val reply = server.takeRequest().body.readUtf8()
            assertTrue(reply, reply.contains("\"message_id\":\"g9\""))
            val image = Delivery.Image(RunDeliveryIds.result("run-1"), inGuild.threadId, "/workspace/out/cat.png", "cat.png", 3)
            repeat(2) { server.enqueue(MockResponse().setBody("""{"id":"m2","channel_id":"chan1"}""")) }

            assertEquals(SendOutcome.Delivered, channel.send(inGuild, image))
            val quoted = server.takeRequest().body.readUtf8()
            assertTrue(quoted, quoted.contains("\"message_reference\":{\"message_id\":\"g9\",\"fail_if_not_exists\":false}"))
            assertEquals(SendOutcome.Delivered, channel.send(peer, image.copy(threadId = peer.threadId)))
            assertFalse(server.takeRequest().body.readUtf8().contains("message_reference"))
        } finally {
            server.shutdown()
        }
    }
}
