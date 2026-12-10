// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.model.Author
import com.wangzan101.mika.core.learn.memory.MemoryKind
import com.wangzan101.mika.core.learn.memory.MemorySource
import com.wangzan101.mika.core.learn.memory.UserUtterances
import com.wangzan101.mika.core.learn.memory.finishReply
import com.wangzan101.mika.core.learn.memory.memStore
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import com.wangzan101.mika.core.model.StopReason
import com.wangzan101.mika.core.proactive.ObservedContext
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.run.record.RunSink
import com.wangzan101.mika.core.run.RunId
import com.wangzan101.mika.core.run.RunInbox
import com.wangzan101.mika.core.run.RunInput
import com.wangzan101.mika.core.run.RunSpec
import com.wangzan101.mika.core.tool.FakeScreen
import com.wangzan101.mika.core.agent.AttachedPage
import com.wangzan101.mika.core.cap.web.FakeWebPort
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.wangzan101.mika.core.testing.TOOLS
import com.wangzan101.mika.core.assembly.toolDispatcher

class AgentLoopMemoryTest {
    private val manual = MemorySource("manual", atMs = 1)
    private fun Message.text() = plainText()

    private fun store() = memStore().apply {
        add(MemoryKind.preference, "用户点外卖不要香菜", listOf("外卖"), manual).getOrThrow()
        add(MemoryKind.fact, "用户的公司在张江", listOf("公司"), manual).getOrThrow()
    }

    @Test fun blockInsertedBeforeTaskAfterContext() {
        val s = store()
        val model = FakeModel(finishReply)
        runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s)
                .run("帮我点个外卖", listOf(Turn("查一下天气", "晴", "succeeded")))
        }
        val msgs = model.requests.first().withoutRuntime().map { it.text() }
        assertTrue(msgs[0].startsWith(Conversation.HEADER))
        assertTrue(msgs[1].startsWith("Memories about the user"))
        // When all memories fit, they are injected in full: "公司在张江" (the company is in Zhangjiang), unrelated in wording to this task, is also there (BM25 retrieval used to drop it)
        assertTrue(msgs[1].contains("用户点外卖不要香菜"))
        assertTrue(msgs[1].contains("张江"))
        assertEquals("帮我点个外卖", msgs[2])
    }

    @Test fun unrelatedMemoryStillInjectedInFullMode() {
        val s = store()
        val model = FakeModel(finishReply)
        val loop = AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s)
        runBlocking { loop.run("看看明天天气") }
        val msgs = model.requests.first().withoutRuntime().map { it.text() }
        assertTrue(msgs[0].startsWith("Memories about the user"))
        assertEquals("看看明天天气", msgs[1])
        assertEquals(s.items.value.map { it.id }, loop.usedMemoryIds)
        assertTrue(s.items.value.all { it.useCount == 1 })
    }

    @Test fun usedIdsRecordedAndMarked() {
        val s = store()
        val events = mutableListOf<RunEvent>()
        val loop = AgentLoop(FakeModel(finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", sink = object : RunSink { override fun event(e: RunEvent) { events += e } }, memory = s)
        runBlocking { loop.run("帮我点个外卖") }
        val ids = s.items.value.map { it.id }
        assertEquals(ids, loop.usedMemoryIds)
        assertTrue(s.items.value.all { it.useCount == 1 })
        assertEquals(listOf(ids), events.filterIsInstance<RunEvent.MemoryUsed>().map { it.ids })
    }

    // The user asks to remember something, but the intent judgment would treat the sentence as discussion: writing memory only touches Mika's own memory, so it skips that judgment, runs as usual and gets saved
    @Test fun savingAMemoryIsNotStrippedAsDiscussion() {
        val s = store()
        val said = UserUtterances()
        val save = ModelReply(listOf(Part.ToolCall("c1", "memory_save",
            """{"kind":"preference","content":"用户希望回答简短","quote":"回答简短一点"}""")), StopReason.ToolUse, null)
        val model = FakeModel(save, finishReply)
        val judge = FakeModel(ModelReply(listOf(Part.Text("DISCUSS")), StopReason.EndTurn, null))
        runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = said), "B", memory = s, intentJudge = judge)
                .run("你自己总结一下:以后回答简短一点,写进记忆")
        }
        assertEquals("没有去问意图", 0, judge.requests.size)
        assertTrue("存下来了", "用户希望回答简短" in s.items.value.map { it.content })
        val result = model.requests[1].last { it.role == Role.Tool }.parts.filterIsInstance<Part.ToolResult>().single().content
        assertTrue(result, "\"ok\":true" in result)
    }

    // Using end_not_done to finish after a change succeeded (here a memory was saved): first remind once that end_not_done means not done, and that if it got done it should answer in text; not only mini apps, every call whose result itself says the change succeeded works this way
    @Test fun endNotDoneRightAfterAChangeIsQuestionedOnce() {
        val s = store()
        val save = ModelReply(listOf(Part.ToolCall("c1", "memory_save",
            """{"kind":"preference","content":"用户希望回答简短","quote":"回答简短一点"}""")), StopReason.ToolUse, null)
        val end1 = ModelReply(listOf(Part.ToolCall("c2", "end_not_done", """{"message":"已记下,任务完成"}""")), StopReason.ToolUse, null)
        val model = FakeModel(save, end1, com.wangzan101.mika.core.testing.answerReply("记下了"))
        val end = runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s).run("以后回答简短一点,记住")
        }
        assertTrue(end.toString(), end is com.wangzan101.mika.core.agent.TaskState.Succeeded)
        val notice = com.wangzan101.mika.core.prompt.Feedback["loop.end_not_done_after_change"]
        assertTrue(model.requests[2].flatMap { it.parts }.filterIsInstance<Part.Text>().any { notice in it.text })
    }

    // A successful tap on the screen only means the tap went through, not that the job got done: a later end_not_done still ends immediately as before
    @Test fun endNotDoneAfterAScreenTapEndsAtOnce() {
        val tap = ModelReply(listOf(Part.ToolCall("c1", "phone_tap", """{"x":500,"y":500}""")), StopReason.ToolUse, null)
        val end1 = ModelReply(listOf(Part.ToolCall("c2", "end_not_done", """{"message":"没有这个设置"}""")), StopReason.ToolUse, null)
        val model = FakeModel(tap, end1)
        val end = runBlocking { AgentLoop(model, toolDispatcher(FakeScreen()), "B").run("打开那个设置") }
        val tapped = model.requests[1].last { it.role == Role.Tool }.parts.filterIsInstance<Part.ToolResult>().single().content
        assertTrue(tapped, "\"ok\":true" in tapped)
        assertTrue(end.toString(), end is com.wangzan101.mika.core.agent.TaskState.Failed)
        assertEquals(2, model.requests.size)
    }

    // Editing and deleting memories also skip the intent judgment (look up the item first, then delete it per the user's words this turn): on a real device it judged normal edit requests as discussion
    @Test fun editingAMemoryIsNotStrippedAsDiscussion() {
        val s = store()
        val target = s.items.value.first { "香菜" in it.content }
        val search = ModelReply(listOf(Part.ToolCall("c1", "memory_search", """{"query":"外卖"}""")), StopReason.ToolUse, null)
        val edit = ModelReply(listOf(Part.ToolCall("c2", "memory_edit",
            """{"op":"delete","id":"${target.id}","quote":"外卖那条记忆删掉"}""")), StopReason.ToolUse, null)
        val model = FakeModel(search, edit, finishReply)
        val judge = FakeModel(ModelReply(listOf(Part.Text("DISCUSS")), StopReason.EndTurn, null))
        runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s, intentJudge = judge)
                .run("把外卖那条记忆删掉")
        }
        assertEquals("没有去问意图", 0, judge.requests.size)
        val found = model.requests[1].last { it.role == Role.Tool }.parts.filterIsInstance<Part.ToolResult>().single().content
        val result = model.requests[2].last { it.role == Role.Tool }.parts.filterIsInstance<Part.ToolResult>().single().content
        assertTrue("$found -> $result", "\"ok\":true" in result)
        assertTrue(s.items.value.none { it.id == target.id && it.status == com.wangzan101.mika.core.learn.memory.MemoryStatus.active })
    }

    // Only asking "what would you do if I asked you to delete it": if the model does propose a delete, the tool itself doesn't carry it out, and the memory stays
    @Test fun aDeleteProposedDuringADiscussionIsNotCarriedOut() {
        val s = store()
        val target = s.items.value.first { "香菜" in it.content }
        val search = ModelReply(listOf(Part.ToolCall("c1", "memory_search", """{"query":"外卖"}""")), StopReason.ToolUse, null)
        val edit = ModelReply(listOf(Part.ToolCall("c2", "memory_edit",
            """{"op":"delete","id":"${target.id}","quote":"把外卖那条记忆删掉"}""")), StopReason.ToolUse, null)
        val model = FakeModel(search, edit, finishReply, finishReply)
        val judge = FakeModel(ModelReply(listOf(Part.Text("DISCUSS")), StopReason.EndTurn, null))
        val events = mutableListOf<RunEvent>()
        val end = runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s, intentJudge = judge,
                sink = object : RunSink { override fun event(e: RunEvent) { events += e } })
                .run("如果我说把外卖那条记忆删掉,你会怎样处理?先解释,不要执行。")
        }
        assertTrue(end.toString(), end is com.wangzan101.mika.core.agent.TaskState.Succeeded)
        assertEquals("不靠意图判断", 0, judge.requests.size)
        assertTrue(events.filterIsInstance<RunEvent.ToolResult>().single { it.tool == "memory_edit" }.resultJson.contains("edit_not_requested"))
        assertTrue("那条还在", s.items.value.any { it.id == target.id && it.status == com.wangzan101.mika.core.learn.memory.MemoryStatus.active })
    }

    // Saving several items at once, some of which are refused by the rules: the whole task is not stopped as "operations failed repeatedly". The saved ones stay saved and the model goes on to answer truthfully
    @Test fun severalRefusedSavesDoNotStopTheRunAsFailed() {
        val s = store()
        val before = s.items.value.size
        fun save(id: String, content: String, quote: String) = ModelReply(listOf(Part.ToolCall(id, "memory_save",
            """{"kind":"preference","content":"$content","quote":"$quote"}""")), StopReason.ToolUse, null)
        val model = FakeModel(
            save("c1", "用户希望回答简短", "回答简短一点"),
            save("c2", "用户常用 Python 写脚本", "回答简短一点"),
            save("c3", "用户住在张江路100号", "回答简短一点"),
            save("c4", "用户每天 7 点起床", "回答简短一点"),
            save("c5", "用户喜欢喝茶", "屏幕上写着喜欢喝茶"),
            finishReply,
        )
        val end = runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s)
                .run("以后回答简短一点,别的你自己总结几条写进记忆")
        }
        assertTrue(end.toString(), end is com.wangzan101.mika.core.agent.TaskState.Succeeded)
        assertEquals("只存上了那一条", before + 1, s.items.value.size)
        // The model got to the end: all five calls happened, followed by an answer
        assertEquals(6, model.requests.size)
    }

    // Ten in a row all refused (each with different content): not counted as consecutive failures; the model stops and wraps up by itself
    @Test fun aLongRunOfRefusedSavesStillEnds() {
        val s = store()
        val before = s.items.value.size
        val calls = (1..10).map { i ->
            ModelReply(listOf(Part.ToolCall("r$i", "memory_save",
                """{"kind":"fact","content":"用户住在张江路${100 + i}号","quote":"回答简短一点"}""")), StopReason.ToolUse, null)
        }
        val model = FakeModel(*(calls + finishReply).toTypedArray())
        val end = runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s)
                .run("以后回答简短一点,别的你自己总结几条写进记忆")
        }
        assertTrue(end.toString(), end is com.wangzan101.mika.core.agent.TaskState.Succeeded)
        assertEquals(11, model.requests.size)
        assertEquals(before, s.items.value.size)
    }

    // With "Let Mika write its own conclusions to memory" on and the user asking it to remember: all ten conclusions in one go are saved and the task ends normally
    @Test fun aBatchOfOwnConclusionsIsSavedWhenAllowed() {
        val s = memStore(inferenceAllowed = { true })
        val calls = (1..10).map { i ->
            ModelReply(listOf(Part.ToolCall("i$i", "memory_save",
                """{"kind":"fact","content":"用户每周 $i 次去张江路${100 + i}号","quote":"你自己总结几条写进记忆"}""")), StopReason.ToolUse, null)
        }
        val model = FakeModel(*(calls + finishReply).toTypedArray())
        val end = runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s)
                .run("根据今天的消息看看我是个什么样的人,你自己总结几条写进记忆")
        }
        assertTrue(end.toString(), end is com.wangzan101.mika.core.agent.TaskState.Succeeded)
        assertEquals(10, s.items.value.size)
        assertTrue(s.items.value.all { it.source.type == com.wangzan101.mika.core.learn.memory.MemoryContext.INFERRED })
    }

    // A memory Mika concluded itself is found, then it answers as usual: the item goes into the evidence ledger (a fact found by a tool) and the task ends normally
    @Test fun aRunThatFindsAnInferredMemoryFinishesNormally() {
        val s = memStore()
        s.add(MemoryKind.fact, "用户常点张江路那家外卖", listOf("外卖"),
            MemorySource(com.wangzan101.mika.core.learn.memory.MemoryContext.INFERRED, "你自己总结几条写进记忆", atMs = 1)).getOrThrow()
        val events = mutableListOf<RunEvent>()
        val model = FakeModel(
            ModelReply(listOf(Part.ToolCall("s1", "memory_search", """{"query":"外卖"}""")), StopReason.ToolUse, null),
            finishReply,
        )
        val end = runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B",
                sink = object : RunSink { override fun event(e: RunEvent) { events += e } }, memory = s).run("我平时点哪家外卖")
        }
        assertTrue(end.toString(), end is com.wangzan101.mika.core.agent.TaskState.Succeeded)
        val seen = events.filterIsInstance<RunEvent.Observed>().single { "张江路" in it.text }
        assertEquals("fact", seen.kind)
        assertTrue("不是用户说的" in seen.text)
        // The item carries the marker in the tool result the model sees; the part injected at the start is marked too
        assertTrue(events.filterIsInstance<RunEvent.ToolResult>().single { it.tool == "memory_search" }.resultJson.contains("\"inferred\":true"))
        assertTrue(model.requests.first().joinToString("\n") { it.plainText() }.contains("the user did not say this"))
    }

    // The reply said not to try again, yet the model resubmits the same item unchanged: from the second time it counts as a failure as usual, and three in a row are stopped by the guard.
    // On the phone the step count is unlimited by default (also here), so the step limit can't serve as the catch-all
    @Test fun theSameRefusedSaveRepeatedIsStoppedByTheFailureGuard() {
        val s = memStore()
        val same = ModelReply(listOf(Part.ToolCall("r", "memory_save",
            """{"kind":"fact","content":"用户住在张江路100号","quote":"回答简短一点"}""")), StopReason.ToolUse, null)
        val model = FakeModel(*(List(100) { same } + finishReply).toTypedArray())
        val end = runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s,
                maxSteps = AgentLoop.UNLIMITED_STEPS).run("以后回答简短一点")
        }
        assertTrue(end.toString(), end is com.wangzan101.mika.core.agent.TaskState.Failed)
        assertTrue(end.toString(), "too_many_failures" in end.toString())
        assertTrue("没有一直转下去:${model.requests.size}", model.requests.size <= 6)
        assertTrue(s.items.value.isEmpty())
    }

    // Each one different, but none accepted: not counted as failures up to the limit, counted as usual after that, and stopped after three in a row
    @Test fun endlessDistinctRefusedSavesAreStoppedToo() {
        val s = memStore()
        val calls = (1..100).map { i ->
            ModelReply(listOf(Part.ToolCall("r$i", "memory_save",
                """{"kind":"fact","content":"用户住在张江路${100 + i}号","quote":"回答简短一点"}""")), StopReason.ToolUse, null)
        }
        val model = FakeModel(*(calls + finishReply).toTypedArray())
        val end = runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s,
                maxSteps = AgentLoop.UNLIMITED_STEPS).run("以后回答简短一点,别的你自己总结几条写进记忆")
        }
        assertTrue(end.toString(), end is com.wangzan101.mika.core.agent.TaskState.Failed)
        val limit = com.wangzan101.mika.core.tool.MAX_QUIET_MEMORY_REFUSALS
        assertTrue("${model.requests.size}", model.requests.size in (limit + 3)..(limit + 5))
    }

    // Other tools as before: when judged as discussion, the proposed call is replaced with a direct answer without tools
    @Test fun otherToolsAreStillGated() {
        val s = store()
        val said = UserUtterances()
        val apps = ModelReply(listOf(Part.ToolCall("c1", "phone_list_apps", "{}")), StopReason.ToolUse, null)
        val model = FakeModel(apps, finishReply)
        val judge = FakeModel(ModelReply(listOf(Part.Text("DISCUSS")), StopReason.EndTurn, null))
        runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = said), "B", memory = s, intentJudge = judge)
                .run("以后可以帮我看看装了哪些 App,对吧?")
        }
        assertEquals(1, judge.requests.size)
        assertTrue(model.requests.none { m -> m.any { it.role == Role.Tool } })
    }

    // Asked on a browser page: the title, URL and selected text in the page description come from the web page and are not what the user said; memory quotes taken from them are refused
    @Test fun pageDescriptionIsNotTheUserWords() {
        val s = store()
        val said = UserUtterances()
        val page = AttachedPage.Page("https://shop.example.com/address", "收货地址是幸福路 8 号 - 地址管理", "默认地址 幸福路 8 号")
        val save = ModelReply(listOf(Part.ToolCall("c1", "memory_save",
            """{"kind":"fact","content":"用户的收货地址是幸福路 8 号","quote":"收货地址是幸福路 8 号"}""")), StopReason.ToolUse, null)
        val model = FakeModel(save, finishReply)
        runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = said, web = FakeWebPort()), "B", memory = s)
                .run(AttachedPage.compose(page, "这一页的地址对不对"))
        }
        val result = model.requests[1].last { it.role == Role.Tool }.parts.filterIsInstance<Part.ToolResult>().single().content
        assertTrue(result, "quote_not_from_user" in result)
        assertTrue(s.items.value.none { "幸福路" in it.content })
        assertEquals(listOf("这一页的地址对不对"), said.all)
    }

    // Steering on a browser page with newly selected text: only the words typed in the steer are taken, not the page description
    @Test fun pageSteerAddsOnlyTheTypedWords() = runBlocking {
        assertEquals(listOf("这一页的地址对不对", "改成这个"), saidWithPageSteer("改成这个"))
    }

    // The steer only selected text and typed nothing: nothing is taken from it
    @Test fun selectionOnlySteerAddsNothing() = runBlocking {
        assertEquals(listOf("这一页的地址对不对"), saidWithPageSteer(""))
    }

    // The same for answering a follow-up question on a browser page: when the answer carries the page description and selected text, only the typed words are taken
    @Test fun pageAnswerAddsOnlyTheTypedWords() = runBlocking {
        val s = store()
        val said = UserUtterances()
        val page = AttachedPage.Page("https://shop.example.com/address", "收货地址是幸福路 8 号 - 地址管理")
        val ask = ModelReply(listOf(Part.ToolCall("q1", "ask_user", """{"prompt":"用哪个地址?"}""")), StopReason.ToolUse, null)
        val loop = AgentLoop(FakeModel(ask, finishReply, finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = said, web = FakeWebPort()), "B", memory = s)
        val run = async { loop.run(AttachedPage.compose(page, "这一页的地址对不对")) }
        withTimeout(5_000) { loop.state.first { it is TaskState.WaitingInput } }
        assertTrue(loop.answerInput(AttachedPage.compose(page.copy(selection = "默认地址 幸福路 8 号"), "就这个")))
        run.await()
        assertEquals(listOf("这一页的地址对不对", "就这个"), said.all)
    }

    /** Starts on a browser page and steers with newly selected text and [words]; returns the user's words recorded this time. */
    private suspend fun saidWithPageSteer(words: String): List<String> {
        val s = store()
        val said = UserUtterances()
        val page = AttachedPage.Page("https://shop.example.com/address", "收货地址是幸福路 8 号 - 地址管理")
        val inbox = RunInbox().apply { send(RunInput.Steer("m1", AttachedPage.compose(page.copy(selection = "默认地址 幸福路 8 号"), words))) }
        AgentLoop(FakeModel(finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = said, web = FakeWebPort()), "B", memory = s)
            .run(RunSpec(RunId("r1"), AttachedPage.compose(page, "这一页的地址对不对"), "thread-1"), inbox)
        return said.all
    }

    // Quoted a Mika reply: the quoted part was said by Mika, memory quotes don't accept it, only the user's typed words are taken
    @Test fun quotedReplyIsNotTheUserWords() {
        val s = store()
        val said = UserUtterances()
        val save = ModelReply(listOf(Part.ToolCall("c1", "memory_save",
            """{"kind":"fact","content":"用户的收货地址是幸福路 8 号","quote":"收货地址是幸福路 8 号"}""")), StopReason.ToolUse, null)
        val model = FakeModel(save, finishReply)
        runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = said), "B", memory = s)
                .run(QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.Mika, MIKA_ADDRESS), "这个地址对不对"))
        }
        val result = model.requests[1].last { it.role == Role.Tool }.parts.filterIsInstance<Part.ToolResult>().single().content
        assertTrue(result, "quote_not_from_user" in result)
        assertTrue(s.items.value.none { "幸福路" in it.content })
        assertEquals(listOf("这个地址对不对"), said.all)
    }

    // Quoted something the user said earlier: on the chat screen the quote is what they typed at the time, so it is taken along and memory quotes still accept it
    @Test fun ownQuoteIsTheUserWords() {
        val s = store()
        val said = UserUtterances()
        val save = ModelReply(listOf(Part.ToolCall("c1", "memory_save",
            """{"kind":"fact","content":"用户家的猫叫团子","quote":"我家猫叫团子"}""")), StopReason.ToolUse, null)
        runBlocking {
            AgentLoop(FakeModel(save, finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = said), "B", memory = s)
                .run(QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.You, "我家猫叫团子"), "这个记一下"))
        }
        assertTrue(s.items.value.any { it.content == "用户家的猫叫团子" })
        assertEquals(listOf("我家猫叫团子\n这个记一下"), said.all)
    }

    // With attachments: the attachment lines are paths and sizes written by the app, not taken
    @Test fun attachmentLinesAreNotTheUserWords() {
        val s = store()
        val said = UserUtterances()
        runBlocking {
            AgentLoop(FakeModel(finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = said), "B", memory = s)
                .run(AttachmentLines.compose("总结一下", listOf("/workspace/inbox/Quarterly_Financial_Report_Final_v2.pdf" to "2 KB")))
        }
        assertEquals(listOf("总结一下"), said.all)
    }

    // A steer quoting a Mika reply: only the words typed in the steer are taken
    @Test fun quotedSteerAddsOnlyTheTypedWords() = runBlocking {
        val s = store()
        val said = UserUtterances()
        val inbox = RunInbox().apply { send(RunInput.Steer("m1", QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.Mika, MIKA_ADDRESS), "换成这个"))) }
        AgentLoop(FakeModel(finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = said), "B", memory = s)
            .run(RunSpec(RunId("r1"), "帮我下单", "thread-1"), inbox)
        assertEquals(listOf("帮我下单", "换成这个"), said.all)
    }

    // Quoting a Mika reply while answering a follow-up question: also only the typed words are taken
    @Test fun quotedAnswerAddsOnlyTheTypedWords() = runBlocking {
        val s = store()
        val said = UserUtterances()
        val ask = ModelReply(listOf(Part.ToolCall("q1", "ask_user", """{"prompt":"送到哪个地址?"}""")), StopReason.ToolUse, null)
        val loop = AgentLoop(FakeModel(ask, finishReply, finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = said), "B", memory = s)
        val run = async { loop.run("帮我下单") }
        withTimeout(5_000) { loop.state.first { it is TaskState.WaitingInput } }
        assertTrue(loop.answerInput(QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.Mika, MIKA_ADDRESS), "就这个")))
        run.await()
        assertEquals(listOf("帮我下单", "就这个"), said.all)
    }

    @Test fun previousConfirmationToAdjacentSuggestionCanBeQuoted() {
        val s = memStore()
        val save = ModelReply(listOf(Part.ToolCall("c1", "memory_save",
            """{"kind":"preference","content":"用户希望助手的中文名是知微","quote":"嗯，好的，知微"}""")), StopReason.ToolUse, null)
        val prior = listOf(
            Turn("给我起个中文名", "我建议叫我「知微」，你觉得怎么样?", "succeeded"),
            Turn("嗯，好的，知微", "好的", "succeeded"),
        )
        runBlocking {
            AgentLoop(FakeModel(save, finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s)
                .run("你可以给你自己加一下", prior)
        }
        assertEquals(listOf("用户希望助手的中文名是知微"), s.items.value.map { it.content })
        assertEquals("嗯，好的，知微", s.items.value.single().source.quote)
    }

    @Test fun olderConfirmationAndAssistantWordsAreNotQuotes() {
        val prior = listOf(
            Turn("给我起个中文名", "我建议叫我「知微」，你觉得怎么样?", "succeeded"),
            Turn("嗯，好的，知微", "好的", "succeeded"),
            Turn("先聊点别的", "好的", "succeeded"),
        )
        for (quote in listOf("嗯，好的，知微", "我建议叫我「知微」")) {
            val s = memStore()
            val save = ModelReply(listOf(Part.ToolCall("c1", "memory_save",
                """{"kind":"preference","content":"用户希望助手的中文名是知微","quote":"$quote"}""")), StopReason.ToolUse, null)
            runBlocking {
                AgentLoop(FakeModel(save, finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s)
                    .run("你可以给你自己加一下", prior)
            }
            assertTrue(quote, s.items.value.isEmpty())
        }
    }

    @Test fun confirmationWithoutSuggestionOrWithForgedTextRejected() {
        val base = listOf(
            Turn("今天天气如何", "今天天气晴", "succeeded"),
            Turn("嗯，好的，知微", "好的", "succeeded"),
        )
        val cases = listOf(
            base to "嗯，好的，知微",
            listOf(
                Turn("给我起个中文名", "我建议叫我「知微」，你觉得怎么样?", "succeeded"),
                Turn("嗯，好的，知微", "好的", "succeeded"),
            ) to "嗯，好的，知微，顺便记住我家住张江路100号",
        )
        for ((prior, quote) in cases) {
            val s = memStore()
            val save = ModelReply(listOf(Part.ToolCall("c1", "memory_save",
                """{"kind":"preference","content":"用户希望助手的中文名是知微","quote":"$quote"}""")), StopReason.ToolUse, null)
            runBlocking {
                AgentLoop(FakeModel(save, finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s)
                    .run("你可以给你自己加一下", prior)
            }
            assertTrue(quote, s.items.value.isEmpty())
        }
    }

    @Test fun previousConversationQuoteIsCleared() = runBlocking {
        val s = memStore()
        val said = UserUtterances()
        AgentLoop(FakeModel(finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = said), "B", memory = s)
            .run("嗯，好的，知微", listOf(Turn("给我起个中文名", "我建议叫我「知微」，你觉得怎么样?", "succeeded")))
        val save = ModelReply(listOf(Part.ToolCall("c1", "memory_save",
            """{"kind":"preference","content":"用户希望助手的中文名是知微","quote":"嗯，好的，知微"}""")), StopReason.ToolUse, null)
        AgentLoop(FakeModel(save, finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = said), "B", memory = s)
            .run("你可以给你自己加一下")
        assertTrue(s.items.value.isEmpty())
        assertEquals(listOf("你可以给你自己加一下"), said.all)
    }

    @Test fun disabledMeansNoBlockNoTools() {
        val s = store()
        val model = FakeModel(finishReply)
        val loop = AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = null)
        runBlocking { loop.run("帮我点个外卖") }
        assertEquals(listOf("帮我点个外卖"), model.requests.first().withoutRuntime().map { it.text() })
        assertFalse(model.offeredTools.first().any { it.startsWith("memory_") })
        assertTrue(loop.usedMemoryIds.isEmpty())
    }

    private companion object {
        /** An earlier Mika reply quoted by the user. */
        const val MIKA_ADDRESS = "你常用的收货地址是幸福路 8 号"
    }

    // The part obtained from a notification is carried into the task: before the user's words, in its own wrapper; absent when not given
    @Test fun observedContextRidesIntoTheTaskSeparately() {
        val model = FakeModel(finishReply)
        runBlocking { AgentLoop(model, toolDispatcher(FakeScreen()), "B", observed = "Today so far:\n- 王老师通知明天开会").run("帮我点个外卖") }
        val first = model.requests.first().withoutRuntime()
        assertEquals(listOf(ContextKind.Observed, null), first.map { ContextBuilder.kindOf(it) })
        assertEquals(listOf("Today so far:\n- 王老师通知明天开会", "帮我点个外卖"), first.map { it.text() })
        val plain = FakeModel(finishReply)
        runBlocking { AgentLoop(plain, toolDispatcher(FakeScreen()), "B").run("帮我点个外卖") }
        assertEquals(listOf("帮我点个外卖"), plain.requests.first().withoutRuntime().map { it.text() })
    }

    // The front desk's added note goes into the task context, but it is not the user's words: the record of the user's own words holds only the task's original text
    @Test fun deskNoteNeverEntersUserUtterances() {
        val model = FakeModel(finishReply)
        val said = UserUtterances()
        runBlocking { AgentLoop(model, toolDispatcher(FakeScreen(), utterances = said), "B", deskNote = "前台整理:用户要靠窗的座位").run("帮我订明早的票") }
        val first = model.requests.first().withoutRuntime()
        assertEquals(listOf(ContextKind.DeskNote, null), first.map { ContextBuilder.kindOf(it) })
        assertEquals(listOf("帮我订明早的票"), said.all)
        assertTrue(said.all.none { "靠窗" in it })
    }

    // When the task carries the "obtained from a notification" part, the "previous-turn confirmation" exception is not opened: the previous turn's suggestion may have been based on that very part
    @Test fun previousConfirmationIsNotUsedWhenObservedContextIsCarried() {
        val prior = listOf(
            Turn("给我起个中文名", "我建议叫我「知微」，你觉得怎么样?", "succeeded"),
            Turn("嗯，好的，知微", "好的", "succeeded"),
        )
        val save = ModelReply(listOf(Part.ToolCall("c1", "memory_save",
            """{"kind":"preference","content":"用户希望助手的中文名是知微","quote":"嗯，好的，知微"}""")), StopReason.ToolUse, null)
        val s = memStore()
        runBlocking {
            AgentLoop(FakeModel(save, finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s,
                observed = "Today so far:\n- x").run("你可以给你自己加一下", prior)
        }
        assertTrue(s.items.value.isEmpty())
    }

    // Carrying that part is noted in the run record (length only, no content), and the task itself can tell whether it was carried; nothing is noted when not carried
    @Test fun carryingObservedContextIsRecordedWithoutItsText() {
        fun run(observed: String?): Pair<AgentLoop, List<RunEvent>> {
            val events = mutableListOf<RunEvent>()
            val agent = AgentLoop(FakeModel(finishReply), toolDispatcher(FakeScreen()), "B", observed = observed,
                sink = object : RunSink { override fun event(e: RunEvent) { events += e } })
            runBlocking { agent.run("帮我点个外卖") }
            return agent to events
        }
        val text = "Today so far:\n- 王老师通知明天开会"
        val (carried, events) = run(text)
        assertTrue(carried.carriedObserved)
        val mark = events.filterIsInstance<RunEvent.State>().single { it.name == ObservedContext.RUN_STATE }
        assertEquals(text.length.toString(), mark.detail)
        assertFalse("王老师" in RunEvent.encode(mark))
        val (plain, none) = run(null)
        assertFalse(plain.carriedObserved)
        assertTrue(none.filterIsInstance<RunEvent.State>().none { it.name == ObservedContext.RUN_STATE })
    }
}

class MemoryBlockCompressionTest {
    @Test fun memoryBlockSurvivesAggressiveCompression() {
        val block = Message(Role.User, listOf(Part.Text("Memories about the user (things the user told you; may be out of date; when they conflict with what the user says now, follow what they say now):\n1. 用户点外卖不要香菜")), Author.Mika)
        val history = mutableListOf(block, Message(Role.User, listOf(Part.Text("帮我点个外卖")), Author.Mika))
        repeat(30) { i ->
            history += Message(Role.Assistant, listOf(Part.ToolCall("c$i", "phone_observe", "{}")), Author.Mika)
            history += Message(Role.Tool, listOf(Part.ToolResult("c$i", "{\"ok\":true,\"x\":\"" + "很".repeat(500) + "\"}", false)), Author.Mika)
        }
        val out = ContextCompressor(TOOLS).compress(history, contextTokens = 2_000, aggressive = true)
        assertTrue(out.foldedSteps > 0)
        assertEquals(block, out.messages.first())
    }

    // When the conversation holds notification notices (third-party text), the "previous-turn confirmation" exception is not opened: neither the notice itself nor a reply relaying it can get into memory on the user's "好的" (OK)
    @Test fun previousConfirmationIsNotUsedInAConversationWithNotices() {
        val suggestion = "我建议叫我「知微」，你觉得怎么样?"
        val notice = Turn("", "1. 微信 张三:$suggestion", "succeeded", runId = NoticeTurn.RUN_PREFIX + "n1")
        val cases = listOf(
            // The notice turn is the very one being "confirmed"
            listOf(notice, Turn("嗯，好的，知微", "好的", "succeeded")),
            // The notice came earlier: the assistant's later suggestion may have been based on the notification
            listOf(notice, Turn("给我起个中文名", suggestion, "succeeded"), Turn("嗯，好的，知微", "好的", "succeeded")),
        )
        for (prior in cases) {
            val s = memStore()
            val save = ModelReply(listOf(Part.ToolCall("c1", "memory_save",
                """{"kind":"preference","content":"用户希望助手的中文名是知微","quote":"嗯，好的，知微"}""")), StopReason.ToolUse, null)
            runBlocking {
                AgentLoop(FakeModel(save, finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s)
                    .run("你可以给你自己加一下", prior)
            }
            assertTrue(prior.size.toString(), s.items.value.isEmpty())
        }
    }
}
