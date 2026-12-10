// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.miniapp

import com.wangzan101.mika.core.agent.AgentLoop
import com.wangzan101.mika.core.agent.FakeModel
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.assembly.toolDispatcher
import com.wangzan101.mika.core.miniapp.MiniAppSamples.LEDGER_HTML
import com.wangzan101.mika.core.miniapp.MiniAppSamples.LEDGER_JSON
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import com.wangzan101.mika.core.model.StopReason
import com.wangzan101.mika.core.run.RunId
import com.wangzan101.mika.core.run.RunOrigin
import com.wangzan101.mika.core.run.RunProvenance
import com.wangzan101.mika.core.run.RunSpec
import com.wangzan101.mika.core.screen.vision.LocScreen
import com.wangzan101.mika.core.testing.answerReply
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.ZoneOffset

/**
 * When the user is present, there is an intent check before the first "act" call; if judged as discussion, only a direct answer is allowed (AgentLoop).
 * Mini apps are the user's own local data: query, record and undo skip this step, like memory lookup and memory save; otherwise "午饭花了 32 块" (lunch cost 32) is judged as discussion,
 * the model only replies "I'll record it", writes nothing, and the task still counts as done (device acceptance E2).
 */
class MiniAppIntentGateTest {
    @get:Rule val tmp = TemporaryFolder()

    private val store by lazy { MiniAppStore(tmp.root.resolve("miniapps"), JdbcOpener, { 1_800_000_000_000L }) }
    private val port by lazy { LocalMiniAppPort(store, MiniAppSaver(store, { _, _ -> emptyList() }, ZoneOffset.UTC), NoHost, ZoneOffset.UTC) }

    @After fun closeAll() = store.list().forEach { store.delete(it.id) }

    private object NoHost : MiniAppHost {
        override fun paused() = false
        override fun scriptsAvailable() = false
        override suspend fun askMika(appId: String, goal: String) = error("not used")
        override suspend fun ai(appId: String, prompt: String) = error("not used")
        override suspend fun script(appId: String, file: File, input: String) = error("not used")
    }

    private fun call(id: String, name: String, args: String) =
        ModelReply(listOf(Part.ToolCall(id, name, args)), StopReason.ToolUse, null)

    private fun toolResult(model: FakeModel, request: Int) =
        model.requests[request].last { it.role == Role.Tool }.parts.filterIsInstance<Part.ToolResult>().single().content

    private fun run(task: String, vararg replies: ModelReply): Pair<FakeModel, TaskState> {
        val spec = RunSpec(RunId("r1"), task, "conv-1", provenance = RunProvenance(RunOrigin.Ui))
        val model = FakeModel(*replies)
        val judge = FakeModel(ModelReply(listOf(Part.Text("DISCUSS")), StopReason.EndTurn, null))
        val end = runBlocking {
            AgentLoop(model, toolDispatcher(LocScreen(), runSpec = spec, miniapps = port), "B", intentJudge = judge).run(task)
        }
        assertEquals("没有去问意图", 0, judge.requests.size)
        return model to end
    }

    private fun ledger() =
        store.create(parseManifest(LEDGER_JSON).getOrThrow(), mapOf("ui/index.html" to LEDGER_HTML.toByteArray()), AppOrigin.Own, null).id

    @Test fun recordingIntoAMiniAppIsNotStrippedAsDiscussion() {
        val id = ledger()
        val (model, end) = run("午饭花了 32 块",
            call("c1", "miniapp_run", """{"id":"$id","action":"add","params":{"amount":32,"note":"午饭"}}"""),
            answerReply("记进账本了"),
        )
        assertTrue(end.toString(), end is TaskState.Succeeded)
        val written = toolResult(model, 1)
        assertTrue(written, "\"ok\":true" in written)
        assertEquals(1, store.engine(id, ZoneOffset.UTC).counts()["entries"])
    }

    @Test fun lookingUpAndUndoingAreNotStrippedEither() {
        val id = ledger()
        val (model, _) = run("刚才那笔记错了，撤掉",
            call("c1", "miniapp_open", """{"id":"$id"}"""),
            call("c2", "miniapp_query", """{"id":"$id","sql":"SELECT _id FROM entries"}"""),
            answerReply("好"),
        )
        assertTrue(toolResult(model, 1), "\"ok\":true" in toolResult(model, 1))
        assertTrue(toolResult(model, 2), "\"ok\":true" in toolResult(model, 2))
    }
}
