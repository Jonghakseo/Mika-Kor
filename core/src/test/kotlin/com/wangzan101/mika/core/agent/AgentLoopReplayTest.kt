// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import com.wangzan101.mika.core.model.StopReason
import com.wangzan101.mika.core.model.ToolSpec
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.learn.replay.Events
import com.wangzan101.mika.core.learn.replay.MemRoutes
import com.wangzan101.mika.core.learn.replay.Notes
import com.wangzan101.mika.core.learn.replay.PagedScreen
import com.wangzan101.mika.core.learn.replay.ROUTE_DISABLED_STATE
import com.wangzan101.mika.core.learn.replay.RouteMatcher
import com.wangzan101.mika.core.learn.replay.ui
import com.wangzan101.mika.core.screen.uistate.ActionResult
import com.wangzan101.mika.core.screen.uistate.ScreenPort
import com.wangzan101.mika.core.safety.verify.Verifier
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.wangzan101.mika.core.assembly.toolDispatcher

class AgentLoopReplayTest {
    private var seq = 0
    private fun call(name: String, args: String = "{}") = ModelReply(listOf(Part.ToolCall("m${++seq}", name, args)), StopReason.ToolUse, null)
    private fun text(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)
    private val finish = text("写好了,屏上有新笔记")
    private val pick = """{"route": 1, "slots": ["今天天气不错"]}"""
    private val pass = """{"checks": [{"criterion": "t", "status": "met", "quote": "新笔记"}], "verdict": "pass", "reason": "屏上有"}"""
    private val goal = "在备忘录里写今天天气不错"

    private class Run(val sink: Events, val main: FakeModel, val store: MemRoutes, val screen: ScreenPort)

    private fun run(
        screen: ScreenPort = Notes.screen(), store: MemRoutes = MemRoutes(Notes.route()), main: FakeModel = FakeModel(finish),
        matcher: ChatModel = FakeModel(text(pick)), flags: SpeedFlags = SpeedFlags(replay = true), verifier: Verifier? = null,
        task: String = goal,
        /** The outcome judged after the answer is handed in (in the product it is judged after the result reaches the user); a route records a success only when the task got done. */
        outcome: RunOutcome = RunOutcome.Done,
    ): Run {
        val sink = Events()
        runBlocking {
            val agent = AgentLoop(main, toolDispatcher(screen), "BASE", sink = sink, flags = flags, verifier = verifier,
                routes = RouteMatcher(matcher, store, null))
            agent.run(task)
            agent.noteOutcome(outcome)
        }
        return Run(sink, main, store, screen)
    }

    /** All the text added to the conversation on hand-back: the explanation, plus the result of the screen-reading call pair. */
    private fun firstPrompt(r: Run) = r.main.requests.first().drop(1).flatMap { it.parts }.joinToString("") {
        when (it) {
            is Part.Text -> it.text
            is Part.ToolResult -> it.content
            else -> ""
        }
    }

    @Test fun goalsThatNameTheWebAreNotReplayed() {
        val matcher = FakeModel(text(pick))
        val r = run(matcher = matcher, task = "用网页$goal")
        assertTrue(r.sink.all.filterIsInstance<RunEvent.Replay>().isEmpty())
        assertTrue(matcher.requests.isEmpty())
    }

    @Test fun divergedHandsBackWithSummaryAndFullScreen() {
        val s = Notes.screen()
        s.pages["home"] = listOf(ui("@e4", "text", "请先登录", listOf(0, 0, 999, 60), clickable = false))
        val r = run(screen = s)
        val msg = firstPrompt(r)
        assertTrue(msg, msg.contains("1 of 3 steps were run automatically, following a way that worked before"))
        assertTrue(msg, msg.contains("1. phone_launch_app com.notes"))
        assertTrue(msg, msg.contains("Step 2 expected"))
        assertTrue(msg, msg.contains("请先登录"))
        // Carries a full screen read (refs and snapshotId), so the model can continue directly
        assertTrue(msg, msg.contains("\"snapshotId\"") && msg.contains("\"ref\":\"@e4\""))
        // The screen read is a call/result pair (the assistant's call first, the result right after), satisfying every provider API's pairing requirement
        val h = r.main.requests.first().withoutRuntime()
        val callAt = h.indexOfFirst { m -> m.role == Role.Assistant && m.parts.any { it is Part.ToolCall && it.id == "replay_handback" && it.name == "phone_list_elements" } }
        assertTrue(callAt > 0)
        assertEquals("replay_handback", (h[callAt + 1].parts.single() as Part.ToolResult).callId)
        assertEquals(callAt + 2, h.size)
        assertEquals(listOf(true, false), r.sink.all.filterIsInstance<RunEvent.Replay>().map { it.matched })
        assertEquals(1, r.store.m["r1"]!!.consecutiveMisses)
        assertFalse(r.store.m["r1"]!!.disabled)
    }

    @Test fun executedButUnchangedStepToldToModel() {
        val s = Notes.screen().apply { links.clear() }
        val msg = firstPrompt(run(screen = s))
        assertTrue(msg, msg.contains("Step 2 was run, but the expected change did not show"))
    }

    @Test fun unreadableHandbackScreenStillContinues() {
        val s = Notes.screen().apply { failReads = true }
        val r = run(screen = s)
        val msg = firstPrompt(r)
        assertTrue(msg, msg.contains("The current screen could not be read"))
        assertEquals("succeeded", r.sink.all.filterIsInstance<RunEvent.TaskEnded>().single().outcome)
    }

    @Test fun completedStillRequiresAnAnswer() {
        // Even after running to the end, the model must answer itself; only a verified answer counts as a success for the route: the "新笔记" (New note) this answer cites was read (the literal check matched, no separate verification needed)
        val ok = run(main = FakeModel(text("写好了,在「新笔记」里")), verifier = Verifier(FakeModel(text(pass)), null))
        assertTrue(firstPrompt(ok).contains("All steps of the earlier way of doing this were run"))
        assertEquals(1, ok.main.requests.size)
        assertTrue(ok.sink.all.none { it is RunEvent.Verifier })
        assertEquals(1, ok.store.m["r1"]!!.successes)

        val gaveUp = run(main = FakeModel(call("end_not_done", """{"message":"没写上"}""")), verifier = Verifier(FakeModel(text(pass)), null))
        assertTrue(gaveUp.sink.all.none { it is RunEvent.Verifier })
        assertEquals(0, gaveUp.store.m["r1"]!!.successes)

        // The answer has no value to check and no verification was requested: if judged done, a success is recorded (learning looks at the outcome, not the verification)
        assertEquals(1, run().store.m["r1"]!!.successes)
        // Checked but didn't match (still marked unconfirmed after being sent back once): no success recorded
        val doubtful = run(main = FakeModel(text("写好了,在「旧草稿 42 号」里"), text("写好了,在「旧草稿 42 号」里")))
        assertEquals(0, doubtful.store.m["r1"]!!.successes)
    }

    @Test fun routeSuccessOnlyWhenJudgedDone() {
        // Answer verified, but judged only partly done, not done, or not judged: none record a success
        for (o in listOf(RunOutcome.Partial, RunOutcome.NotPossible, RunOutcome.Unknown)) {
            val r = run(main = FakeModel(text("写好了,在「新笔记」里")), verifier = Verifier(FakeModel(text(pass)), null), outcome = o)
            assertEquals(o.wire, 0, r.store.m["r1"]!!.successes)
        }
    }

    @Test fun twoMissesAtSameStepDisableRoute() {
        val store = MemRoutes(Notes.route())
        fun broken() = Notes.screen().apply { pages["home"] = listOf(ui("@e4", "text", "请先登录", listOf(0, 0, 999, 60), clickable = false)) }
        run(screen = broken(), store = store)
        assertFalse(store.m["r1"]!!.disabled)
        run(screen = broken(), store = store)
        assertTrue(store.m["r1"]!!.disabled)
        // Once disabled it is no longer a candidate: the matcher model is not called
        val m = FakeModel()
        run(store = store, matcher = m)
        assertTrue(m.requests.isEmpty())
    }

    // The route could not be followed while the user was using its app: environmental reasons are not mismatches, and a few of them do not disable the route;
    // stuck on the same step up to the limit disables it too (a route stuck for good no longer runs for nothing every time), and that is recorded
    @Test fun blockedStepsDisableOnlyAfterTheirOwnLimit() {
        val store = MemRoutes(Notes.route())
        fun busy() = Notes.screen().let { s -> object : ScreenPort by s {
            override suspend fun openApp(packageName: String, cold: Boolean) = ActionResult.Failed("app_in_use_by_user")
        } }
        val limit = RouteReplay.ROUTE_BLOCKED_TO_DISABLE
        assertTrue(limit > RouteReplay.ROUTE_MISSES_TO_DISABLE)
        val runs = List(limit - 1) { run(screen = busy(), store = store) }
        val r1 = store.m["r1"]!!
        assertFalse(r1.disabled)
        assertEquals(0, r1.consecutiveMisses)
        assertEquals(limit - 1, r1.consecutiveBlocked)
        assertTrue(runs.all { r -> r.sink.all.none { it is RunEvent.State && it.name == ROUTE_DISABLED_STATE } })
        val last = run(screen = busy(), store = store)
        assertTrue(store.m["r1"]!!.disabled)
        assertEquals(listOf("r1"), last.sink.all.filterIsInstance<RunEvent.State>().filter { it.name == ROUTE_DISABLED_STATE }.map { it.detail })
    }

    // One run got past it between the stuck ones (not stuck here): the stuck count starts over
    @Test fun blockedCountResetsWhenReplayGetsPast() {
        val store = MemRoutes(Notes.route())
        fun busy() = Notes.screen().let { s -> object : ScreenPort by s {
            override suspend fun openApp(packageName: String, cold: Boolean) = ActionResult.Failed("app_in_use_by_user")
        } }
        repeat(RouteReplay.ROUTE_BLOCKED_TO_DISABLE - 1) { run(screen = busy(), store = store) }
        run(store = store)
        repeat(RouteReplay.ROUTE_BLOCKED_TO_DISABLE - 1) { run(screen = busy(), store = store) }
        assertFalse(store.m["r1"]!!.disabled)
    }

    // The page did not match the record twice: the route is disabled and the task records it (the result card tells the user from it)
    @Test fun disablingRouteIsRecorded() {
        val store = MemRoutes(Notes.route())
        fun broken() = Notes.screen().apply { pages["home"] = listOf(ui("@e4", "text", "请先登录", listOf(0, 0, 999, 60), clickable = false)) }
        val first = run(screen = broken(), store = store)
        assertTrue(first.sink.all.none { it is RunEvent.State && it.name == ROUTE_DISABLED_STATE })
        val second = run(screen = broken(), store = store)
        val noted = second.sink.all.filterIsInstance<RunEvent.State>().filter { it.name == ROUTE_DISABLED_STATE }
        assertEquals(listOf("r1"), noted.map { it.detail })
    }

    @Test fun replayOffNoMatcherCall() {
        val m = FakeModel()
        val s = Notes.screen()
        val r = run(screen = s, matcher = m, flags = SpeedFlags.OFF)
        assertTrue(m.requests.isEmpty())
        assertTrue(r.sink.all.none { it is RunEvent.Replay })
        assertTrue(s.typed.isEmpty())
    }

    @Test fun noModelCallsDuringReplay() {
        val s = Notes.screen()
        var typedWhenFirstAsked: List<String>? = null
        // As soon as the main model is called it records the input the port had received by then: the replay never touches the main model
        val main = object : ChatModel by FakeModel() {
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                if (typedWhenFirstAsked == null) typedWhenFirstAsked = s.typed.toList()
                return finish
            }
        }
        val sink = Events()
        val matcher = FakeModel(text(pick))
        runBlocking {
            AgentLoop(main, toolDispatcher(s), "BASE", sink = sink, flags = SpeedFlags(replay = true),
                routes = RouteMatcher(matcher, MemRoutes(Notes.route()), null)).run(goal)
        }
        assertEquals(listOf("今天天气不错"), typedWhenFirstAsked)
        assertEquals(1, matcher.requests.size)
        val firstReply = sink.all.indexOfFirst { it is RunEvent.ModelReply }
        assertTrue(sink.all.withIndex().filter { it.value is RunEvent.Replay }.all { it.index < firstReply })
    }
}
