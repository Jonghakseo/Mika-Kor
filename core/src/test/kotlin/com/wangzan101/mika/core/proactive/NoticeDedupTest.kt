// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.proactive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoticeDedupTest {
    private fun rec(key: String, at: Long, vararg msgAt: Long) = NoticeRecord(key, "com.tencent.mm", at, "t", "x",
        messages = msgAt.map { NoticeMessage("a", "m$it", it) }, conversation = msgAt.isNotEmpty())

    @Test fun samePostIsSeenOnce() {
        val d = NoticeDedup()
        assertTrue(d.accept(rec("k", 1)))
        assertFalse(d.accept(rec("k", 1)))
        assertTrue(d.accept(rec("k", 2)))
        assertTrue(d.accept(rec("other", 2)))
    }

    @Test fun messagingUpdatesCountOnlyNewerMessages() {
        val d = NoticeDedup()
        assertTrue(d.accept(rec("chat", 10, 5, 8)))
        // Posted again (the post time changed) but with no new message: not new
        assertFalse(d.accept(rec("chat", 11, 5, 8)))
        assertTrue(d.accept(rec("chat", 12, 5, 8, 9)))
        assertFalse(d.accept(rec("chat", 13, 8, 9)))
    }

    @Test fun boundedLeastRecentlyUsed() {
        val d = NoticeDedup(capacity = 3)
        d.accept(rec("a", 1)); d.accept(rec("b", 1)); d.accept(rec("c", 1))
        assertFalse(d.accept(rec("a", 1))) // Used once, a becomes the most recent
        d.accept(rec("d", 1)) // Pushes out b, the least recently used
        assertEquals(3, d.size())
        assertTrue(d.accept(rec("b", 1)))
    }

    @Test fun roundTripKeepsStateAndHostileKeys() {
        val d = NoticeDedup()
        val nasty = "0|pkg|1|\"],\n\t[\\u0000|x"
        d.accept(rec(nasty, 7))
        d.accept(rec("chat", 10, 5, 8))
        val back = NoticeDedup.decode(d.encode())
        assertEquals(2, back.size())
        assertFalse(back.accept(rec(nasty, 7)))
        assertFalse(back.accept(rec("chat", 11, 8)))
        assertTrue(back.accept(rec("chat", 12, 9)))
    }

    @Test fun garbageDecodesToEmpty() {
        for (s in listOf(
            null, "", "not json", "[[1]]", "{\"a\":1}", "[[\"k\",\"x\",1]]",
            "{\"v\":2,\"seen\":[[\"k\",1,1]]}", // The id doesn't look like an id
            "{\"v\":2,\"seen\":[[1234567890123456,1,1]]}", // The id is not a string
            "{\"v\":3,\"seen\":[]}",
        )) assertEquals(s, 0, NoticeDedup.decode(s).size())
    }

    // What is saved contains no raw key, not even a short piece of one
    @Test fun encodedFormHasNoRawKey() {
        val keys = listOf("0|com.tencent.mm|1|wxid_abcdefg12345@chatroom|10123", "0|p|7|secret-tag|0")
        val d = NoticeDedup()
        keys.forEach { d.accept(rec(it, 1)) }
        val out = d.encode()
        for (k in keys) for (part in k.split('|').filter { it.length >= 4 }) assertFalse(part, out.contains(part))
        assertEquals(16, NoticeDedup.idOf(keys[0]).length)
        assertTrue(NoticeDedup.idOf(keys[0]).all { it in "0123456789abcdef" })
        assertEquals(NoticeDedup.idOf(keys[0]), NoticeDedup.idOf(keys[0]))
        assertFalse(NoticeDedup.idOf(keys[0]) == NoticeDedup.idOf(keys[1]))
        // The first 16 hex digits of SHA-256("abc")
        assertEquals("ba7816bf8f01cfea", NoticeDedup.idOf("abc"))
    }

    // The old format (raw keys recorded directly, v1) reads as empty, and is not taken for the new format and written back as is
    @Test fun oldFormatDecodesToEmpty() {
        val v1 = "[[\"0|com.tencent.mm|1|wxid_abc@chatroom|10\",1700000000000,-9223372036854775808],[\"0123456789abcdef\",1,1]]"
        val back = NoticeDedup.decode(v1)
        assertEquals(0, back.size())
        assertFalse(back.encode().contains("wxid"))
    }

    @Test fun decodeRespectsCapacity() {
        val d = NoticeDedup()
        (1..10).forEach { d.accept(rec("k$it", 1)) }
        val back = NoticeDedup.decode(d.encode(), capacity = 4)
        assertEquals(4, back.size())
        assertFalse(back.accept(rec("k10", 1)))
        assertTrue(back.accept(rec("k1", 1)))
    }

    // ---- Message times are filled in by the app and can't be fully trusted ----

    private fun chat(at: Long, vararg messages: Pair<String, Long>) = NoticeRecord("chat", "com.chat", at, "t", "x",
        messages = messages.map { (text, time) -> NoticeMessage("a", text, time) }, conversation = true)

    // A time set in the future: must not be recorded as the watermark, or later genuinely new messages would always be older than it
    @Test fun aFutureMessageTimeDoesNotHideLaterMessages() {
        val d = NoticeDedup()
        assertTrue(d.accept(chat(100, "first" to 9_999_999)))
        assertTrue(d.accept(chat(200, "first" to 9_999_999, "second" to 150)))
        assertFalse(d.accept(chat(300, "first" to 9_999_999, "second" to 150)))
        // The watermark doesn't contain that future time
        assertFalse("9999999" in d.encode())
    }

    // All set to 0, or several crammed into the same millisecond: new messages still count as new; a verbatim repost (the post time changed) doesn't
    @Test fun zeroAndSameMillisecondTimesStillShowNewMessages() {
        val zero = NoticeDedup()
        assertTrue(zero.accept(chat(100, "one" to 0)))
        assertFalse(zero.accept(chat(110, "one" to 0)))
        assertTrue(zero.accept(chat(120, "one" to 0, "two" to 0)))
        assertFalse(zero.accept(chat(130, "one" to 0, "two" to 0)))
        val same = NoticeDedup()
        assertTrue(same.accept(chat(100, "one" to 50)))
        assertTrue(same.accept(chat(110, "one" to 50, "two" to 50)))
        assertFalse(same.accept(chat(120, "one" to 50, "two" to 50)))
        // The app pushed the oldest message out of the list: no new message, not new
        assertFalse(same.accept(chat(130, "two" to 50)))
    }

    // Which messages are seen for the first time this time (for the digest): all of them the first time, afterwards only new ones; none for non-conversation-style notifications
    @Test fun admitSaysWhichMessagesAreNew() {
        val d = NoticeDedup()
        assertEquals(listOf("one", "two"), d.admit(chat(100, "one" to 10, "two" to 20))!!.newMessages.map { it.text })
        assertEquals(listOf("three"), d.admit(chat(200, "one" to 10, "two" to 20, "three" to 0))!!.newMessages.map { it.text })
        assertEquals(null, d.admit(chat(300, "two" to 20, "three" to 0)))
        assertEquals(emptyList<NoticeMessage>(), d.admit(rec("plain", 1))!!.newMessages)
    }

    // After a process restart (fingerprints gone) the first sighting can only go by time: messages with trustworthy times are handled as usual; a verbatim repost doesn't count as new
    @Test fun afterARestartTimesDecideTheFirstSighting() {
        val before = NoticeDedup()
        before.accept(chat(100, "one" to 10, "two" to 20))
        val saved = before.encode()
        val repost = NoticeDedup.decode(saved)
        assertFalse(repost.accept(chat(300, "one" to 10, "two" to 20)))
        // After that time there is something to compare again
        assertTrue(repost.accept(chat(310, "one" to 10, "two" to 20, "three" to 0)))
        val newer = NoticeDedup.decode(saved)
        assertEquals(listOf("three"), newer.admit(chat(300, "two" to 20, "three" to 250))!!.newMessages.map { it.text })
        // The sending server's clock is a bit ahead of the phone (the message time is a second later than the notification's post time): still trusted, still counts as new
        val skewed = NoticeDedup.decode(saved)
        assertEquals(listOf("three"), skewed.admit(chat(300, "two" to 20, "three" to 1_300))!!.newMessages.map { it.text })
        assertFalse(skewed.accept(chat(310, "two" to 20, "three" to 1_300)))
        // When the times can't be trusted on the first time either: counted as seen (no way to know), as usual from the next time on
        val blind = NoticeDedup.decode(saved)
        assertFalse(blind.accept(chat(300, "two" to 20, "three" to 0)))
        assertTrue(blind.accept(chat(310, "two" to 20, "three" to 0, "four" to 0)))
    }

    // The saved watermark is later than the notification's post time (corrupted by a future time the app filled in): can't be real, treated as absent
    @Test fun aSavedWatermarkFromTheFutureIsIgnored() {
        val id = NoticeDedup.idOf("chat")
        val poisoned = NoticeDedup.decode("""{"v":2,"seen":[["$id",100,9999999]]}""")
        assertTrue(poisoned.accept(chat(200, "one" to 150)))
        assertFalse(poisoned.accept(chat(210, "one" to 150)))
        assertTrue(poisoned.accept(chat(220, "one" to 150, "two" to 215)))
        assertFalse("9999999" in poisoned.encode())
    }

    // A sighting in between without messages (all empty): the fingerprints of the previous messages are kept, and the next time with messages still compares content
    @Test fun aSightingWithoutMessagesKeepsWhatWasSeen() {
        val d = NoticeDedup()
        assertTrue(d.accept(chat(100, "one" to 0)))
        assertTrue(d.accept(NoticeRecord("chat", "com.chat", 110, "t", "x", conversation = true)))
        assertFalse(d.accept(chat(120, "one" to 0)))
        assertTrue(d.accept(chat(130, "one" to 0, "two" to 0)))
    }

    // What is saved looks as before: key id, post time, latest message time; no content fingerprints
    @Test fun encodedFormIsUnchanged() {
        val d = NoticeDedup()
        d.accept(chat(100, "one" to 10, "two" to 20))
        assertEquals("""{"v":2,"seen":[["${NoticeDedup.idOf("chat")}",100,20]]}""", d.encode())
    }
}
