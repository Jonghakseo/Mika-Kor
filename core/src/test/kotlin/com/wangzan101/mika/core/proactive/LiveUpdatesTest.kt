// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.proactive

import com.wangzan101.mika.core.proactive.LiveUpdates.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveUpdatesTest {
    private val t0 = 1_000_000_000L
    private fun post(key: String, at: Long, text: String, silent: Boolean = true, category: String? = null, pkg: String = "com.maps") =
        NoticeRecord(key, pkg, at, "标题", text, category = category, silent = silent)

    // Many apps share one notification key for all their pushes: several unrelated ones arrived within a minute and the user opened and dismissed them one by one; that is not the same one being reposted
    @Test fun notificationsTheUserDealtWithOneByOneAreNotCountedAsOneBeingReposted() {
        val live = LiveUpdates()
        repeat(6) { i ->
            assertEquals(Verdict.Normal, live.observe(post("shared", t0 + i * 10_000L, "第 $i 件事")))
            live.ended("shared")
        }
        // Ones not dealt with are counted as before
        val other = LiveUpdates()
        assertEquals(listOf(Verdict.Normal, Verdict.Normal, Verdict.Normal, Verdict.BecameLive),
            (0 until 4).map { i -> other.observe(post("shared", t0 + i * 10_000L, "第 $i 件事")) })
        // The one recognized as a status display is dismissed: the next one on the same key is counted from scratch; one really being reposted is recognized again once the count is reached
        other.ended("shared")
        assertEquals(listOf(Verdict.Normal, Verdict.Normal, Verdict.Normal, Verdict.BecameLive, Verdict.Live),
            (5 until 10).map { i -> other.observe(post("shared", t0 + i * 2_500L + 60_000L, "${i} 米后右转")) })
        other.ended("nothing")
    }

    // Navigation announcements seen on a real device: an ordinary clearable notification, no category, silent, reposted every two or three seconds, with different text each time the distance changes
    @Test fun aSilentNotificationRepostedEveryFewSecondsIsAStatusDisplay() {
        val live = LiveUpdates()
        val verdicts = (0 until 40).map { i -> live.observe(post("nav", t0 + i * 2_500L, "${300 - i * 5} 米后右转")) }
        assertEquals(listOf(Verdict.Normal, Verdict.Normal, Verdict.Normal, Verdict.BecameLive), verdicts.take(4))
        assertTrue(verdicts.drop(4).all { it == Verdict.Live })
        // Stopped for less than the quiet period and then posting again: still not accepted
        assertEquals(Verdict.Live, live.observe(post("nav", t0 + 39 * 2_500L + LiveUpdates.QUIET_MS - 1, "到达目的地附近")))
        // After a long enough quiet period, new ones on this key are accepted as usual
        val later = t0 + 40 * 2_500L + 3 * LiveUpdates.QUIET_MS
        assertEquals(Verdict.Normal, live.observe(post("nav", later, "新的一条")))
        // Other keys are unaffected
        assertEquals(Verdict.Normal, live.observe(post("promo", t0 + 10_000L, "满减券到账", pkg = "com.shop")))
    }

    // Spaced-out updates don't count: status changes every half minute or every few minutes are separate events
    @Test fun spacedOutUpdatesAreOrdinaryNotifications() {
        val live = LiveUpdates()
        assertTrue((0 until 30).all { live.observe(post("order", t0 + it * 25_000L, "订单状态 $it")) == Verdict.Normal })
    }

    // A notification that alerts must be much denser to count: the twelfth time within a minute
    @Test fun aNotificationThatAlertsNeedsFarMoreReposts() {
        val live = LiveUpdates()
        val verdicts = (0 until 14).map { live.observe(post("ticker", t0 + it * 4_000L, "第 $it 次", silent = false)) }
        assertTrue(verdicts.take(LiveUpdates.LOUD_POSTS - 1).all { it == Verdict.Normal })
        assertEquals(Verdict.BecameLive, verdicts[LiveUpdates.LOUD_POSTS - 1])
        assertEquals(Verdict.Live, verdicts.last())
        // Less dense doesn't count (once every five seconds is exactly twelve a minute, at most twelve in the window; here slowed to six seconds)
        val slower = LiveUpdates()
        assertTrue((0 until 60).all { slower.observe(post("x", t0 + it * 6_000L, "第 $it 次", silent = false)) == Verdict.Normal })
    }

    // Chats are not checked: a conversation's notification updating with each message is how it normally works (conversation style, message category, or split up by chat form)
    @Test fun conversationsAreNeverTreatedAsStatusDisplays() {
        val styled = { at: Long -> NoticeRecord("c", "com.chat", at, "群", "一句", listOf(NoticeMessage("甲", "一句", at)), conversation = true, silent = true) }
        val byCategory = { at: Long -> post("m", at, "张三: 一句", category = "msg") }
        val shaped = { at: Long -> NoticeRecord("q", "com.chat.other", at, "群", "一句", sender = "甲", group = true, silent = true) }
        for (make in listOf(styled, byCategory, shaped)) {
            val live = LiveUpdates()
            assertTrue((0 until 50).all { live.observe(make(t0 + it * 1_000L)) == Verdict.Normal })
        }
    }

    // Reading the same post again (re-reading the notification shade during catch-up) doesn't count one more time
    @Test fun readingTheSamePostAgainDoesNotCount() {
        val live = LiveUpdates()
        repeat(20) { assertEquals(Verdict.Normal, live.observe(post("nav", t0, "300 米后右转"))) }
        assertEquals(Verdict.Normal, live.observe(post("nav", t0 + 1_000L, "290 米后右转")))
    }

    // Only the most recently used keys are remembered
    @Test fun onlyTheMostRecentKeysAreRemembered() {
        val live = LiveUpdates(capacity = 2)
        repeat(3) { live.observe(post("a", t0 + it * 1_000L, "a$it")) }
        live.observe(post("b", t0, "b"))
        live.observe(post("c", t0, "c"))
        // a was pushed out: counted from scratch
        assertEquals(Verdict.Normal, live.observe(post("a", t0 + 3_000L, "a3")))
    }
}
