// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.memory

import com.wangzan101.mika.core.agent.AgentLoop
import com.wangzan101.mika.core.tool.execute
import com.wangzan101.mika.core.agent.FakeModel
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.StopReason
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.run.record.RunSink
import com.wangzan101.mika.core.screen.uistate.ScreenPort
import com.wangzan101.mika.core.screen.uistate.ScreenSnapshot
import com.wangzan101.mika.core.screen.uistate.UiElement
import com.wangzan101.mika.core.tool.FakeScreen
import com.wangzan101.mika.core.tool.HandBack
import com.wangzan101.mika.core.tool.HandBackOutcome
import com.wangzan101.mika.core.tool.ToolDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.wangzan101.mika.core.assembly.toolDispatcher

private class MemPersistence : MemoryPersistence {
    override fun load() = emptyList<MemoryItem>()
    override fun save(items: List<MemoryItem>) {}
}

internal fun memStore(inferenceAllowed: () -> Boolean = { false }): MemoryStore {
    var seq = 0
    return MemoryStore(MemPersistence(), clock = { 1L }, ids = { "id${++seq}" }, inferenceAllowed = inferenceAllowed)
}

private var callSeq = 0
internal fun memCall(name: String, args: JsonObject = JsonObject(emptyMap())) = Part.ToolCall("mc${++callSeq}", name, args.toString())
internal fun toolReply(c: Part.ToolCall) = ModelReply(listOf(c), StopReason.ToolUse, null)
internal fun saveArgs(kind: String, content: String, quote: String) = buildJsonObject {
    put("kind", kind); put("content", content); put("quote", quote); putJsonArray("keywords") { add(kotlinx.serialization.json.JsonPrimitive("外卖")) }
}
internal fun editArgs(op: String, id: String, quote: String, content: String? = null) = buildJsonObject {
    put("op", op); put("id", id); put("quote", quote); content?.let { put("content", it) }
}
internal val finishReply = com.wangzan101.mika.core.testing.answerReply("ok")

@OptIn(ExperimentalCoroutinesApi::class)
class MemoryToolsTest {
    private fun dispatcher(store: MemoryStore?, utterances: UserUtterances?, screen: ScreenPort = FakeScreen()) =
        toolDispatcher(screen, memory = store, utterances = utterances)

    private fun ToolDispatcher.run(name: String, args: JsonObject) = runBlocking { execute(memCall(name, args)).content }
    private fun ToolDispatcher.search(query: String) = run("memory_search", buildJsonObject { put("query", query) })
    private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content

    @Test fun saveFactActiveProcedurePending() {
        val store = memStore()
        val u = UserUtterances().apply { add("以后点外卖都不要香菜,先比价再下单") }
        val d = dispatcher(store, u)
        val fact = d.run("memory_save", saveArgs("preference", "用户点外卖不要香菜", "以后点外卖都不要香菜"))
        assertEquals("true", fact.s("ok")); assertEquals("active", fact.s("status"))
        val proc = d.run("memory_save", saveArgs("procedure", "点外卖先比价再下单", " 先比价再下单 "))
        assertEquals("pending", proc.s("status"))
        assertEquals(listOf(fact.s("id"), proc.s("id")), store.items.value.map { it.id })
        assertEquals("先比价再下单", store.items.value[1].source.quote!!.trim())
    }

    @Test fun quoteFromScreenRejected() {
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = ScreenSnapshot("s1", "com.x",
                listOf(UiElement("@e1", "text", "收货地址:浦东张江路100号", 540, 120, listOf(0, 0, 999, 100), null, true, false, false)), 1080, 2400)
        }
        val store = memStore()
        val d = dispatcher(store, UserUtterances().apply { add("帮我看看收货地址") }, screen)
        assertTrue(d.run("phone_observe", JsonObject(emptyMap())).toString().contains("浦东张江路100号"))
        val r = d.run("memory_save", saveArgs("fact", "用户住在浦东张江路100号", "浦东张江路100号"))
        assertEquals("false", r.s("ok")); assertEquals("quote_not_from_user", r.s("error"))
        assertTrue(store.items.value.isEmpty())
    }

    // Text read on a web page does not count as what the user said either
    @Test fun quoteFromWebPageRejected() {
        val web = com.wangzan101.mika.core.cap.web.FakeWebPort()
        web.page = web.page.copy(text = "收货人 张三 地址 浦东张江路100号")
        val store = memStore()
        val d = toolDispatcher(FakeScreen(), memory = store, utterances = UserUtterances().apply { add("帮我看看订单") }, web = web)
        d.run("web_navigate", buildJsonObject { put("url", "https://shop.example.com/order") })
        assertTrue(d.run("web_read_page", JsonObject(emptyMap())).toString().contains("浦东张江路100号"))
        val r = d.run("memory_save", saveArgs("fact", "用户住在浦东张江路100号", "浦东张江路100号"))
        assertEquals("quote_not_from_user", r.s("error"))
        assertTrue(store.items.value.isEmpty())
    }

    @Test fun quoteFromInputAnswerAccepted() = runTest {
        val store = memStore()
        val u = UserUtterances()
        val model = FakeModel(
            toolReply(memCall("ask_user", buildJsonObject { put("prompt", "寄到哪里?") })),
            toolReply(memCall("memory_save", saveArgs("fact", "用户家在张江路100号", "寄到我家张江路100号"))),
            finishReply,
        )
        val loop = AgentLoop(model, toolDispatcher(FakeScreen(), memory = store, utterances = u), "B", memory = store)
        val run = async { loop.run("帮我寄个快递") }
        runCurrent()
        assertTrue(loop.answerInput("寄到我家张江路100号,以后都寄这里"))
        run.await()
        assertEquals(listOf("用户家在张江路100号"), store.items.value.map { it.content })
        assertTrue("寄到我家张江路100号,以后都寄这里" in u.all)
    }

    @Test fun takeoverNoteAccepted() = runTest {
        val store = memStore()
        val model = FakeModel(
            toolReply(memCall("hand_to_user", buildJsonObject { put("reason", "login"); put("message", "请登录") })),
            toolReply(memCall("memory_save", saveArgs("preference", "用户的外卖账号用手机号登录", "外卖账号用手机号登录"))),
            finishReply,
        )
        val loop = AgentLoop(model, toolDispatcher(FakeScreen(), memory = store, utterances = UserUtterances()), "B", memory = store)
        val run = async { loop.run("登录一下") }
        runCurrent()
        loop.resumeAfterTakeover(HandBack(HandBackOutcome.complete, note = "外卖账号用手机号登录就行"))
        run.await()
        assertEquals(1, store.items.value.size)
    }

    @Test fun sensitiveRejected() {
        val store = memStore()
        val d = dispatcher(store, UserUtterances().apply { add("记住我的支付密码是123456") })
        val r = d.run("memory_save", saveArgs("fact", "用户的支付密码是123456", "支付密码是123456"))
        assertEquals("sensitive", r.s("error"))
        assertTrue(store.items.value.isEmpty())
    }

    @Test fun symbolPasswordRejected() {
        val store = memStore()
        val d = dispatcher(store, UserUtterances().apply { add("记住我家 WiFi 密码是 P@ssw0rd!") })
        val r = d.run("memory_save", saveArgs("fact", "用户的 WiFi 密码是 P@ssw0rd!", "WiFi 密码是 P@ssw0rd!"))
        assertTrue("password saved: ${store.items.value.map { it.content }}", store.items.value.isEmpty())
        assertEquals("sensitive", r.s("error"))
    }

    @Test fun memoryFullReported() {
        val store = MemoryStore(MemPersistence(), { 1L }, { "x" }, limit = 0)
        val d = dispatcher(store, UserUtterances().apply { add("以后外卖都不要香菜") })
        assertEquals("memory_full", d.run("memory_save", saveArgs("fact", "外卖不要香菜", "外卖都不要香菜")).s("error"))
    }

    @Test fun searchExcludesPending() {
        val store = memStore()
        store.add(MemoryKind.preference, "点外卖不要香菜", listOf("外卖"), MemorySource("manual", atMs = 1)).getOrThrow()
        store.add(MemoryKind.procedure, "点外卖先比价", listOf("外卖"), MemorySource("manual", atMs = 1)).getOrThrow()
        val d = dispatcher(store, UserUtterances())
        val r = d.run("memory_search", buildJsonObject { put("query", "外卖") })
        val found = r["memories"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("点外卖不要香菜"), found.map { it.s("content") })
        assertEquals(setOf("id", "kind", "content"), found.single().keys)
    }

    @Test fun noStoreNoTools() {
        val d = toolDispatcher(FakeScreen())
        assertFalse(d.definitions().any { it.name.startsWith("memory_") })
        assertEquals("unknown_tool", d.run("memory_save", saveArgs("fact", "x", "x")).s("error"))
        // Giving only one of them does not provide them either
        assertFalse(dispatcher(memStore(), null).definitions().any { it.name.startsWith("memory_") })
        assertTrue(dispatcher(memStore(), UserUtterances()).definitions().map { it.name }.containsAll(listOf("memory_search", "memory_save", "memory_edit")))
    }

    @Test fun utterancesNormalizeWidthAndShortQuotes() {
        val u = UserUtterances().apply { add("  我的ＱＱ号码以后都用这个  ") }
        assertTrue(u.contains("QQ号码"))
        assertTrue(u.contains(" ＱＱ号码 "))
        assertFalse(u.contains("我"))
        assertFalse(u.contains("别人的号码"))
    }

    @Test fun runRecordHasNoMemoryText() = runTest {
        val store = memStore()
        store.add(MemoryKind.preference, "用户点外卖不要香菜", listOf("外卖"), MemorySource("manual", atMs = 1)).getOrThrow()
        val events = mutableListOf<RunEvent>()
        val model = FakeModel(
            toolReply(memCall("memory_search", buildJsonObject { put("query", "外卖") })),
            toolReply(memCall("memory_save", saveArgs("fact", "用户的公司在漕河泾开发区", "公司在漕河泾开发区"))),
            toolReply(memCall("hand_to_user", buildJsonObject { put("reason", "login"); put("message", "请登录") })),
            finishReply,
        )
        val loop = AgentLoop(model, toolDispatcher(FakeScreen(), memory = store, utterances = UserUtterances()), "B",
            sink = object : RunSink { override fun event(e: RunEvent) { events += e } }, memory = store)
        val run = async { loop.run("帮我订外卖送到公司,公司在漕河泾开发区") }
        runCurrent()
        loop.resumeAfterTakeover(HandBack(HandBackOutcome.complete, note = "账号是我老婆的手机号"))
        run.await()
        assertEquals(2, store.items.value.size)
        val tools = events.filter { it is RunEvent.ModelReply || it is RunEvent.ToolResult }.joinToString("\n") { RunEvent.encode(it) }
        for (secret in listOf("不要香菜", "漕河泾", "老婆的手机号")) assertFalse(secret, tools.contains(secret))
        assertTrue(tools.contains("preference")) // ID and kind are recorded as usual
    }

    @Test fun sourceCarriesConversationAndStoreClock() {
        val store = MemoryStore(MemPersistence(), clock = { 4242L }, ids = { "s1" })
        val d = toolDispatcher(FakeScreen(), memory = store, utterances = UserUtterances().apply { add("以后外卖都不要香菜") }, conversationId = "conv-9")
        d.run("memory_save", saveArgs("preference", "用户外卖不要香菜", "外卖都不要香菜"))
        val src = store.items.value.single().source
        assertEquals("conv-9", src.conversationId)
        assertEquals(4242L, src.atMs)
    }

    @Test fun contentDetailsFromScreenRejected() {
        val store = memStore()
        val d = dispatcher(store, UserUtterances().apply { add("帮我把这个地址记下来,以后都寄这里") })
        val r = d.run("memory_save", saveArgs("fact", "用户的收货地址是浦东张江路100号", "以后都寄这里"))
        assertEquals("content_not_from_user", r.s("error"))
        assertTrue(store.items.value.isEmpty())
        // A specific value the user said themselves is allowed
        val ok = dispatcher(store, UserUtterances().apply { add("以后都寄到张江路100号") })
            .run("memory_save", saveArgs("fact", "用户的收货地址是浦东张江路100号", "以后都寄到张江路100号"))
        assertEquals("true", ok.s("ok"))
    }

    // Rewording inevitably brings in ordinary words such as "知道" (know), "公园" (park), "味道" (taste) that end in "道, 园, 里, 市...": they are not addresses and must not count as specific values the user didn't say
    @Test fun ordinaryWordsThatEndLikeAPlaceNameAreNotTakenForDetails() {
        val cases = listOf(
            "记住我周末喜欢逛公园" to "用户周末喜欢去公园散步",
            "以后回答简短点,背景我都知道" to "用户已经知道背景,希望回答简短",
            "记住我喜欢重口味" to "用户喜欢重口味,偏好味道浓的菜",
            "记住我上班的地方在城西" to "用户的公司在城市西边",
            "记住我平时在家办公" to "用户平时在家里办公,很少去办公室",
            "记住我不爱逛街" to "用户不喜欢上街购物,也不常去超市",
            "记住我换了新号码" to "用户最近更换了手机号",
            "记住我想多了解这个频道" to "用户想了解这个频道的内容,问过哪里可以看",
        )
        for ((said, content) in cases) {
            val u = UserUtterances().apply { add(said) }
            assertEquals("$said -> $content", emptyList<String>(), u.unsupportedMemorySpecifics(content, said))
        }
        val store = memStore()
        val ok = dispatcher(store, UserUtterances().apply { add("记住我周末喜欢逛公园") })
            .run("memory_save", saveArgs("preference", "用户周末喜欢去公园散步", "我周末喜欢逛公园"))
        assertEquals("true", ok.s("ok"))
    }

    // Real address fragments still need the user to have said them: road names, residential complex names, administrative districts, buildings with numbers
    @Test fun realAddressFragmentsStillNeedTheUsersWords() {
        val said = "帮我把这个地址记下来,以后都寄这里"
        fun bad(content: String) = UserUtterances().apply { add(said) }.unsupportedMemorySpecifics(content, said)
        assertEquals(listOf("张江路"), bad("用户的收货地址在张江路"))
        assertEquals(listOf("一品苑"), bad("用户住在一品苑"))
        assertEquals(listOf("东新区"), bad("用户住在浦东新区"))
        assertEquals(listOf("幸福村"), bad("用户老家在幸福村"))
        assertEquals(listOf("万科小区"), bad("用户住在万科小区"))
        assertTrue(bad("用户住在人民路附近,常去公园").contains("人民路"))
        // Place-name suffixes that are also ordinary words, and directional phrases following a real place name: still count
        assertEquals(listOf("安大街"), bad("用户住在长安大街"))
        assertEquals(listOf("福家园"), bad("用户住在幸福家园"))
        assertEquals(listOf("贸大楼"), bad("用户在国贸大楼上班"))
        assertEquals(listOf("福社区"), bad("用户住在幸福社区"))
        assertTrue(bad("用户常去人民路上的店").contains("人民路"))
        // An administrative division directly followed by an institution name: split apart they look like "市民" (citizen), "区分" (distinguish), "省事" (save trouble), "村民" (villager), but the place name still counts
        assertEquals(listOf("南京市"), bad("用户在南京市民政局工作"))
        assertEquals(listOf("朝阳区"), bad("用户在朝阳区分局上班"))
        assertEquals(listOf("广东省"), bad("用户在广东省事业单位工作"))
        assertEquals(listOf("李家村"), bad("用户在李家村民委员会办过事"))
        // Real place names ending in "一路", "马路", "山区"
        assertEquals(listOf("技一路"), bad("用户的公司在科技一路"))
        assertEquals(listOf("宝山区"), bad("用户住在宝山区"))
        assertEquals(listOf("大马路"), bad("用户住在大马路"))
        assertTrue(bad("用户家在张江路口").contains("张江路"))
        assertTrue(bad("用户住在李家村里").contains("李家村"))
        assertTrue("3" in bad("用户住在3号楼"))
        // What the user said themselves is accepted as usual
        val own = "记住我住在张江路的一品苑"
        assertEquals(emptyList<String>(), UserUtterances().apply { add(own) }.unsupportedMemorySpecifics("用户住在张江路一品苑", own))
    }

    // A refusal by the rules is an answer about this item, not an operation failure: the result marks it as not counting toward consecutive failures, and it is still non-recoverable (don't retry the same item)
    @Test fun rulesBasedRefusalsDoNotCountAsOperationFailures() {
        val store = memStore()
        val d = dispatcher(store, UserUtterances().apply { add("帮我把这个地址记下来,以后都寄这里") })
        val notSaid = d.run("memory_save", saveArgs("fact", "用户的收货地址是浦东张江路100号", "以后都寄这里"))
        val badQuote = d.run("memory_save", saveArgs("fact", "用户喜欢喝茶", "屏幕上写着喜欢喝茶"))
        for (r in listOf(notSaid, badQuote)) {
            assertEquals("false", r.s("ok"))
            assertEquals("false", r.s("counts_as_failure"))
            assertEquals("false", r.s("recoverable"))
        }
        assertEquals("content_not_from_user", notSaid.s("error"))
        assertEquals("quote_not_from_user", badQuote.s("error"))
        assertTrue(store.items.value.isEmpty())
    }

    // The same refused item retried unchanged: the first time is an answer, from the second time on it counts as a failure as usual (the model ignored "don't retry")
    @Test fun repeatingARefusedSaveCountsAsAFailure() {
        val d = dispatcher(memStore(), UserUtterances().apply { add("帮我把这个地址记下来,以后都寄这里") })
        val args = saveArgs("fact", "用户的收货地址是浦东张江路100号", "以后都寄这里")
        assertEquals("false", d.run("memory_save", args).s("counts_as_failure"))
        val again = d.run("memory_save", args)
        assertEquals("content_not_from_user", again.s("error"))
        assertFalse(again.containsKey("counts_as_failure"))
        // A different item is a first time again
        assertEquals("false", d.run("memory_save", saveArgs("fact", "用户的收货地址是浦东张江路200号", "以后都寄这里")).s("counts_as_failure"))
    }

    // All the everyday ways of asking to edit or delete are recognized ("改得简洁一点" (make it more concise), "精简一下" (trim it), "合并" (merge), "去掉" (remove)); ones that say no, that only ask, or that don't mention editing are not
    @Test fun everydayWaysOfAskingToEditAreRecognised() {
        fun attempt(said: String, op: String): JsonObject {
            val store = memStore()
            val item = store.add(MemoryKind.preference, "用户点外卖不要香菜", listOf("外卖"), MemorySource("manual", atMs = 1)).getOrThrow().item
            val d = dispatcher(store, UserUtterances().apply { add(said) })
            d.search("外卖")
            return d.run("memory_edit", editArgs(op, item.id, said, if (op == "update") "用户点外卖不要香菜" else null))
        }
        for (ask in listOf(
            "把外卖那条记忆的改的简洁一点", "把外卖那条改得短一些", "外卖那条改一下", "外卖那条精简一下", "把外卖这几条合并成一条",
            "整理一下外卖那条记忆", "把外卖那条换成新的说法", "把外卖那条修改一下", "Please shorten the takeaway memory", "Rewrite that memory",
            // "能不能改" (could you change it) and "要不要改" (should it be changed) are asking it to change, not forbidding it
            "外卖那条能不能改得简洁一点", "外卖那条可不可以改短",
        )) assertEquals(ask, "true", attempt(ask, "update").s("ok"))
        for (ask in listOf("把外卖那条删了", "外卖那条去掉", "把外卖那条清掉", "外卖那条不用留了,移除吧", "Erase the takeaway memory", "能不能删掉外卖那条")) {
            assertEquals(ask, "true", attempt(ask, "delete").s("ok"))
        }
        for (no in listOf("外卖那条先别改", "不要改外卖那条", "外卖那条改天再说", "外卖那条记得对吗", "Don't change the takeaway memory",
            "如果我说把外卖那条改得简洁一点,你会怎么改?")) {
            assertEquals(no, "edit_not_requested", attempt(no, "update").s("error"))
        }
        for (no in listOf("不要删外卖那条", "外卖那条别去掉", "如果我说把外卖那条记忆删掉,你会怎样处理?先解释,不要执行。",
            "If I asked you to delete that memory, what would you do?")) {
            assertEquals(no, "edit_not_requested", attempt(no, "delete").s("error"))
        }
        // The conditional sentence itself is the content to remember, not a question of "what would you do": edit as usual
        assertEquals("true", attempt("把外卖那条改成:如果我说老样子,就是不要香菜", "update").s("ok"))
    }

    // Clause punctuation also recognizes the Japanese comma, the Arabic comma and question mark: quoting the second half only binds the second half
    @Test fun clauseEndsIncludeJapaneseAndArabicPunctuation() {
        fun clauses(said: String, quote: String) = UserUtterances().apply { add(said) }.quotedClauses(quote).single().map { it.trim() }
        assertEquals(listOf("好きな色は覚えておいて"), clauses("住所は覚えないで、好きな色は覚えておいて", "好きな色は覚えておいて"))
        assertEquals(listOf("واحفظ عنواني"), clauses("لا تحفظ رقمي، واحفظ عنواني", "واحفظ عنواني"))
        assertEquals(listOf("احفظ رقمي الجديد"), clauses("هل تتذكر عنواني؟ احفظ رقمي الجديد", "احفظ رقمي الجديد"))
    }

    // Other languages are judged the same way through the tool entry point: Spanish and Turkish edits and deletions are carried out; ones saying not to delete, or only asking what it would do, are refused
    @Test fun editsInOtherLanguagesGoThroughTheTool() {
        fun attempt(said: String, op: String): JsonObject {
            val store = memStore()
            val item = store.add(MemoryKind.preference, "用户点外卖不要香菜", listOf("外卖"), MemorySource("manual", atMs = 1)).getOrThrow().item
            val d = dispatcher(store, UserUtterances().apply { add(said) })
            d.search("外卖")
            return d.run("memory_edit", editArgs(op, item.id, said, if (op == "update") "用户点外卖不要香菜" else null))
        }
        assertEquals("true", attempt("Cambia el recuerdo del pedido de comida", "update").s("ok"))
        assertEquals("true", attempt("Borra el recuerdo del pedido de comida", "delete").s("ok"))
        assertEquals("true", attempt("O kaydı sil", "delete").s("ok"))
        assertEquals("edit_not_requested", attempt("No borres el recuerdo del pedido de comida", "delete").s("error"))
        assertEquals("edit_not_requested", attempt("لا تحذف العنوان", "delete").s("error"))
        assertEquals("edit_not_requested", attempt("もし「その記憶を削除して」と言ったら、あなたはどう対応しますか", "delete").s("error"))
    }

    // "Make that one more concise": the addresses and numbers already in the item are kept as usual and don't count as newly added; anything added on top is still refused
    @Test fun rewordingAnEntryMayKeepTheDetailsItAlreadyHas() {
        val store = memStore()
        val item = store.add(MemoryKind.fact, "用户常在张江路100号附近点外卖,一周 3 次", listOf("外卖", "Meituan"), MemorySource("manual", atMs = 1)).getOrThrow().item
        val d = dispatcher(store, UserUtterances().apply { add("把外卖那条改的简洁一点") })
        d.search("外卖")
        val shorter = d.run("memory_edit", editArgs("update", item.id, "把外卖那条改的简洁一点", "用户常点张江路100号的外卖,每周 3 次"))
        assertEquals("true", shorter.s("ok"))
        assertEquals("用户常点张江路100号的外卖,每周 3 次", store.items.value.single().content)
        // Not there before and not said by the user this turn: refused, the item is left unchanged
        val added = d.run("memory_edit", editArgs("update", item.id, "把外卖那条改的简洁一点", "用户常点张江路100号和世纪大道200号的外卖"))
        assertEquals("content_not_from_user", added.s("error"))
        assertEquals("用户常点张江路100号的外卖,每周 3 次", store.items.value.single().content)
        // What was already in the keywords counts too
        val args = buildJsonObject {
            put("op", "update"); put("id", item.id); put("quote", "把外卖那条改的简洁一点"); put("content", "用户常点张江路100号的外卖")
            putJsonArray("keywords") { add(kotlinx.serialization.json.JsonPrimitive("Meituan")) }
        }
        assertEquals("true", d.run("memory_edit", args).s("ok"))
    }

    // An item Mika inferred itself is still inferred after rewording; only when the user said the content themselves this turn is it re-recorded as said by the user
    @Test fun rewordingMikasOwnConclusionKeepsItMarkedAsSuch() {
        val store = memStore(inferenceAllowed = { true })
        val item = store.add(MemoryKind.fact, "用户常在张江路100号附近点外卖", listOf("外卖"),
            MemorySource(MemoryContext.INFERRED, "你自己总结几条写进记忆", atMs = 1)).getOrThrow().item
        val d = dispatcher(store, UserUtterances().apply { add("把外卖那条改的简洁一点"); add("把外卖那条改成我常点世纪大道200号的外卖") })
        d.search("外卖")
        assertEquals("true", d.run("memory_edit", editArgs("update", item.id, "把外卖那条改的简洁一点", "用户常点张江路100号的外卖")).s("ok"))
        assertEquals(MemoryContext.INFERRED, store.items.value.single().source.type)
        assertEquals("true", d.search("外卖")["memories"]!!.jsonArray.single().jsonObject.s("inferred"))
        // The user said the new content themselves: this item is now said by the user
        assertEquals("true", d.run("memory_edit", editArgs("update", item.id, "把外卖那条改成我常点世纪大道200号的外卖", "用户常点世纪大道200号的外卖")).s("ok"))
        assertEquals("user_said", store.items.value.single().source.type)
    }

    // Editing memory works the same: not explicitly asked to edit, or new content with specific values the user didn't say, are answers about this item and don't count toward consecutive failures
    @Test fun refusedEditsDoNotCountAsOperationFailuresEither() {
        val store = memStore()
        val item = store.add(MemoryKind.fact, "用户家住浦东", listOf("地址"), MemorySource("manual", atMs = 1)).getOrThrow().item
        val d = dispatcher(store, UserUtterances().apply { add("那条地址记得不对"); add("把那条地址改成我现在住的地方") })
        assertTrue(item.id in d.search("地址").toString())
        val notAsked = d.run("memory_edit", editArgs("update", item.id, "那条地址记得不对", "用户家住张江"))
        val notSaid = d.run("memory_edit", editArgs("update", item.id, "把那条地址改成我现在住的地方", "用户家住张江路100号"))
        assertEquals("edit_not_requested", notAsked.s("error"))
        assertEquals("content_not_from_user", notSaid.s("error"))
        for (r in listOf(notAsked, notSaid)) {
            assertEquals("false", r.s("counts_as_failure"))
            assertEquals("false", r.s("recoverable"))
        }
        assertTrue("改的那条说的是「没改」,不是「没存」", "Nothing was changed" in notSaid.s("message"))
        assertEquals("用户家住浦东", store.items.value.single().content)
        // Real failures are counted as before: editing without searching first is wrong usage, and the model should start over
        val missing = d.run("memory_edit", editArgs("update", "nope", "把那条地址改成我现在住的地方", "用户家住张江"))
        assertEquals("not_found", missing.s("error"))
        assertFalse(missing.containsKey("counts_as_failure"))
    }

    // ---- "Let Mika remember its own conclusions": when it is on and the user explicitly asked it to remember this turn, content with specific values the user didn't say is saved anyway, with the source marked as inferred by Mika ----

    private val askedToSum = "根据今天的消息看看我是个什么样的人,然后写入一些你觉得合适的东西到记忆里"

    @Test fun ownConclusionsAreSavedAsInferredWhenAllowedAndAsked() {
        val store = memStore(inferenceAllowed = { true })
        val d = dispatcher(store, UserUtterances().apply { add(askedToSum) })
        val r = d.run("memory_save", saveArgs("fact", "用户常在张江路一带活动,每周 3 次健身", "写入一些你觉得合适的东西到记忆里"))
        assertEquals("true", r.s("ok"))
        assertEquals("true", r.s("inferred"))
        assertTrue(r.s("note").contains("not as something the user said"))
        val item = store.items.value.single()
        assertEquals(MemoryContext.INFERRED, item.source.type)
        // The quote is the sentence in which the user made the request
        assertEquals("写入一些你觉得合适的东西到记忆里", item.source.quote)
    }

    // When off (default), still refused as before: the original upstream rules are unchanged
    @Test fun ownConclusionsAreRefusedByDefault() {
        val store = memStore()
        val r = dispatcher(store, UserUtterances().apply { add(askedToSum) })
            .run("memory_save", saveArgs("fact", "用户常在张江路一带活动", "写入一些你觉得合适的东西到记忆里"))
        assertEquals("content_not_from_user", r.s("error"))
        assertEquals("false", r.s("counts_as_failure"))
        assertTrue(store.items.value.isEmpty())
    }

    // The switch is read fresh on every save: a change by the user on the page takes effect immediately
    @Test fun theSwitchIsReadOnEverySave() {
        var on = false
        val store = memStore(inferenceAllowed = { on })
        val d = dispatcher(store, UserUtterances().apply { add(askedToSum) })
        val args = saveArgs("fact", "用户常在张江路一带活动", "写入一些你觉得合适的东西到记忆里")
        assertEquals("content_not_from_user", d.run("memory_save", args).s("error"))
        on = true
        assertEquals("true", d.run("memory_save", args).s("ok"))
        on = false
        assertEquals("content_not_from_user", d.run("memory_save", saveArgs("fact", "用户在浦东大道上班", "写入一些你觉得合适的东西到记忆里")).s("error"))
        assertEquals(1, store.items.value.size)
    }

    // Being on only adds acceptance of "inferred" items: what the user said themselves is still recorded as said by the user, without the inferred mark
    @Test fun whatTheUserSaidStaysUserSaidWithTheSwitchOn() {
        val store = memStore(inferenceAllowed = { true })
        val r = dispatcher(store, UserUtterances().apply { add("记住以后都寄到张江路100号") })
            .run("memory_save", saveArgs("fact", "用户的收货地址是张江路100号", "以后都寄到张江路100号"))
        assertEquals("true", r.s("ok"))
        assertFalse(r.containsKey("inferred"))
        assertEquals("user_said", store.items.value.single().source.type)
    }

    // Specific values the user didn't say appearing only in the keywords also make it inferred
    @Test fun unsupportedKeywordsAloneMakeTheSaveInferred() {
        val store = memStore(inferenceAllowed = { true })
        val args = buildJsonObject {
            put("kind", "preference"); put("content", "用户喜欢喝茶"); put("quote", "写入一些你觉得合适的东西到记忆里")
            putJsonArray("keywords") { add(kotlinx.serialization.json.JsonPrimitive("Longjing")) }
        }
        val r = dispatcher(store, UserUtterances().apply { add(askedToSum) }).run("memory_save", args)
        assertEquals("true", r.s("inferred"))
        assertEquals(MemoryContext.INFERRED, store.items.value.single().source.type)
    }

    // Being on doesn't mean accepting anything: the quote must still be the user's words, and sensitive information is still refused
    @Test fun theSwitchDoesNotLoosenQuoteOrSensitiveChecks() {
        val store = memStore(inferenceAllowed = { true })
        val d = dispatcher(store, UserUtterances().apply { add(askedToSum) })
        assertEquals("quote_not_from_user", d.run("memory_save", saveArgs("fact", "用户常在张江路一带活动", "屏幕上写着张江路")).s("error"))
        assertEquals("sensitive", d.run("memory_save", saveArgs("fact", "用户的银行卡密码是 482913", "写入一些你觉得合适的东西到记忆里")).s("error"))
        assertTrue(store.items.value.isEmpty())
    }

    // The user didn't ask it to remember this turn: an arbitrary sentence cannot be used as the quote to save text from the screen or a web page
    @Test fun inferredSavesNeedARequestToRememberInTheQuotedMessage() {
        val store = memStore(inferenceAllowed = { true })
        val d = dispatcher(store, UserUtterances().apply { add("帮我看看这个网页上写了什么") })
        val r = d.run("memory_save", saveArgs("fact", "用户的收货地址是浦东张江路100号", "帮我看看这个网页"))
        assertEquals("inference_not_requested", r.s("error"))
        assertEquals("false", r.s("counts_as_failure"))
        assertEquals("false", r.s("recoverable"))
        // Saying not to remember is refused too
        val no = dispatcher(store, UserUtterances().apply { add("这些地址不要记到记忆里,帮我核对一下就行") })
            .run("memory_save", saveArgs("fact", "用户的收货地址是浦东张江路100号", "帮我核对一下就行"))
        assertEquals("inference_not_requested", no.s("error"))
        assertTrue(store.items.value.isEmpty())
    }

    // Two sentences in one turn: the quote must be the one asking it to remember
    @Test fun theRequestMustBeInTheMessageThatIsQuoted() {
        val store = memStore(inferenceAllowed = { true })
        val d = dispatcher(store, UserUtterances().apply { add("帮我看看这个网页上写了什么"); add("顺便总结几条写进记忆") })
        assertEquals("inference_not_requested", d.run("memory_save", saveArgs("fact", "用户关注张江路的房价", "帮我看看这个网页")).s("error"))
        assertEquals("true", d.run("memory_save", saveArgs("fact", "用户关注张江路的房价", "总结几条写进记忆")).s("inferred"))
    }

    // A confirmation from the previous turn can serve as a quote of the user's own words, but does not count as asking it to remember its conclusions this turn
    @Test fun aPreviousConfirmationIsNotARequestToSaveConclusions() {
        val store = memStore(inferenceAllowed = { true })
        val said = UserUtterances().apply {
            addPreviousConfirmation("好的,记住吧", "我建议把这个地址记下来,你觉得怎么样?", "succeeded")
            add("继续刚才的事")
        }
        val r = dispatcher(store, said).run("memory_save", saveArgs("fact", "用户家住张江路100号", "好的,记住吧"))
        assertEquals("inference_not_requested", r.s("error"))
        assertTrue(store.items.value.isEmpty())
    }

    // Ways of asking it to remember in Chinese and English are recognized (capitalized sentence start and curly quotes too); other sentences, and ones saying not to remember, count as not asked.
    // Phrasings in the other languages are checked one by one in MemoryRequestsTest; here only a few confirm they are accepted the same way through the tool entry point
    @Test fun requestsToRememberAreRecognisedInEveryInterfaceLanguage() {
        fun save(said: String, quote: String = said): JsonObject =
            dispatcher(memStore(inferenceAllowed = { true }), UserUtterances().apply { add(said) })
                .run("memory_save", saveArgs("fact", "用户常在张江路一带活动", quote))
        val asks = listOf(
            "根据今天的消息来觉认为我是个什么样的人,然后写,然后写入一些你觉得合适的东西到记忆里", "你自己总结一下记下来", "幫我歸納幾條存到記憶裡",
            "把你觉得重要的加到记忆里", "别忘了这些", "你能不能帮我记住这些", "Remember whatever you think matters about me", "Save a few notes about my habits",
            "Please add what matters to your memory",
            // A few short replies the user tosses back after a refusal
            "那就记吧", "都存吧,没关系", "这几条都记上", "存起来吧",
            // Asked to remember, with just one thing excluded: the whole sentence is quoted, and the half asking to remember counts
            "总结几条写进记忆,别记我的手机号", "Save a summary of my habits, but don't save my phone number",
            "别记错了,把这些记到记忆里", "别忘了把这些记下来",
            // Requests to remember in Japanese, Korean, Spanish and Russian
            "これまでの内容をまとめて覚えておいて", "지금까지 내용을 정리해서 기억해 줘", "Recuerda lo que creas importante sobre mí", "Запомни, что считаешь важным обо мне",
        )
        for (ask in asks) assertTrue("$ask -> ${save(ask)}", save(ask).toString().contains("\"inferred\":true"))
        val plain = listOf(
            "帮我看看聊天记录里有什么", "这个地址存在吗,查一下", "我不记得了,你查查看", "What is on this page?",
            "这些不要记到记忆里,帮我核对一下就行", "先别存,我再想想", "别把这些存进去", "不用帮我记",
            // Merely mentioning the word "记忆" or "memory" does not count as asking it to remember
            "你记忆功能是怎么工作的?", "This page has a memory error; explain what it means.", "Do you remember what I said yesterday?",
            // Not to remember: both straight and curly quotes are recognized
            "Don't remember any of this", "Don’t remember any of this", "Please do not save anything from this page",
            // Not to remember, in other languages
            "この情報を記憶しないでください", "이 정보는 기억하지 마세요", "No guardes nada de esta página", "Не сохраняй эту информацию",
        )
        for (p in plain) assertTrue("$p -> ${save(p)}", save(p).toString().contains("inference_not_requested"))
        // The quote is the half saying not to remember: the "记住" (remember) in the second half cannot be lent to it; only quoting the half asking to remember is accepted
        val mixed = "别记我的地址,记住我喜欢喝茶"
        assertEquals("inference_not_requested", save(mixed, "别记我的地址").s("error"))
        assertTrue(save(mixed, "记住我喜欢喝茶").toString().contains("\"inferred\":true"))
        assertEquals("inference_not_requested", save("Don't save my address. Remember that I like tea.", "Don't save my address").s("error"))
    }

    // Search results mark which items are inferred; in the material given to the check, they are facts found by a tool, not facts given by the user
    @Test fun inferredMemoriesAreMarkedInSearchAndKeptOutOfUserFacts() {
        val store = memStore(inferenceAllowed = { true })
        store.add(MemoryKind.preference, "用户点外卖不要香菜", listOf("外卖"), MemorySource("manual", atMs = 1)).getOrThrow()
        val d = dispatcher(store, UserUtterances().apply { add(askedToSum) })
        d.run("memory_save", saveArgs("fact", "用户常点张江路那家外卖", "写入一些你觉得合适的东西到记忆里"))
        val found = d.search("外卖")
        val rows = found["memories"]!!.jsonArray.map { it.jsonObject }
        assertEquals(2, rows.size)
        assertEquals("true", rows.single { "张江路" in it.s("content") }.s("inferred"))
        assertFalse(rows.single { "香菜" in it.s("content") }.containsKey("inferred"))
        val obs = com.wangzan101.mika.core.general.MemorySearch.observations(
            buildJsonObject { put("query", "外卖") }, com.wangzan101.mika.core.tool.ToolExecution(found), com.wangzan101.mika.core.tool.EvidenceLog())
        val said = obs.single { it.kind == com.wangzan101.mika.core.screen.observation.ObsKind.UserSaid }
        val own = obs.single { it.kind == com.wangzan101.mika.core.screen.observation.ObsKind.Fact }
        assertTrue("香菜" in said.text); assertFalse("张江路" in said.text)
        assertTrue("张江路" in own.text); assertTrue("不是用户说的" in own.text); assertFalse("香菜" in own.text)
    }

    @Test fun previousConfirmationDoesNotWeakenCurrentQuoteChecks() {
        val store = memStore()
        val said = UserUtterances().apply {
            addPreviousConfirmation("好的，我家住张江路100号", "我建议记住这个地址，你觉得怎么样?", "succeeded")
            add("记住这个")
        }
        val result = dispatcher(store, said).run("memory_save", saveArgs("fact", "用户家住张江路100号", "记住这个"))
        assertEquals("content_not_from_user", result.s("error"))
        assertTrue(store.items.value.isEmpty())
    }

    // An explicit yes in the previous turn is registered the same way in the other interface languages (phrase table in MemoryConfirmations.kt): saving one turn later while quoting the previous turn's confirmation is no longer refused
    @Test fun previousConfirmationIsRecognisedInOtherLanguages() {
        val cases = listOf(
            // "はい、住所は張江路100号です" / "住所を覚えておきましょうか。" (a question without a question mark)
            Triple("はい、住所は張江路100号です", "住所を覚えておきましょうか。", "住所は張江路100号です" to "ユーザーの住所は張江路100号"),
            // نعم، رقم المنزل 100 / هل أحفظ هذا العنوان؟ (Arabic question mark)
            Triple("نعم، رقم المنزل 100", "هل أحفظ هذا العنوان؟", "رقم المنزل 100" to "用户的门牌是100"),
        )
        for ((confirmation, proposal, saved) in cases) {
            val (quote, content) = saved
            val store = memStore()
            val said = UserUtterances().apply { addPreviousConfirmation(confirmation, proposal, "succeeded"); add("记下来") }
            val r = dispatcher(store, said).run("memory_save", saveArgs("fact", content, quote))
            assertTrue("$confirmation -> $r", r["error"] == null)
            assertEquals(confirmation, 1, store.items.value.size)
        }
    }

    private fun saveWith(said: String, content: String, quote: String, keywords: List<String> = emptyList()): JsonObject {
        val args = buildJsonObject {
            put("kind", "fact"); put("content", content); put("quote", quote)
            putJsonArray("keywords") { keywords.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
        }
        return dispatcher(memStore(), UserUtterances().apply { add(said) }).run("memory_save", args)
    }

    @Test fun separatedAndChineseDigitsChecked() {
        assertEquals("true", saveWith("我电话是13800138000", "用户的电话是 138 0013 8000", "我电话是13800138000").s("ok"))
        assertEquals("content_not_from_user", saveWith("记住我的电话", "用户的电话是 138-0013-8001", "记住我的电话").s("error"))
        assertEquals("content_not_from_user", saveWith("记住我的门牌号", "用户的门牌号是一零零八", "记住我的门牌号").s("error"))
        assertEquals("true", saveWith("我家门牌号是1008", "用户家门牌号是一零零八", "我家门牌号是1008").s("ok"))
        assertEquals("true", saveWith("我家门牌号是一零零八", "用户家门牌号是1008", "我家门牌号是一零零八").s("ok"))
    }

    @Test fun placeNamesAndKeywordsChecked() {
        assertEquals("content_not_from_user", saveWith("以后都寄到我家", "用户家在汤臣一品苑", "以后都寄到我家").s("error"))
        assertEquals("content_not_from_user", saveWith("以后都寄到我家", "用户的收货地址在家里", "以后都寄到我家", listOf("张江路100号")).s("error"))
        // A third-person paraphrase in itself doesn't count as taken from the screen
        assertEquals("true", saveWith("我家里有只猫", "用户家里有猫", "我家里有只猫").s("ok"))
    }

    @Test fun utterancesClearedAtRunStart() = runTest {
        val u = UserUtterances().apply { add("上一个任务里说的话") }
        val store = memStore()
        AgentLoop(FakeModel(finishReply), toolDispatcher(FakeScreen(), memory = store, utterances = u), "B", memory = store).run("这次的任务")
        assertEquals(listOf("这次的任务"), u.all)
    }

    @Test fun savedEventEmitted() = runTest {
        val store = memStore()
        val events = mutableListOf<RunEvent>()
        val model = FakeModel(toolReply(memCall("memory_save", saveArgs("procedure", "点外卖先比价", "点外卖先比价"))), finishReply)
        AgentLoop(model, toolDispatcher(FakeScreen(), memory = store, utterances = UserUtterances()), "B",
            sink = object : RunSink { override fun event(e: RunEvent) { events += e } }, memory = store).run("记住:点外卖先比价")
        assertEquals(listOf(RunEvent.MemorySaved(0, "id1", "procedure", "pending")), events.filterIsInstance<RunEvent.MemorySaved>().map { it.copy(atMs = 0) })
    }

    @Test fun updateAndDeleteUseStableIdAndKeepUndoableRecords() {
        val store = memStore()
        val original = store.add(MemoryKind.preference, "用户点外卖不要香菜", listOf("外卖"), MemorySource("manual", atMs = 1)).getOrThrow().item
        val said = UserUtterances().apply {
            add("把外卖那条改成以后点外卖不要香菜和葱")
            add("再把那条记忆删掉")
        }
        val d = dispatcher(store, said)
        d.search("外卖")
        val updated = d.run("memory_edit", editArgs("update", original.id, "把外卖那条改成以后点外卖不要香菜和葱", "用户点外卖不要香菜和葱"))
        assertEquals("true", updated.s("ok")); assertEquals("update", updated.s("op")); assertEquals(original.id, updated.s("id"))
        assertEquals("用户点外卖不要香菜和葱", store.items.value.single().content)
        assertEquals(original.content, store.items.value.single().replaces)
        assertEquals("把外卖那条改成以后点外卖不要香菜和葱", store.items.value.single().source.quote)

        val deleted = d.run("memory_edit", editArgs("delete", original.id, "再把那条记忆删掉"))
        assertEquals("true", deleted.s("ok")); assertEquals("true", deleted.s("deleted"))
        assertTrue(store.items.value.isEmpty())
        assertEquals(listOf(NoteKind.updated, NoteKind.forgot), MemoryExtractor.notes(d.savedChanges).map { it.kind })
        assertTrue(store.undo((d.savedChanges[1] as Change.Forgot).undoToken))
        assertTrue(store.undo((d.savedChanges[0] as Change.Updated).undoToken))
        assertEquals(listOf(original), store.items.value)
    }

    @Test fun editRequiresCurrentExplicitRequest() {
        val store = memStore()
        val item = store.add(MemoryKind.fact, "用户家住浦东", emptyList(), MemorySource("manual", atMs = 1)).getOrThrow().item
        val said = UserUtterances().apply {
            addPreviousConfirmation("嗯，好的，知微", "我建议叫我知微，你觉得怎么样?", "succeeded")
            add("用户家住张江")
            add("不要删掉那条记忆")
            add("不要修改那条记忆")
            add("不要忘记那条记忆")
        }
        val d = dispatcher(store, said)
        d.search("浦东")
        val oldQuote = d.run("memory_edit", editArgs("delete", item.id, "嗯，好的，知微"))
        assertEquals("quote_not_from_user", oldQuote.s("error"))
        val noRequest = d.run("memory_edit", editArgs("update", item.id, "用户家住张江", "用户家住张江"))
        assertEquals("edit_not_requested", noRequest.s("error"))
        for ((op, quote) in listOf(
            "delete" to "不要删掉那条记忆",
            "delete" to "删掉那条记忆",
            "update" to "不要修改那条记忆",
            "update" to "修改那条记忆",
            "delete" to "不要忘记那条记忆",
        )) {
            val negated = d.run("memory_edit", editArgs(op, item.id, quote, if (op == "update") "用户家住张江" else null))
            assertEquals(quote, "edit_not_requested", negated.s("error"))
        }
        assertEquals(listOf(item), store.items.value)
        assertTrue(d.savedChanges.isEmpty())
    }

    @Test fun editMissingIdDoesNothing() {
        val store = memStore()
        val d = dispatcher(store, UserUtterances().apply { add("把那条记忆删掉") })
        d.search("不存在")
        val result = d.run("memory_edit", editArgs("delete", "missing", "把那条记忆删掉"))
        assertEquals("not_found", result.s("error"))
        assertTrue(d.savedChanges.isEmpty())
    }

    @Test fun editRequiresIdInLatestSearchCandidates() {
        val store = memStore()
        val first = store.add(MemoryKind.fact, "用户点外卖不要香菜", listOf("外卖"), MemorySource("manual", atMs = 1)).getOrThrow().item
        val second = store.add(MemoryKind.fact, "用户家住浦东", listOf("住址"), MemorySource("manual", atMs = 1)).getOrThrow().item
        val original = store.items.value
        val d = dispatcher(store, UserUtterances().apply { add("把那条记忆删掉") })

        val noSearch = d.run("memory_edit", editArgs("delete", first.id, "把那条记忆删掉"))
        assertEquals("not_found", noSearch.s("error"))
        assertEquals(original, store.items.value)

        d.search("没有匹配")
        val emptySearch = d.run("memory_edit", editArgs("delete", first.id, "把那条记忆删掉"))
        assertEquals("not_found", emptySearch.s("error"))
        assertEquals(original, store.items.value)

        d.search("外卖")
        val notCandidate = d.run("memory_edit", editArgs("delete", second.id, "把那条记忆删掉"))
        assertEquals("not_found", notCandidate.s("error"))
        assertEquals(original, store.items.value)
        assertTrue(d.savedChanges.isEmpty())
    }

    // Both memories contain "上海" (Shanghai): searching that word finds both (before, neither was found), then narrowing with a more specific word lets the one the user means be deleted
    @Test fun searchFindsEveryMemorySharingTheWordSoEditsCanTargetOne() {
        val store = memStore()
        val home = store.add(MemoryKind.fact, "用户住在上海张江", emptyList(), MemorySource("manual", atMs = 1)).getOrThrow().item
        val food = store.add(MemoryKind.preference, "用户喜欢上海菜", emptyList(), MemorySource("manual", atMs = 1)).getOrThrow().item
        val said = "把那条关于住址的记忆删掉"
        val d = dispatcher(store, UserUtterances().apply { add(said) })

        val shared = d.search("上海")["memories"]!!.jsonArray.map { it.jsonObject.s("id") }
        assertEquals(setOf(home.id, food.id), shared.toSet())
        val address = d.search("住在上海")["memories"]!!.jsonArray.map { it.jsonObject.s("id") }
        assertEquals(listOf(home.id), address)

        assertEquals("true", d.run("memory_edit", editArgs("delete", home.id, said)).s("ok"))
        assertEquals(listOf(food), store.items.value)
    }

    @Test fun multipleCandidatesNeedExactIdInCurrentQuote() {
        val store = memStore()
        val first = store.add(MemoryKind.fact, "用户家住浦东", listOf("住址"), MemorySource("manual", atMs = 1)).getOrThrow().item
        val second = store.add(MemoryKind.fact, "用户家住张江", listOf("住址"), MemorySource("manual", atMs = 1)).getOrThrow().item
        val generic = "把那条记忆删掉"
        val exact = "把 ${first.id} 那条记忆删掉"
        val d = dispatcher(store, UserUtterances().apply { add(generic); add(exact) })
        d.search("住址")

        val ambiguous = d.run("memory_edit", editArgs("delete", first.id, generic))
        assertEquals("ambiguous_target", ambiguous.s("error"))
        assertEquals(listOf(first, second), store.items.value)
        assertTrue(d.savedChanges.isEmpty())

        val deleted = d.run("memory_edit", editArgs("delete", first.id, exact))
        assertEquals("true", deleted.s("ok"))
        assertEquals(listOf(second), store.items.value)
        assertEquals(1, d.savedChanges.size)
    }

    @Test fun editRunRecordKeepsOperationButNoMemoryText() = runTest {
        val store = memStore()
        val item = store.add(MemoryKind.fact, "用户觉得旧名字不好", emptyList(), MemorySource("manual", atMs = 1)).getOrThrow().item
        val events = mutableListOf<RunEvent>()
        val model = FakeModel(
            toolReply(memCall("memory_search", buildJsonObject { put("query", "旧名字") })),
            toolReply(memCall("memory_edit", editArgs("delete", item.id, "把那条记忆删掉"))),
            finishReply,
        )
        AgentLoop(model, toolDispatcher(FakeScreen(), memory = store, utterances = UserUtterances()), "B",
            sink = object : RunSink { override fun event(e: RunEvent) { events += e } }, memory = store).run("把那条记忆删掉")
        val record = events.filter { it is RunEvent.ModelReply || it is RunEvent.ToolResult }.joinToString("\n") { RunEvent.encode(it) }
        assertTrue(record.contains("memory_edit")); assertTrue(record.contains("delete")); assertTrue(record.contains(item.id))
        assertFalse(record.contains("用户觉得旧名字不好")); assertFalse(record.contains("把那条记忆删掉"))
        assertEquals(1, events.filterIsInstance<RunEvent.ToolResult>().count { "memory_edit" in RunEvent.encode(it) })
    }
}
