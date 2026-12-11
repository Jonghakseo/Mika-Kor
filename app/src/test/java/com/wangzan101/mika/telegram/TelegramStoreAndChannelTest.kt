// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.telegram

import com.wangzan101.mika.core.cap.telegram.TelegramAccount
import com.wangzan101.mika.core.cap.telegram.TelegramApi
import com.wangzan101.mika.core.run.ChannelInput
import com.wangzan101.mika.core.run.ChannelInputSink
import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.core.run.Delivery
import com.wangzan101.mika.core.run.RunDeliveryIds
import com.wangzan101.mika.core.run.SendOutcome
import com.wangzan101.mika.channel.ChannelGroupPolicy
import com.wangzan101.mika.settings.KeyCipher
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TelegramStoreAndChannelTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @get:Rule
    val texts = com.wangzan101.mika.i18n.ChineseTexts()

    private lateinit var server: MockWebServer
    private lateinit var store: TelegramStore
    private lateinit var channel: TelegramChannel

    private val passThroughCipher = object : KeyCipher {
        override fun encrypt(plain: ByteArray): ByteArray = plain
        override fun decrypt(cipher: ByteArray): ByteArray = cipher
    }

    private val testAccount = TelegramAccount(
        botToken = "123456:ABCdefGHIjklMNOpqrsTUVwxyz",
        botId = 123456L,
        botUsername = "mika_test_bot",
        botName = "Mika",
        ownerUserId = 777L,
        ownerChatId = 777L,
        ownerUsername = "owner",
        ownerDisplayName = "Owner",
    )

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        store = TelegramStore(tmp.newFolder("tg"), passThroughCipher)
        val api = TelegramApi(OkHttpClient(), baseUrl = server.url("/").toString().trimEnd('/'))
        channel = TelegramChannel(store, api, log = {})
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `unlock grant fails closed across rebind and disable`() {
        store.saveAccount(testAccount)
        store.setEnabled(true)
        val peer = store.messagePeer(testAccount)!!
        assertFalse(store.canUnlock(peer))

        store.setUnlockAllowed(true)
        assertTrue(store.canUnlock(peer))

        // Disabling receiving immediately revokes unlock permission
        store.setEnabled(false)
        assertFalse(store.canUnlock(peer))

        // Re-binding a different owner revokes unlock grant
        store.setEnabled(true)
        store.setUnlockAllowed(true)
        assertTrue(store.canUnlock(peer))
        store.saveAccount(testAccount.copy(ownerUserId = 888L, ownerChatId = 888L))
        assertFalse(store.canUnlock(peer))
    }

    @Test
    fun `channel accepts private owner messages and ignores strangers and groups`() = runBlocking {
        store.saveAccount(testAccount)
        store.setEnabled(true)

        val received = mutableListOf<ChannelInput.Text>()
        val reg = channel.start(object : ChannelInputSink {
            override suspend fun receive(input: ChannelInput) {
                if (input is ChannelInput.Text) received += input
            }
        })

        server.enqueue(
            MockResponse().setBody(
                """{
                    "ok": true,
                    "result": [
                        {"update_id": 10, "message": {"message_id": 1, "from": {"id": 999, "is_bot": false}, "chat": {"id": 999, "type": "private"}, "text": "stranger"}},
                        {"update_id": 11, "message": {"message_id": 2, "from": {"id": 777, "is_bot": false}, "chat": {"id": -100, "type": "group"}, "text": "group msg"}},
                        {"update_id": 12, "message": {"message_id": 3, "from": {"id": 777, "is_bot": false}, "chat": {"id": 777, "type": "private"}, "text": "/start PAIR123"}},
                        {"update_id": 13, "message": {"message_id": 4, "from": {"id": 777, "is_bot": false}, "chat": {"id": 777, "type": "private"}, "text": "check my schedule"}}
                    ]
                }""",
            ),
        )

        channel.pollOnce()
        assertEquals(1, received.size)
        assertEquals("check my schedule", received[0].text)
        assertEquals(14L, store.offset())

        server.enqueue(MockResponse().setBody("""{"ok":true,"result":{"message_id":5,"chat":{"id":777,"type":"private"}}}"""))
        val outcome = channel.send(received[0].peer, Delivery.Result("r1", received[0].peer.threadId, "All clear"))
        assertEquals(SendOutcome.Delivered, outcome)
        reg.close()
    }

    @Test
    fun `owner's voice and file get one unsupported notice while strangers stay ignored`() = runBlocking {
        store.saveAccount(testAccount)
        store.setEnabled(true)
        val received = mutableListOf<ChannelInput>()
        val notices = mutableListOf<Delivery.Notice>()
        val api = TelegramApi(OkHttpClient(), baseUrl = server.url("/").toString().trimEnd('/'))
        val channel = TelegramChannel(store, api, log = {}, reportImageFailure = { _, n -> notices += n })
        val reg = channel.start(ChannelInputSink { received += it })
        server.enqueue(
            MockResponse().setBody(
                """{
                    "ok": true,
                    "result": [
                        {"update_id": 20, "message": {"message_id": 1, "from": {"id": 999, "is_bot": false}, "chat": {"id": 999, "type": "private"}, "voice": {"file_id": "v0"}}},
                        {"update_id": 21, "message": {"message_id": 2, "from": {"id": 777, "is_bot": false}, "chat": {"id": 777, "type": "private"}, "voice": {"file_id": "v1"}}},
                        {"update_id": 22, "message": {"message_id": 3, "from": {"id": 777, "is_bot": false}, "chat": {"id": 777, "type": "private"}, "caption": "summarize", "document": {"file_id": "d1", "mime_type": "application/pdf"}}}
                    ]
                }""",
            ),
        )
        channel.pollOnce()
        assertTrue(received.isEmpty())
        assertEquals(listOf("这类消息暂不支持，请发文字或图片。", "这类消息暂不支持，请发文字或图片。"), notices.map { it.text })
        assertTrue(store.pending().isEmpty())
        reg.close()
    }

    @Test
    fun `result and ask go out as new messages and delete their own run's placeholder`() = runBlocking {
        store.saveAccount(testAccount)
        store.setEnabled(true)
        val peer = store.messagePeer(testAccount)!!
        fun sent(id: Int) = MockResponse().setBody("""{"ok":true,"result":{"message_id":$id,"chat":{"id":777,"type":"private"}}}""")

        // Two tasks registered one after another in the same conversation, each with its own placeholder
        server.enqueue(sent(101)); server.enqueue(sent(102))
        channel.send(peer, Delivery.Notice(RunDeliveryIds.accepted("run-1"), peer.threadId, "Mika is thinking…"))
        channel.send(peer, Delivery.Notice(RunDeliveryIds.accepted("run-2"), peer.threadId, "Mika is thinking…"))
        server.takeRequest(); server.takeRequest()

        // The first task's result: send a new message, then delete the first task's own placeholder (101), not 102 from the later registration
        server.enqueue(sent(103)); server.enqueue(MockResponse().setBody("""{"ok":true,"result":true}"""))
        assertEquals(SendOutcome.Delivered, channel.send(peer, Delivery.Result(RunDeliveryIds.result("run-1"), peer.threadId, "Done!")))
        val result = server.takeRequest()
        assertTrue(result.path!!.endsWith("/sendMessage"))
        assertTrue(result.body.readUtf8().contains("Done!"))
        val delete = server.takeRequest()
        assertTrue(delete.path!!.endsWith("/deleteMessage"))
        assertTrue(delete.body.readUtf8().contains("\"message_id\":101"))

        // The second task's question is also sent as a new message and deletes 102; failing to delete still counts as delivered
        server.enqueue(sent(104))
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"ok":false,"error_code":400,"description":"message can't be deleted"}"""))
        assertEquals(SendOutcome.Delivered, channel.send(peer,
            Delivery.Ask(RunDeliveryIds.ask("run-2", "a1"), peer.threadId, "ask-1", Delivery.Ask.Kind.Input, "Which one?")))
        assertTrue(server.takeRequest().path!!.endsWith("/sendMessage"))
        val askDelete = server.takeRequest()
        assertTrue(askDelete.path!!.endsWith("/deleteMessage"))
        assertTrue(askDelete.body.readUtf8().contains("\"message_id\":102"))

        // The placeholder has been taken: later results of the same task are only sent as new messages; nothing is deleted any more
        server.enqueue(sent(105))
        channel.send(peer, Delivery.Result(RunDeliveryIds.result("run-2"), peer.threadId, "Final"))
        assertTrue(server.takeRequest().path!!.endsWith("/sendMessage"))
        assertEquals(7, server.requestCount)
    }

    /** Hands the pictures of one album to the task as one attachment line each, without really downloading or touching the workspace. */
    private class RecordingImageFiles : TelegramImageFiles {
        val batches = mutableListOf<List<TelegramImageSource>>()

        override suspend fun receive(
            botToken: String,
            peer: ChannelPeer,
            images: List<TelegramImageSource>,
            accept: (List<SavedTelegramImage>) -> Boolean,
        ): Boolean {
            batches += images
            return accept(images.mapIndexed { index, _ ->
                SavedTelegramImage("/workspace/inbox/telegram-${index + 1}.jpg", 1024, "sha$index")
            })
        }

        override suspend fun read(image: Delivery.Image): ByteArray = ByteArray(0)
    }

    private fun albumUpdate(updateId: Long, messageId: Long, fileId: String, caption: String? = null): String {
        val captionPart = if (caption == null) "" else ",\"caption\":\"$caption\""
        return """{"update_id":$updateId,"message":{"message_id":$messageId,"from":{"id":777,"is_bot":false},"chat":{"id":777,"type":"private"}$captionPart,"media_group_id":"13657445564091206","photo":[{"file_id":"$fileId","width":100,"height":100}]}}"""
    }

    private fun updatesBody(vararg updates: String): String =
        "{\"ok\":true,\"result\":[${updates.joinToString(",")}]}"

    @Test
    fun `an album sent at once becomes one task with every image`() = runBlocking {
        store.saveAccount(testAccount)
        store.setEnabled(true)
        val images = RecordingImageFiles()
        val received = mutableListOf<ChannelInput.Text>()
        val api = TelegramApi(OkHttpClient(), baseUrl = server.url("/").toString().trimEnd('/'))
        val channel = TelegramChannel(store, api, log = {}, imageFiles = images)
        val reg = channel.start(ChannelInputSink { if (it is ChannelInput.Text) received += it })

        val album = updatesBody(
            albumUpdate(90, 1, "p1", caption = "compare these three"),
            albumUpdate(91, 2, "p2"),
            albumUpdate(92, 3, "p3"),
        )
        server.enqueue(MockResponse().setBody(album))
        // After the last picture of an album it checks once more for the rest
        server.enqueue(MockResponse().setBody(album))

        channel.pollOnce()

        // Three pictures count as one request: one sentence with three attachment lines, not three tasks
        assertEquals(1, received.size)
        assertEquals(1, images.batches.size)
        assertEquals(listOf("p1", "p2", "p3"), images.batches.single().map { (it as DownloadTelegramImage).fileId })
        val text = received[0].text
        assertTrue(text, text.startsWith("compare these three"))
        assertTrue(text, text.contains("/workspace/inbox/telegram-1.jpg"))
        assertTrue(text, text.contains("/workspace/inbox/telegram-3.jpg"))
        assertEquals(1, store.pending().size)
        assertEquals(93L, store.offset())
        reg.close()
    }

    @Test
    fun `an album split across two polls still becomes one task`() = runBlocking {
        store.saveAccount(testAccount)
        store.setEnabled(true)
        val images = RecordingImageFiles()
        val received = mutableListOf<ChannelInput.Text>()
        val api = TelegramApi(OkHttpClient(), baseUrl = server.url("/").toString().trimEnd('/'))
        val channel = TelegramChannel(store, api, log = {}, imageFiles = images)
        val reg = channel.start(ChannelInputSink { if (it is ChannelInput.Text) received += it })

        // The first round gets only the album's first picture; the other two come in the next round of updates (resent together with the first)
        val first = albumUpdate(90, 1, "p1", caption = "compare these three")
        val all = updatesBody(first, albumUpdate(91, 2, "p2"), albumUpdate(92, 3, "p3"))
        server.enqueue(MockResponse().setBody(updatesBody(first)))
        server.enqueue(MockResponse().setBody(all))
        // Once all are in, check once more that nothing new came
        server.enqueue(MockResponse().setBody(all))

        channel.pollOnce()

        assertEquals(1, received.size)
        assertEquals(1, images.batches.size)
        assertEquals(3, images.batches.single().size)
        assertTrue(received[0].text.startsWith("compare these three"))
        assertEquals(93L, store.offset())
        // The other two are recorded as handled along with the first, so a resent update does not start a task of its own for each
        assertTrue(store.hasMessage("tg-777-2"))
        assertTrue(store.hasMessage("tg-777-3"))
        reg.close()
    }

    private fun groupUpdates(first: Int) = MockResponse().setBody(
        """{
            "ok": true,
            "result": [
                {"update_id": $first, "message": {"message_id": 1, "from": {"id": 777, "is_bot": false}, "chat": {"id": -100, "type": "supergroup"}, "text": "@Mika_Test_Bot check battery"}},
                {"update_id": ${first + 1}, "message": {"message_id": 2, "from": {"id": 999, "is_bot": false}, "chat": {"id": -100, "type": "supergroup"}, "text": "@mika_test_bot hi"}},
                {"update_id": ${first + 2}, "message": {"message_id": 3, "from": {"id": 999, "is_bot": false}, "chat": {"id": -100, "type": "supergroup"}, "text": "random chat"}},
                {"update_id": ${first + 3}, "message": {"message_id": 4, "from": {"id": 999, "is_bot": false}, "chat": {"id": -100, "type": "supergroup"}, "text": "and this?", "reply_to_message": {"message_id": 9, "from": {"id": 123456, "is_bot": true}, "chat": {"id": -100, "type": "supergroup"}, "text": "earlier answer"}}}
            ]
        }""",
    )

    @Test
    fun `groups stay ignored and unsaved until the toggle is on`() = runBlocking {
        store.saveAccount(testAccount)
        store.setEnabled(true)
        val received = mutableListOf<ChannelInput>()
        val reg = channel.start(ChannelInputSink { received += it })
        server.enqueue(groupUpdates(30))
        channel.pollOnce()
        assertTrue(received.isEmpty())
        assertTrue(store.pending().isEmpty())
        reg.close()
    }

    @Test
    fun `group mentions reply in the group and each sender gets their own conversation`() = runBlocking {
        store.saveAccount(testAccount)
        store.setEnabled(true)
        store.groups.set(ChannelGroupPolicy(allowGroupMentions = true, allowAnyone = true))
        val received = mutableListOf<ChannelInput.Text>()
        val reg = channel.start(ChannelInputSink { if (it is ChannelInput.Text) received += it })
        server.enqueue(groupUpdates(40))
        channel.pollOnce()

        // The one without an @ is not taken; ones with an @ or replying to the bot are taken, with the @ mention removed
        assertEquals(listOf("check battery", "hi"), received.take(2).map { it.text })
        assertTrue(received[2].text, received[2].text.startsWith("and this?"))
        assertTrue(received.all { it.peer.group == "-100" })
        val owner = received[0].peer
        val stranger = received[1].peer
        assertEquals("777", owner.peerId)
        assertEquals("999", stranger.peerId)
        assertTrue(owner.threadId != stranger.threadId)
        assertEquals(stranger.threadId, received[2].peer.threadId)

        // Replies go back to the group, not to the owner's DM
        server.enqueue(MockResponse().setBody("""{"ok":true,"result":{"message_id":50,"chat":{"id":-100,"type":"supergroup"}}}"""))
        assertEquals(SendOutcome.Delivered, channel.send(stranger, Delivery.Result("r1", stranger.threadId, "Hello")))
        val sent = generateSequence { server.takeRequest() }.first { it.path!!.endsWith("/sendMessage") }
        assertTrue(sent.body.readUtf8().contains("\"chat_id\":-100"))
        reg.close()
    }

    @Test
    fun `owner-only group mode ignores everyone else`() = runBlocking {
        store.saveAccount(testAccount)
        store.setEnabled(true)
        store.groups.set(ChannelGroupPolicy(allowGroupMentions = true))
        val received = mutableListOf<ChannelInput.Text>()
        val reg = channel.start(ChannelInputSink { if (it is ChannelInput.Text) received += it })
        server.enqueue(groupUpdates(50))
        channel.pollOnce()
        assertEquals(listOf("777"), received.map { it.peer.peerId })
        reg.close()
    }

    /** The process is killed after group messages are recorded in the inbox but before the task side confirms them, and then the owner turns off the group chat switch: these messages are no longer accepted, but they must not stall every poll either. */
    @Test
    fun `pending group messages that are no longer accepted are dropped instead of stalling every poll`() = runBlocking {
        store.saveAccount(testAccount)
        store.setEnabled(true)
        store.groups.set(ChannelGroupPolicy(allowGroupMentions = true, allowAnyone = true))
        // The intake accepted them and the task side hasn't confirmed: three remain in the inbox
        val first = channel.start(ChannelInputSink { })
        server.enqueue(groupUpdates(60))
        channel.pollOnce()
        assertEquals(3, store.pending().size)
        first.close()

        // Then the owner turns off the group chat switch and listening restarts; the owner's DM arrives after this
        store.groups.set(ChannelGroupPolicy())
        val received = mutableListOf<ChannelInput>()
        val second = channel.start(ChannelInputSink { received += it })
        server.enqueue(
            MockResponse().setBody(
                """{"ok":true,"result":[{"update_id":70,"message":{"message_id":7,"from":{"id":777,"is_bot":false},"chat":{"id":777,"type":"private"},"text":"check my schedule"}}]}""",
            ),
        )
        val updates = channel.pollOnce()
        assertEquals(1, updates?.size)
        assertEquals(listOf("check my schedule"), received.map { (it as ChannelInput.Text).text })
        // Only the DM just received remains in the inbox; the three group messages are gone
        assertEquals(listOf("check my schedule"), store.pending().map { it.text })
        second.close()
    }

    @Test
    fun `turning off anyone keeps the owner's pending group messages and drops the others`() = runBlocking {
        store.saveAccount(testAccount)
        store.setEnabled(true)
        store.groups.set(ChannelGroupPolicy(allowGroupMentions = true, allowAnyone = true))
        val first = channel.start(ChannelInputSink { })
        server.enqueue(groupUpdates(80))
        channel.pollOnce()
        assertEquals(listOf("777", "999", "999"), store.pending().map { it.peer.peerId })
        first.close()

        store.groups.set(ChannelGroupPolicy(allowGroupMentions = true))
        val received = mutableListOf<ChannelInput.Text>()
        val second = channel.start(ChannelInputSink { if (it is ChannelInput.Text) received += it })
        server.enqueue(MockResponse().setBody("""{"ok":true,"result":[]}"""))
        channel.pollOnce()
        // The owner's message goes to the task as usual (not yet confirmed); the two from others are confirmed and dropped
        assertEquals(listOf("777"), received.map { it.peer.peerId })
        assertEquals(listOf("777"), store.pending().map { it.peer.peerId })
        second.close()
    }

    @Test
    fun `a bare group mention with nothing attached is ignored without an unsupported notice`() = runBlocking {
        store.saveAccount(testAccount)
        store.setEnabled(true)
        store.groups.set(ChannelGroupPolicy(allowGroupMentions = true))
        val received = mutableListOf<ChannelInput.Text>()
        val notices = mutableListOf<Delivery.Notice>()
        val api = TelegramApi(OkHttpClient(), baseUrl = server.url("/").toString().trimEnd('/'))
        val channel = TelegramChannel(store, api, log = {}, reportImageFailure = { _, n -> notices += n })
        val reg = channel.start(ChannelInputSink { if (it is ChannelInput.Text) received += it })
        server.enqueue(
            MockResponse().setBody(
                """{
                    "ok": true,
                    "result": [
                        {"update_id": 60, "message": {"message_id": 1, "from": {"id": 777, "is_bot": false}, "chat": {"id": -100, "type": "supergroup"}, "text": "@mika_test_bot"}},
                        {"update_id": 61, "message": {"message_id": 2, "from": {"id": 777, "is_bot": false}, "chat": {"id": -100, "type": "supergroup"}, "text": "@mika_test_bot", "reply_to_message": {"message_id": 9, "from": {"id": 999, "is_bot": false}, "chat": {"id": -100, "type": "supergroup"}, "text": "look at this"}}}
                    ]
                }""",
            ),
        )
        channel.pollOnce()
        // Just an @ with nothing else: no "not supported yet" reply and nothing persisted; an @ that also quotes someone else's message takes the quoted content as usual
        assertTrue(notices.map { it.text }.toString(), notices.isEmpty())
        assertEquals(listOf("look at this"), received.map { it.text })
        assertEquals(62L, store.offset())
        reg.close()
    }
}
