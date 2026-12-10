// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat.ui

import com.wangzan101.mika.core.agent.DeskTurn
import com.wangzan101.mika.core.agent.GeneratedPhoto
import com.wangzan101.mika.core.agent.GeneratedVideo
import com.wangzan101.mika.core.agent.Turn
import com.wangzan101.mika.core.miniapp.MiniAppMark
import com.wangzan101.mika.frontdesk.DeskNotifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Turns the front desk wrote into the conversation, reread: the front desk's question and answer carry the tasks it dispatched, and a report is a normal reply, not a failure. */
class ChatReduceDeskReportTest {
    @Test fun deskReportRowRendersAsAReply() {
        val exchange = ChatReduce.fromTurn(Turn(userText = "", outcome = "订票：办好了：明早 8 点", status = DeskNotifier.STATUS))
        val status = exchange.status
        assertTrue("desk_report 不能显示成失败: $status", status is ExchangeStatus.Done)
        assertEquals("订票：办好了：明早 8 点", (status as ExchangeStatus.Done).answer)
        assertEquals("", exchange.goal)
        // Drawn as a front desk reply
        assertEquals("订票：办好了：明早 8 点", exchange.deskReply)
    }

    /** The report row, reread, also carries the background task's mini app marks and draws the mini app card row (auto-scroll to the end and jumps count by the same row keys). */
    @Test fun deskReportRowKeepsItsMiniApps() {
        val marks = listOf(MiniAppMark("ledger-3f9a", "账本"), MiniAppMark("ledger-3f9a", "账本", batch = 3))
        val ex = ChatReduce.fromTurn(Turn(userText = "", outcome = "记好了", status = DeskNotifier.STATUS, miniapps = marks))
        assertEquals(marks, ex.miniapps)
        assertEquals(listOf("r0", "ma0"), chatItemKeys(listOf(ex), kept = null, phoneSetupRow = null, hasBlocked = false))
        // Same for the task's turn: the mini app row is placed before the file cards
        val task = ChatReduce.fromTurn(Turn("午饭 35", "记好了", "succeeded", runId = "r1", miniapps = marks))
        assertEquals(listOf("u0", "r0", "ma0"), chatItemKeys(listOf(task), kept = null, phoneSetupRow = null, hasBlocked = false))
    }

    /** The report row, reread, carries the images and videos the task generated, each on its own row like a normal turn; ones already referenced in the reply body are not drawn again (row keys follow). */
    @Test fun deskReportRowKeepsItsPhotosAndVideos() {
        val photos = listOf(GeneratedPhoto("/workspace/out/image/a.png"), GeneratedPhoto("/workspace/out/image/b.png"))
        val videos = listOf(GeneratedVideo("/workspace/out/video/c.mp4"))
        val ex = ChatReduce.fromTurn(Turn("", "海报好了", DeskNotifier.STATUS, deskTasks = listOf("c1"), photos = photos, videos = videos))
        assertEquals(photos, ex.deskPhotos)
        assertEquals(videos, ex.deskVideos)
        assertEquals(listOf("r0", "p0", "vi0"), chatItemKeys(listOf(ex), kept = null, phoneSetupRow = null, hasBlocked = false))
        val cited = ChatReduce.fromTurn(Turn("", "![海报](/workspace/out/image/a.png) [视频](/workspace/out/video/c.mp4)", DeskNotifier.STATUS,
            deskTasks = listOf("c1"), photos = photos, videos = videos))
        assertEquals(listOf(photos[1]), cited.deskPhotos)
        assertEquals(listOf("r0", "p0"), chatItemKeys(listOf(cited), kept = null, phoneSetupRow = null, hasBlocked = false))
        // The audio, photo and video rows of a normal turn are in the row keys too
        val task = ChatReduce.fromTurn(Turn("画海报", "好了", "succeeded", runId = "r1", photos = photos, videos = videos))
        assertEquals(listOf("u0", "r0", "p0", "vi0"), chatItemKeys(listOf(task), kept = null, phoneSetupRow = null, hasBlocked = false))
    }

    @Test fun deskTurnRestoresBubbleReplyAndCards() {
        val ex = ChatReduce.fromTurn(Turn("帮我订日料,再查汇率", "好,两件都交给后面了。", DeskTurn.STATUS, runId = "desk:1",
            deskTasks = listOf("c1", "c2")))
        assertEquals("帮我订日料,再查汇率", ex.goal)
        assertEquals("好,两件都交给后面了。", ex.deskReply)
        assertEquals(listOf("c1", "c2"), ex.deskTasks)
        assertTrue(ex.status is ExchangeStatus.Done)
        assertEquals("desk:1", ex.runId)
        assertEquals(null, ex.recordedRun)
    }

    @Test fun restoredDeskRowsKeepOrderAndNoEmptyDoneBubble() {
        val turns = listOf(
            Turn("帮我订日料", "好,我让后面去订。", DeskTurn.STATUS, runId = "desk:1", deskTasks = listOf("c1")),
            // Only dispatched, and the front desk said nothing (common in calls): only the user bubble, no empty "Done" drawn
            Turn("顺便查汇率", "", DeskTurn.STATUS, deskTasks = listOf("c2")),
            Turn("", "订日料:办好了", DeskTurn.REPORT_STATUS, deskTasks = listOf("c1")),
            Turn("谢谢", "不客气。", DeskTurn.STATUS, runId = "desk:3"),
        )
        val exchanges = turns.map(ChatReduce::fromTurn)
        assertEquals(listOf("好,我让后面去订。", "", "订日料:办好了", "不客气。"), exchanges.map { it.deskReply })
        assertTrue(exchanges.all { it.status is ExchangeStatus.Done })
        assertTrue(deskReplyShown(exchanges[0]))
        assertTrue(!deskReplyShown(exchanges[1]))
        // The report row refers to the task dispatched earlier and does not count as a new dispatch (not listed again under "things in this conversation"); no task cards inside the conversation
        assertEquals(emptyList<String>(), exchanges[2].deskCards)
        assertEquals("c1", exchanges[2].deskRef)
        assertEquals(
            listOf("u0", "r0", "u1", "r1", "r2", "u3", "r3"),
            chatItemKeys(exchanges, kept = null, phoneSetupRow = null, hasBlocked = false),
        )
    }
}
