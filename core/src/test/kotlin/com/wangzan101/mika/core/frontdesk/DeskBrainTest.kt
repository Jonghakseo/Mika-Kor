// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.frontdesk

import com.wangzan101.mika.core.agent.ContextBuilder
import com.wangzan101.mika.core.agent.ContextKind
import com.wangzan101.mika.core.agent.Turn
import com.wangzan101.mika.core.model.Author
import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import com.wangzan101.mika.core.model.StopReason
import com.wangzan101.mika.core.model.TokenEstimate
import com.wangzan101.mika.core.model.StreamingChatModel
import com.wangzan101.mika.core.model.ToolSpec
import com.wangzan101.mika.core.model.Usage
import com.wangzan101.mika.core.model.usage.ConversationMeter
import com.wangzan101.mika.core.model.usage.ConversationUsage
import com.wangzan101.mika.core.model.usage.UsagePurpose
import com.wangzan101.mika.core.model.usage.UsageSink
import com.wangzan101.mika.core.model.usage.UsageSource
import com.wangzan101.mika.core.model.usage.metered
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeskBrainTest {
    /** Fake streaming model: records the messages it receives each time and replies with a fixed sentence. */
    private class FakeModel(val answer: String = "好的", contextTokens: Int = 8000) : StreamingChatModel {
        override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = contextTokens, reasoning = false)
        val seen = mutableListOf<List<Message>>()
        val systems = mutableListOf<String>()
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>) = error("unused")
        override suspend fun completeStreaming(
            system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit,
        ): ModelReply {
            seen += messages
            systems += system
            onText(answer)
            return ModelReply(listOf(Part.Text(answer)), StopReason.EndTurn, null)
        }
    }

    private class Recorder : ReplyContext {
        val said = StringBuilder()
        override suspend fun say(delta: String) { said.append(delta) }
        override suspend fun callTool(name: String, arguments: JsonObject): JsonObject? = null
    }

    private fun Message.text() = parts.filterIsInstance<Part.Text>().joinToString("") { it.text }

    @Test
    fun noticeIsAddedAsMikaNoteAndAnswered() = runBlocking {
        val model = FakeModel("订好了，七点。")
        val ctx = Recorder()
        LlmBrain(model, "rules", emptyList()).notice("Task A finished: booked", ctx)
        val last = model.seen.single().last()
        assertEquals(Role.User, last.role)
        assertEquals(Author.Mika, last.author)
        assertTrue(last.text().startsWith("[update] "))
        assertEquals("[update] Task A finished: booked", last.text())
        assertEquals("订好了，七点。", ctx.said.toString())
    }

    @Test
    fun seedPutsPriorTurnsBeforeFirstReply() = runBlocking {
        val model = FakeModel()
        val brain = LlmBrain(model, "rules", emptyList())
        brain.seed(listOf(Turn("订日料", "好，我让后面去订", "desk")))
        brain.reply("几点？", Recorder())
        val messages = model.seen.single()
        assertEquals(listOf(Role.User, Role.Assistant, Role.User), messages.map { it.role })
        assertEquals(listOf("订日料", "好，我让后面去订", "几点？"), messages.map { it.text() })
        assertEquals(Author.User, messages[0].author)
    }

    @Test
    fun seedMergesSameRoleNeighboursAndDropsALeadingAssistantMessage() = runBlocking {
        val model = FakeModel()
        val brain = LlmBrain(model, "rules", emptyList())
        // The conversation starts with progress written back by the background tasks (results only, no user's own words), and in the middle there is a turn where the user spoke but got no answer
        brain.seed(listOf(
            Turn("", "任务开始了", "desk"),
            Turn("订日料", "", "desk"),
            Turn("七点的", "好，我让后面去订", "desk"),
            Turn("", "订好了", "desk"),
        ))
        brain.reply("几点？", Recorder())
        val messages = model.seen.single()
        assertEquals(listOf(Role.User, Role.Assistant, Role.User), messages.map { it.role })
        assertEquals(listOf("订日料\n七点的", "好，我让后面去订\n订好了", "几点？"), messages.map { it.text() })
        assertEquals(Author.User, messages[0].author)
    }

    @Test
    fun seedEndingOnUnansweredUserTurnMergesTheNextUserMessage() = runBlocking {
        val model = FakeModel()
        val brain = LlmBrain(model, "rules", emptyList())
        // In the last turn the front desk only dispatched work and said nothing (or failed, or was stopped): the last stored line has only the user's own words
        brain.seed(listOf(Turn("订日料", "好，我让后面去订", "desk"), Turn("再查下天气", "", "desk")))
        brain.reply("几点？", Recorder())
        val messages = model.seen.single()
        assertEquals(listOf(Role.User, Role.Assistant, Role.User), messages.map { it.role })
        assertEquals(listOf("订日料", "好，我让后面去订", "再查下天气\n几点？"), messages.map { it.text() })
        assertEquals(Author.User, messages.last().author)
    }

    @Test
    fun noticeAfterUnansweredUserTurnKeepsRolesAlternating() = runBlocking {
        val model = FakeModel()
        val brain = LlmBrain(model, "rules", emptyList())
        brain.seed(listOf(Turn("再查下天气", "", "desk")))
        brain.notice("Task A finished: sunny", Recorder())
        val messages = model.seen.single()
        assertEquals(listOf(Role.User), messages.map { it.role })
        assertEquals("再查下天气\n[update] Task A finished: sunny", messages.single().text())
        // The entry with the user's own words still counts as said by the user, and is not dropped as a front desk note when history is truncated
        assertEquals(Author.User, messages.single().author)
    }

    @Test
    fun seedAfterHistoryIsIgnored() = runBlocking {
        val model = FakeModel("你好")
        val brain = LlmBrain(model, "rules", emptyList())
        brain.reply("在吗", Recorder())
        brain.seed(listOf(Turn("订日料", "好，我让后面去订", "succeeded")))
        brain.reply("几点？", Recorder())
        assertEquals(listOf("在吗", "你好", "几点？"), model.seen.last().map { it.text() })
    }

    // A long result just written into the conversation, which the user is looking at while asking a follow-up: the latest one carries the full text, older ones are clipped as before
    @Test
    fun seedKeepsTheLatestResultWholeAndClipsOlderOnes() = runBlocking {
        val model = FakeModel()
        val brain = LlmBrain(model, "rules", emptyList())
        val older = "旧".repeat(DESK_RESULT_MAX_CHARS + 500)
        val latest = "新".repeat(DESK_RESULT_MAX_CHARS * 3) + "第八条"
        brain.seed(listOf(
            Turn("查一下上周的", "", "desk"),
            Turn("", older, "desk_report"),
            Turn("再列一份清单", "好，我去列", "desk"),
            Turn("", latest, "desk_report"),
        ))
        brain.reply("第八条是什么？", Recorder())
        val texts = model.seen.single().map { it.text() }
        assertTrue(texts.any { it.endsWith(latest) })
        assertTrue(texts.none { older in it })
        assertTrue(texts.any { older.take(DESK_RESULT_MAX_CHARS / 2) in it })
    }

    /** A clipped result is marked: where it was cut and how long the full text is; for a task's report it says where to read on, and together with the marker it stays within the limit. */
    @Test
    fun seedMarksAClippedResultWithWhereToReadOn() = runBlocking {
        val model = FakeModel()
        val brain = LlmBrain(model, "rules", emptyList())
        val older = "旧".repeat(DESK_RESULT_MAX_CHARS + 500)
        brain.seed(listOf(
            Turn("查一下上周的", "", "desk", deskTasks = listOf("c1")),
            Turn("", older, "desk_report", deskTasks = listOf("c1")),
            Turn("再说一句", "好", "desk"),
        ))
        brain.reply("嗯", Recorder())
        val clipped = model.seen.single().map { it.text() }.single { "旧" in it }
        assertTrue(clipped.length <= DESK_RESULT_MAX_CHARS)
        val shown = clipped.count { it == '旧' }
        assertTrue(clipped.endsWith("[truncated: showing $shown of ${older.length} chars; call ${DeskTools.READ_RESULT} with task_id c1 and offset $shown to read the rest]"))
    }

    @Test
    fun seedClipsEvenTheLatestResultAtItsOwnCap() = runBlocking {
        val model = FakeModel()
        val brain = LlmBrain(model, "rules", emptyList())
        brain.seed(listOf(Turn("列一份很长的", "长".repeat(DESK_SEED_LATEST_MAX_CHARS + 100), "desk")))
        brain.reply("还有吗？", Recorder())
        val text = model.seen.single()[1].text()
        assertTrue(text.length <= DESK_SEED_LATEST_MAX_CHARS)
        // Not a task's report: only marks the truncation and gives no way to read the rest
        assertTrue(text.endsWith("\n[truncated: showing ${text.count { it == '长' }} of ${DESK_SEED_LATEST_MAX_CHARS + 100} chars]"))
    }

    // After a long chat the start of the history is trimmed by count: what was trimmed is folded into a summary note after the history instead of vanishing; the history still starts at a turn the user opened
    @Test
    fun trimmedTurnsAreFoldedIntoATrailingNote() = runBlocking {
        val model = FakeModel()
        val brain = LlmBrain(model, "rules", emptyList())
        brain.seed((1..30).map { Turn("第${it}句", "回${it}句", "desk") })
        brain.reply("我们最开始聊的是什么？", Recorder())
        val messages = model.seen.single()
        // The summary comes after the full history and is marked uncached: it changes every turn and must not invalidate the cache of the history itself
        val summary = messages.last()
        assertEquals(Role.User, summary.role)
        assertEquals(Author.Mika, summary.author)
        assertTrue(summary.text(), summary.uncached)
        assertEquals(ContextKind.PriorTurns, ContextBuilder.kindOf(summary))
        val text = summary.text()
        assertTrue(text, text.contains("The user said: 第1句\nMika replied: 回1句\n"))
        assertTrue(text, text.contains("Mika replied: 回11句\n"))
        assertFalse(text, text.contains("第12句"))
        assertFalse(text, text.contains("left out"))
        // The history itself still runs from a turn the user opened up to this question
        assertEquals(listOf("第12句", "回12句"), messages.subList(0, 2).map { it.text() })
        assertEquals("回30句", messages[messages.lastIndex - 2].text())
        assertEquals("我们最开始聊的是什么？", messages[messages.lastIndex - 1].text())
    }

    // The summary records only what the user said and what Mika replied: no tool calls, no tool results
    @Test
    fun foldedSummaryKeepsOnlyWhatWasSaid() = runBlocking {
        val seen = mutableListOf<List<Message>>()
        var called = false
        val model = object : ChatModel {
            override val name = "desk"
            override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 8000, reasoning = false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                seen += messages
                return if (called) ModelReply(listOf(Part.Text("好了，停了。")), StopReason.EndTurn, null)
                else {
                    called = true
                    ModelReply(listOf(Part.ToolCall("c1", DeskTools.CANCEL, """{"task_id":"t9","words":"停"}""")), StopReason.ToolUse, null)
                }
            }
        }
        val ctx = object : ReplyContext {
            override suspend fun say(delta: String) {}
            override suspend fun callTool(name: String, arguments: JsonObject): JsonObject = buildJsonObject { put("status", "ok") }
        }
        val brain = LlmBrain(model, "rules", emptyList(), maxMessages = 4)
        brain.reply("把那件事停了", ctx)
        brain.reply("谢谢", Recorder())
        // The four messages of the first turn (the user words, the one with the call, the tool result, Mika's reply) are all trimmed; the history holds only this message, followed by the summary
        val messages = seen.last()
        assertEquals(listOf(Role.User, Role.User), messages.map { it.role })
        assertEquals(listOf(Author.User, Author.Mika), messages.map { it.author })
        val summary = messages.last()
        assertTrue(summary.text(), summary.uncached)
        assertEquals(ContextKind.PriorTurns, ContextBuilder.kindOf(summary))
        assertTrue(summary.text(), ContextBuilder.bodyOf(summary)!!.endsWith("The user said: 把那件事停了\nMika replied: 好了，停了。"))
        // The call and its result do not go into the summary
        for (hidden in listOf(DeskTools.CANCEL, "t9", "status")) assertFalse(hidden, hidden in summary.text())
    }

    // A very long chat whose summary does not fit: the opening turns always stay ("what did we first talk about" can be answered), lines are dropped from the middle, and how many turns were left out is stated;
    // a message that is too long keeps only its start. The same for the default budget and a small window (tightened by the window)
    @Test
    fun foldedSummaryKeepsTheOpeningTurnsAndDropsFromTheMiddle() = runBlocking {
        for (window in listOf(0, 8000)) {
            val model = FakeModel(contextTokens = window)
            val brain = LlmBrain(model, "rules", emptyList(), maxMessages = 4)
            val long = "字".repeat(LlmBrain.FOLDED_LINE_MAX_CHARS)
            brain.seed((1..60).map { Turn("第${it}句$long", "回${it}句", "desk") })
            brain.reply("我们最开始聊的是什么？", Recorder())
            val messages = model.seen.single()
            val summary = messages.last()
            assertTrue(summary.text(), summary.uncached)
            assertEquals("我们最开始聊的是什么？", messages[messages.lastIndex - 1].text())
            assertEquals("回60句", messages[messages.lastIndex - 2].text())
            val lines = ContextBuilder.bodyOf(summary)!!.lines().drop(1)
            // The first turn always comes first
            assertTrue(lines.first(), lines.first().startsWith("The user said: 第1句"))
            // Turns left out in between: the count is stated, and after the gap it starts with something the user said and runs up to the turn still in the history
            val gap = lines.indexOfFirst { Regex("^\\(\\d+ turns in between are left out\\.\\)$").matches(it) }
            assertTrue(lines.joinToString("\n"), gap > 0)
            // With the default budget the most recently trimmed turns remain after the gap; in a small window the opening turns fill it, and nothing may remain after the gap
            if (window == 0) {
                assertTrue(lines[gap + 1], lines[gap + 1].startsWith("The user said: "))
                assertEquals("Mika replied: 回59句", lines.last())
            } else assertTrue(lines.drop(gap + 1).firstOrNull()?.startsWith("The user said: ") ?: true)
            // Turns left out = the 59 trimmed turns minus those kept
            val kept = lines.count { it.startsWith("The user said: ") }
            assertEquals("${59 - kept}", Regex("\\d+").find(lines[gap])!!.value)
            // A long message that is kept keeps only its first 300 characters, with the cut marked at the end
            assertEquals("The user said: ".length + LlmBrain.FOLDED_LINE_MAX_CHARS + 1, lines.first().length)
            assertTrue(lines.first(), lines.first().endsWith("…"))
            val size = TokenEstimate.of(listOf(summary))
            assertTrue("$size", size <= if (window > 0) window / 8 else LlmBrain.FOLDED_MAX_TOKENS)
        }
    }

    // With enough budget the opening turns stay whole (all three turns, words and replies), and only the middle is left out
    @Test
    fun openingTurnsStayWholeWhenTheyFit() = runBlocking {
        val model = FakeModel()
        val brain = LlmBrain(model, "rules", emptyList(), maxMessages = 4)
        brain.seed((1..400).map { Turn("第${it}句话说得长一些好占预算", "回${it}句", "desk") })
        brain.reply("嗯", Recorder())
        val lines = ContextBuilder.bodyOf(model.seen.single().last())!!.lines().drop(1)
        val head = (1..LlmBrain.FOLDED_HEAD_TURNS).flatMap { listOf("The user said: 第${it}句话说得长一些好占预算", "Mika replied: 回${it}句") }
        assertEquals(head, lines.take(head.size))
        assertTrue(lines[head.size], lines[head.size].endsWith("turns in between are left out.)"))
    }

    @Test
    fun backgroundIsTrailingNoteNotSystemNorHistory() = runBlocking {
        val model = FakeModel()
        val asked = mutableListOf<String>()
        var version = 0
        val background = DeskBackground { last -> asked += last; "BOARD v${++version}" }
        val brain = LlmBrain(model, "rules", emptyList(), background = background)
        brain.reply("订日料", Recorder())
        brain.notice("Task A started", Recorder())
        brain.reply("几点？", Recorder())

        // system is identical every time, so the cache prefix is stable.
        assertEquals(listOf("rules", "rules", "rules"), model.systems)
        assertEquals(listOf("订日料", "订日料", "几点？"), asked)
        model.seen.forEachIndexed { i, messages ->
            val last = messages.last()
            assertEquals(Role.User, last.role)
            assertEquals(Author.Mika, last.author)
            assertTrue(last.uncached)
            assertTrue(last.text().startsWith(LlmBrain.BACKGROUND_PREFIX))
            assertTrue(last.text().endsWith("BOARD v${i + 1}"))
            // The background is only in the last message; none of the earlier ones (including the previous background) have it.
            messages.dropLast(1).forEach { assertFalse(it.text().contains("BOARD")); assertFalse(it.uncached) }
        }
        // The next prefix is the previous history without the background, continued.
        assertEquals(model.seen[0].dropLast(1), model.seen[1].take(model.seen[0].size - 1))
    }

    @Test
    fun noBackgroundKeepsSystemAsIs() = runBlocking {
        val model = FakeModel()
        LlmBrain(model, "rules", emptyList(), background = DeskBackground { null }).reply("在吗", Recorder())
        LlmBrain(model, "rules", emptyList()).reply("在吗", Recorder())
        assertEquals(listOf("rules", "rules"), model.systems)
        assertEquals(listOf(listOf("在吗"), listOf("在吗")), model.seen.map { m -> m.map { it.text() } })
    }

    @Test
    fun backgroundWithoutUserTurnGetsEmptyText() = runBlocking {
        val model = FakeModel()
        val asked = mutableListOf<String>()
        LlmBrain(model, "rules", emptyList(), background = DeskBackground { asked += it; null }).notice("Task A started", Recorder())
        assertEquals(listOf(""), asked)
    }

    // If the background cannot be drawn (the task board or memory source throws), only this note is missing; this reply still completes as usual.
    @Test
    fun throwingBackgroundDoesNotFailReply() = runBlocking {
        val model = FakeModel()
        val said = Recorder()
        val logged = mutableListOf<String>()
        LlmBrain(model, "rules", emptyList(), background = DeskBackground { error("board broke") }, log = { logged += it })
            .reply("在吗", said)
        assertEquals("好的", said.said.toString())
        assertTrue(logged.single().contains("board broke"))
        assertEquals(listOf(listOf("在吗")), model.seen.map { m -> m.map { it.text() } })
    }

    @Test
    fun meteredReplyWithBackgroundAndToolCallRecordsTokensAndComposition() = runBlocking {
        var call = 0
        val inner = object : StreamingChatModel {
            override val name = "desk-main"
            override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 32_000, reasoning = false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>) = error("unused")
            override suspend fun completeStreaming(
                system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit,
            ): ModelReply = when (++call) {
                1 -> ModelReply(
                    listOf(Part.ToolCall("c1", "desk_dispatch", """{"words":"查天气"}""")),
                    StopReason.ToolUse, Usage(100, 15, 60, cacheReported = true),
                )
                else -> {
                    onText("好，在查。")
                    ModelReply(listOf(Part.Text("好，在查。")), StopReason.EndTurn, Usage(150, 20, 120, cacheReported = true))
                }
            }
        }.metered(UsageSource("p1", "Provider", "desk-main", UsagePurpose.Main), UsageSink { _, _ -> })
        val background = DeskBackground {
            "${DeskBackground.TASKS_HEADING}\n- child-1: running\n\n${DeskBackground.MEMORY_HEADING}\nUser likes tea"
        }
        val tool = ToolSpec("desk_dispatch", "Dispatch background work", "{}")
        var totals = ConversationUsage()
        val meter = ConversationMeter { change -> totals = change(totals) }
        val ctx = object : ReplyContext {
            override suspend fun say(delta: String) {}
            override suspend fun callTool(name: String, arguments: JsonObject): JsonObject =
                buildJsonObject { put("status", "started") }
        }

        withContext(meter) {
            LlmBrain(inner, "You are Mika", listOf(tool), background = background).reply("帮我查天气", ctx)
        }

        assertEquals(250L, totals.input)
        assertEquals(35L, totals.output)
        assertEquals(180L, totals.cached)
        assertEquals(250L, totals.cacheReportedInput)
        val latest = totals.latest!!
        assertEquals("desk-main", latest.model)
        assertEquals(2, latest.step)
        assertEquals(32_000, latest.window)
        assertTrue(latest.instructions > 0)
        assertTrue(latest.dialogue > 0)
        assertTrue(latest.references > 0)
        assertTrue(latest.runtime > 0)
        assertTrue(latest.toolsAndMedia > 0)
    }

    @Test
    fun noticeLateResultAndRecordRequestFlagClassifyAndRespectSetting() = runBlocking {
        val plain = object : ChatModel {
            override val name = "plain-desk"
            override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 16_000, reasoning = false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>) =
                ModelReply(listOf(Part.Text("收到")), StopReason.EndTurn, Usage(80, 10, 40, cacheReported = true))
        }.metered(UsageSource("p1", "Provider", "plain-desk", UsagePurpose.Main), UsageSink { _, _ -> })
        var totals = ConversationUsage()
        val meter = ConversationMeter { change -> totals = change(totals) }

        withContext(meter) {
            LlmBrain(plain, "rules", emptyList(), recordRequest = false).reply("你好", Recorder())
            assertEquals(80L, totals.input)
            assertEquals(10L, totals.output)
            assertNull(totals.latest)

            LlmBrain(plain, "rules", emptyList()).notice("Task A failed", Recorder())
            val noticeSnap = totals.latest!!
            assertEquals("plain-desk", noticeSnap.model)
            assertEquals(1, noticeSnap.step)
            assertEquals(16_000, noticeSnap.window)
            assertTrue(noticeSnap.runtime > 0)
            assertEquals(0L, noticeSnap.references)
            assertEquals(0L, noticeSnap.toolsAndMedia)

            LlmBrain(plain, "rules", emptyList()).lateResult("desk_dispatch", buildJsonObject { put("status", "ok") }, Recorder())
            assertTrue(totals.latest!!.toolsAndMedia > 0)
        }
    }
}
