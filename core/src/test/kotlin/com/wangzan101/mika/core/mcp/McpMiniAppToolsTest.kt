// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.mcp

import com.wangzan101.mika.core.miniapp.ActionResult
import com.wangzan101.mika.core.miniapp.AppOrigin
import com.wangzan101.mika.core.miniapp.JdbcOpener
import com.wangzan101.mika.core.miniapp.LocalMiniAppPort
import com.wangzan101.mika.core.miniapp.InstallResult
import com.wangzan101.mika.core.miniapp.MiniAppHost
import com.wangzan101.mika.core.miniapp.MiniAppPackage
import com.wangzan101.mika.core.miniapp.MiniAppSamples.LEDGER_HTML
import com.wangzan101.mika.core.miniapp.MiniAppSamples.LEDGER_JSON
import com.wangzan101.mika.core.miniapp.MiniAppSaver
import com.wangzan101.mika.core.miniapp.MiniAppStore
import com.wangzan101.mika.core.miniapp.PackageContent
import com.wangzan101.mika.core.miniapp.PackageMeta
import com.wangzan101.mika.core.miniapp.parseManifest
import com.wangzan101.mika.core.remote.RemoteTaskService
import com.wangzan101.mika.core.run.PauseFlag
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.ZoneOffset
import kotlin.random.Random

/** A computer uses mini apps directly over MCP: real storage and database, only the host is fake. */
class McpMiniAppToolsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val store by lazy { MiniAppStore(tmp.root.resolve("miniapps"), JdbcOpener, { 1_800_000_000_000L }, Random(7)) }
    private val saver by lazy { MiniAppSaver(store, { _, _ -> emptyList() }, ZoneOffset.UTC) }
    private val port by lazy { LocalMiniAppPort(store, saver, NoHost, ZoneOffset.UTC) { _, _ -> } }
    private val tools by lazy { McpTaskTools(RemoteTaskService(FakeRemoteTasks()), miniapps = port) }
    /** With package install: like import in the app, clears bindings, goes through the saver's install, and the origin is recorded as imported. */
    private val install: suspend (PackageContent) -> InstallResult = { c ->
        InstallResult(saver.install(MiniAppPackage.stripBindings(c.manifest), c.files, AppOrigin.Imported, c.meta.note))
    }
    private val importing by lazy { McpTaskTools(RemoteTaskService(FakeRemoteTasks()), miniapps = port, miniappInstall = install) }

    @After fun closeAll() = store.list().forEach { store.delete(it.id) }

    private object NoHost : MiniAppHost {
        override fun paused() = false
        override fun scriptsAvailable() = false
        override suspend fun askMika(appId: String, goal: String) = error("not used")
        override suspend fun ai(appId: String, prompt: String) = error("not used")
        override suspend fun script(appId: String, file: File, input: String) = error("not used")
    }

    private fun ledger(origin: AppOrigin = AppOrigin.Own) =
        store.create(parseManifest(LEDGER_JSON).getOrThrow(), mapOf("ui/index.html" to LEDGER_HTML.toByteArray()), origin, "conv-x").id

    private fun args(text: String) = Json.parseToJsonElement(text).jsonObject
    private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content
    private val none = JsonObject(emptyMap())

    @Test fun listsApps() = runTest {
        val l = ledger()
        port.run(l, "add", args("""{"amount":30}"""), "user", allowAsk = true)
        assertTrue(tools.has(McpMiniAppTools.LIST))
        val r = tools.call(McpMiniAppTools.LIST, none)
        assertEquals("true", r.s("ok"))
        assertEquals("1", r.s("count"))
        val app = r["apps"]!!.jsonArray.single().jsonObject
        assertEquals(l, app.s("id"))
        assertEquals("账本", app.s("name"))
        assertTrue(app.s("for_mika").isNotBlank())
        assertEquals("1", app["tables"]!!.jsonObject.s("entries"))
        assertTrue("used_at_ms" in app && "updated_at_ms" in app)
        assertEquals("false", app.s("imported"))
        // Conversation bindings and improvement suggestions are local matters, not given to the computer
        assertFalse(r.toString().contains("conv-x"))

        // Read-only, doesn't change the phone: annotations follow readOnly
        val defs = tools.definitions().associateBy { it.jsonObject.s("name") }
        fun readOnly(n: String) = defs.getValue(n).jsonObject["annotations"]!!.jsonObject.s("readOnlyHint")
        assertEquals("true", readOnly(McpMiniAppTools.LIST))
        assertEquals("true", readOnly(McpMiniAppTools.QUERY))
        assertEquals("false", readOnly(McpMiniAppTools.RUN))
    }

    @Test fun listMarksImportedAndSaysWhenEmpty() = runTest {
        val empty = tools.call(McpMiniAppTools.LIST, none)
        assertEquals("0", empty.s("count"))
        assertTrue(empty.s("note").isNotBlank())
        ledger(AppOrigin.Imported)
        assertEquals("true", tools.call(McpMiniAppTools.LIST, none)["apps"]!!.jsonArray.single().jsonObject.s("imported"))
    }

    @Test fun runWritesWithMcpSource() = runTest {
        val l = ledger()
        val r = tools.call(McpMiniAppTools.RUN, args("""{"id":"$l","action":"add","params":{"amount":30,"note":"午饭"}}"""))
        // Same shape as miniapp_run
        assertEquals("true", r.s("ok"))
        assertEquals("账本", r.s("app"))
        assertEquals("insert", r.s("op"))
        assertEquals(listOf("1"), r["rows"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertTrue(r.s("batch").toLong() > 0)
        val src = port.query(l, null, "SELECT _source FROM entries", none, forModel = true) as ActionResult.Rows
        assertEquals(JsonPrimitive("mcp"), src.rows.single().single())

        // Wrong params: the port's refusal is given as is, no throw
        val bad = tools.call(McpMiniAppTools.RUN, args("""{"id":"$l","action":"add"}"""))
        assertEquals("false", bad.s("ok"))
        assertEquals("bad_params", bad.s("error"))
    }

    @Test fun queryMatchesMiniAppShapeWithoutUntrustedWrapping() = runTest {
        val l = ledger()
        tools.call(McpMiniAppTools.RUN, args("""{"id":"$l","action":"add","params":{"amount":12.5,"note":"午饭"}}"""))
        val r = tools.call(McpMiniAppTools.QUERY, args("""{"id":"$l","sql":"SELECT amount, note FROM entries WHERE amount > ?","params":{"args":[100]}}"""))
        assertEquals("true", r.s("ok"))
        assertEquals("1", r.s("rows"))
        assertEquals("1", r.s("total"))
        assertEquals("false", r.s("truncated"))
        assertEquals("amount | note\n1250 | 午饭", r.s("table"))

        assertEquals("true", tools.call(McpMiniAppTools.QUERY, args("""{"id":"$l","action":"summary"}""")).s("ok"))
        assertEquals("not_select", tools.call(McpMiniAppTools.QUERY, args("""{"id":"$l","sql":"DELETE FROM entries"}""")).s("error"))
        assertEquals("not_query", tools.call(McpMiniAppTools.QUERY, args("""{"id":"$l","action":"add"}""")).s("error"))
    }

    @Test fun queryCapsAtFiftyRows() = runTest {
        val l = ledger()
        repeat(60) { port.run(l, "add", args("""{"amount":$it}"""), "user", allowAsk = true) }
        val r = tools.call(McpMiniAppTools.QUERY, args("""{"id":"$l","sql":"SELECT _id, amount FROM entries"}"""))
        assertEquals("50", r.s("rows"))
        assertEquals("60", r.s("total"))
        assertEquals("true", r.s("truncated"))
    }

    @Test fun unknownIdIsNoApp() = runTest {
        for ((name, a) in listOf(
            McpMiniAppTools.QUERY to """{"id":"nope-0000","sql":"SELECT 1"}""",
            McpMiniAppTools.RUN to """{"id":"nope-0000","action":"add"}""",
        )) {
            val r = tools.call(name, args(a))
            assertEquals(name, "false", r.s("ok"))
            assertEquals(name, "no_app", r.s("error"))
            assertTrue(name, r.s("message").contains("nope-0000"))
        }
    }

    @Test fun badArgumentsAreToolErrors() = runTest {
        val l = ledger()
        for ((name, a) in listOf(
            McpMiniAppTools.QUERY to """{"id":"$l"}""",
            McpMiniAppTools.QUERY to """{"id":"$l","action":"summary","sql":"SELECT 1"}""",
            McpMiniAppTools.QUERY to """{"sql":"SELECT 1"}""",
            McpMiniAppTools.QUERY to """{"id":"$l","sql":"SELECT 1","params":[1]}""",
            McpMiniAppTools.RUN to """{"id":"$l"}""",
            McpMiniAppTools.RUN to """{"id":7,"action":"add"}""",
            McpMiniAppTools.RUN to """{"id":"$l","action":"add","extra":1}""",
            McpMiniAppTools.LIST to """{"limit":1}""",
        )) {
            try {
                tools.call(name, args(a))
                fail("$name $a should be refused")
            } catch (_: McpTaskTools.ToolError) {
            }
        }
        val rows = port.query(l, null, "SELECT count(*) FROM entries", none, forModel = false) as ActionResult.Rows
        assertEquals("0", rows.rows.single().single().jsonPrimitive.content)
    }

    @Test fun pausedRefusesRunButStillListsAndQueries() = runTest {
        val l = ledger()
        // Mika paused: the computer is a remote agent, not the user recording by hand on the phone, so writes are refused like other tools that act on the phone
        val pausedTools = McpTaskTools(RemoteTaskService(FakeRemoteTasks(), paused = PauseFlag { true }), miniapps = port)
        try {
            pausedTools.call(McpMiniAppTools.RUN, args("""{"id":"$l","action":"add","params":{"amount":30}}"""))
            fail("run should be refused while paused")
        } catch (e: McpTaskTools.ToolError) {
            assertEquals(PauseFlag.REMOTE_MESSAGE, e.message)
        }
        assertEquals("1", pausedTools.call(McpMiniAppTools.LIST, none).s("count"))
        val q = pausedTools.call(McpMiniAppTools.QUERY, args("""{"id":"$l","sql":"SELECT count(*) AS n FROM entries"}"""))
        assertEquals("true", q.s("ok"))
        assertEquals("n\n0", q.s("table"))
    }

    @Test fun absentWhenNoPort() {
        val bare = McpTaskTools(RemoteTaskService(FakeRemoteTasks()), miniapps = null)
        for (n in listOf(McpMiniAppTools.LIST, McpMiniAppTools.QUERY, McpMiniAppTools.RUN, McpMiniAppTools.SAVE)) assertFalse(n, bare.has(n))
        assertEquals(McpTaskTools(FakeRemoteTasks()).tools.size, bare.tools.size)
        // List, query, run action, authoring guide, open, save; without a package installer there is no import
        assertEquals(bare.tools.size + 6, tools.tools.size)
        assertFalse(tools.has(McpMiniAppTools.IMPORT))
        assertTrue(importing.has(McpMiniAppTools.IMPORT))
    }
    /** The server asks for the port fresh on each request: while the master switch is off (null given) these tools don't appear, and appear as soon as it's on. */
    @Test fun endpointsOfferTheToolsOnlyWhileThePortIsThere() {
        var on = false
        val endpoints = com.wangzan101.mika.core.remote.RemoteEndpoints(FakeRemoteTasks(), "test", miniapps = { port.takeIf { on } })
        fun list() = endpoints.handle(com.wangzan101.mika.core.remote.HttpRequest("POST", "/mcp",
            mapOf("content-type" to "application/json"), """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""".toByteArray(),
            java.net.InetAddress.getLoopbackAddress())).body.toString(Charsets.UTF_8)
        val off = list()
        assertTrue(off.contains("mika_run_task"))
        assertFalse(off.contains(McpMiniAppTools.LIST))
        on = true
        val listed = list()
        for (n in listOf(McpMiniAppTools.LIST, McpMiniAppTools.QUERY, McpMiniAppTools.RUN)) assertTrue(n, listed.contains(n))
    }

    // ---- A coding assistant on the computer writes a mini app ----

    private suspend fun call(name: String, a: String, t: McpTaskTools = tools) = t.call(name, args(a))

    private suspend fun guide(): JsonObject = tools.call(McpMiniAppTools.AUTHORING, none)

    /** The ledger example in the authoring guide is used as is as save args, creating a new one. */
    private suspend fun savedLedger(): String {
        val example = guide()["examples"]!!.jsonArray.map { it.jsonObject }.single { it.s("name") == "ledger" }
        val r = tools.call(McpMiniAppTools.SAVE, example["save"]!!.jsonObject)
        assertEquals(r.toString(), "true", r.s("ok"))
        return r.s("id")
    }

    @Test fun authoringGivesTheSkillTheNameMapAndEveryListedExample() = runTest {
        val r = guide()
        assertEquals("true", r.s("ok"))
        val text = r.s("guide")
        // Skill body, with the header removed
        assertTrue(text.contains("app.json"))
        assertFalse(text.startsWith("---"))
        assertFalse(text.contains("aliases:"))
        // Which MCP tool each phone tool name maps to is written up front
        for (n in listOf(McpMiniAppTools.SAVE, McpMiniAppTools.OPEN, McpMiniAppTools.IMPORT)) assertTrue(n, r.s("mcp").contains(n))
        // All examples listed by the skill are there, and each is a complete set of save args
        val listed = Regex("examples/([a-z0-9-]+)\\.json").findAll(text).map { it.groupValues[1] }.toSet()
        val examples = r["examples"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listed, examples.map { it.s("name") }.toSet())
        assertTrue(listed.size >= 3)
        examples.forEach { assertTrue(it.s("name"), "manifest" in it["save"]!!.jsonObject) }
        val defs = tools.definitions().associateBy { it.jsonObject.s("name") }
        fun readOnly(n: String) = defs.getValue(n).jsonObject["annotations"]!!.jsonObject.s("readOnlyHint")
        assertEquals("true", readOnly(McpMiniAppTools.AUTHORING))
        assertEquals("true", readOnly(McpMiniAppTools.OPEN))
        assertEquals("false", readOnly(McpMiniAppTools.SAVE))
    }

    @Test fun everyExampleSavesAsAnOwnAppThatListsAndRuns() = runTest {
        guide()["examples"]!!.jsonArray.map { it.jsonObject }.forEach { e ->
            val r = tools.call(McpMiniAppTools.SAVE, e["save"]!!.jsonObject)
            // Same shape as miniapp_save
            assertEquals(e.s("name"), "true", r.s("ok"))
            assertEquals("true", r.s("created"))
            assertEquals("1", r.s("version"))
            assertEquals("miniapp:${r.s("id")}", r.s("card"))
        }
        val apps = tools.call(McpMiniAppTools.LIST, none)["apps"]!!.jsonArray.map { it.jsonObject }
        assertEquals(3, apps.size)
        // Written on the computer counts as the user's own, not marked as imported; newly created ones are not bound to a conversation
        apps.forEach { assertEquals("false", it.s("imported")); assertEquals(null, store.entry(it.s("id"))!!.conversationId) }
        val l = apps.single { it.s("name") == "账本" }.s("id")
        assertEquals("true", call(McpMiniAppTools.RUN, """{"id":"$l","action":"add","params":{"amount":30}}""").s("ok"))
    }

    @Test fun openThenEditSavesANewVersionAndKeepsData() = runTest {
        val l = savedLedger()
        call(McpMiniAppTools.RUN, """{"id":"$l","action":"add","params":{"amount":30}}""")
        val card = call(McpMiniAppTools.OPEN, """{"id":"$l"}""")
        assertEquals("true", card.s("ok"))
        assertTrue(card.s("card").contains("version 1"))
        val html = call(McpMiniAppTools.OPEN, """{"id":"$l","file":"ui/index.html"}""").s("content")
        assertEquals(LEDGER_HTML, html)

        val r = call(McpMiniAppTools.SAVE, """{"id":"$l","baseVersion":1,"note":"加预算",
            "manifestPatch":[{"op":"add","path":"/tables/entries/columns/budget","value":{"type":"money"}}],
            "files":[{"path":"ui/index.html","edits":[{"find":"</body>","replace":"<p>预算</p></body>","expect":1}]}]}""")
        assertEquals(r.toString(), "true", r.s("ok"))
        assertEquals("false", r.s("created"))
        assertEquals("2", r.s("version"))
        assertEquals(listOf("add column entries.budget"), r["steps"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertTrue(call(McpMiniAppTools.OPEN, """{"id":"$l","file":"ui/index.html"}""").s("content").contains("<p>预算</p>"))
        assertEquals("1", tools.call(McpMiniAppTools.LIST, none)["apps"]!!.jsonArray.single().jsonObject["tables"]!!.jsonObject.s("entries"))
    }

    @Test fun saveErrorsHaveTheOnPhoneShapes() = runTest {
        val l = savedLedger()
        call(McpMiniAppTools.RUN, """{"id":"$l","action":"add","params":{"amount":30,"note":"午饭"}}""")
        fun JsonObject.failed(code: String) {
            assertEquals(toString(), "false", s("ok")); assertEquals(code, s("error")); assertEquals("true", s("recoverable"))
            assertTrue(s("message").isNotBlank())
        }
        // Version doesn't match
        call(McpMiniAppTools.SAVE, """{"id":"$l","baseVersion":7,"note":"x"}""").failed("miniapp_conflict")
        // Manifest check: each message verbatim
        val bad = call(McpMiniAppTools.SAVE, """{"id":"$l","baseVersion":1,"note":"x",
            "manifestPatch":[{"op":"add","path":"/actions/bad","value":{"title":"坏","kind":"insert","table":"nope"}}]}""")
        bad.failed("miniapp_invalid")
        assertTrue(bad.s("message"), bad.s("message").contains("nope"))
        // Find-and-replace doesn't match
        call(McpMiniAppTools.SAVE, """{"id":"$l","baseVersion":1,"note":"x",
            "files":[{"path":"ui/index.html","edits":[{"find":"不存在的字","replace":"y","expect":1}]}]}""").failed("miniapp_invalid")
        // Would lose data: refused first; the computer side asks the user, then saves with confirmDestructive
        val drop = """"id":"$l","baseVersion":1,"note":"去掉备注","manifestPatch":[{"op":"remove","path":"/tables/entries/columns/note"}]"""
        val refused = call(McpMiniAppTools.SAVE, "{$drop}")
        refused.failed("miniapp_needs_confirm")
        assertTrue(refused.s("message").contains("entries.note"))
        val ok = call(McpMiniAppTools.SAVE, """{$drop,"confirmDestructive":true}""")
        assertEquals(ok.toString(), "2", ok.s("version"))
        // Creating new without a manifest
        call(McpMiniAppTools.SAVE, """{"note":"x","files":[{"path":"ui/index.html","content":"<p></p>"}]}""").failed("miniapp_invalid")
        // A wrong shape of the args themselves is a tool error
        for (a in listOf("""{"id":"$l"}""", """{"note":"x","files":[{"nope":1}]}""", """{"note":"x","baseVersion":"1"}""", """{"note":"x","manifest":[]}""")) {
            try {
                call(McpMiniAppTools.SAVE, a)
                fail("$a should be refused")
            } catch (_: McpTaskTools.ToolError) {
            }
        }
    }

    @Test fun openUnknownAppOrFile() = runTest {
        call(McpMiniAppTools.OPEN, """{"id":"nope-0000"}""").let { assertEquals("no_app", it.s("error")) }
        val l = ledger(AppOrigin.Imported)
        assertEquals("true", call(McpMiniAppTools.OPEN, """{"id":"$l"}""").s("imported"))
        call(McpMiniAppTools.OPEN, """{"id":"$l","file":"ui/none.html"}""").let { assertEquals("miniapp_no_file", it.s("error")) }
    }

    private fun packed(withData: Boolean = false): String {
        val m = parseManifest(LEDGER_JSON).getOrThrow()
        val content = PackageContent(m, mapOf("ui/index.html" to LEDGER_HTML.toByteArray()),
            PackageMeta(mikaVersion = "test", lib = m.lib, note = "分享来的账本", withData = withData), if (withData) byteArrayOf(1) else null)
        return java.util.Base64.getEncoder().encodeToString(MiniAppPackage.export(content))
    }

    @Test fun importInstallsAPackageAsANewImportedApp() = runTest {
        val r = call(McpMiniAppTools.IMPORT, """{"package":"${packed()}"}""", importing)
        assertEquals(r.toString(), "true", r.s("ok"))
        assertEquals("true", r.s("created"))
        assertEquals("1", r.s("version"))
        val app = importing.call(McpMiniAppTools.LIST, none)["apps"]!!.jsonArray.single().jsonObject
        assertEquals(r.s("id"), app.s("id"))
        assertEquals("true", app.s("imported"))
        // Importing the same package again gives another new mini app
        assertTrue(call(McpMiniAppTools.IMPORT, """{"package":"${packed()}"}""", importing).s("id") != r.s("id"))
        // After import it can still be edited as a new version
        val edit = call(McpMiniAppTools.SAVE, """{"id":"${r.s("id")}","baseVersion":1,"note":"改名",
            "manifestPatch":[{"op":"replace","path":"/name","value":"我的账本"}]}""", importing)
        assertEquals(edit.toString(), "2", edit.s("version"))
    }

    @Test fun importRefusesWhatIsNotAPackage() = runTest {
        val garbage = java.util.Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3))
        val r = call(McpMiniAppTools.IMPORT, """{"package":"$garbage"}""", importing)
        assertEquals("false", r.s("ok"))
        assertEquals("miniapp_bad_package", r.s("error"))
        try {
            call(McpMiniAppTools.IMPORT, """{"package":"not base64 ***"}""", importing)
            fail("bad base64 should be refused")
        } catch (_: McpTaskTools.ToolError) {
        }
        assertEquals("0", importing.call(McpMiniAppTools.LIST, none).s("count"))
    }

    @Test fun pausedRefusesSaveAndImport() = runTest {
        val paused = McpTaskTools(RemoteTaskService(FakeRemoteTasks(), paused = PauseFlag { true }), miniapps = port, miniappInstall = install)
        for ((n, a) in listOf(McpMiniAppTools.SAVE to """{"note":"x"}""", McpMiniAppTools.IMPORT to """{"package":"${packed()}"}""")) {
            try {
                paused.call(n, args(a))
                fail("$n should be refused while paused")
            } catch (e: McpTaskTools.ToolError) {
                assertEquals(PauseFlag.REMOTE_MESSAGE, e.message)
            }
        }
        // Reading the authoring guide and opening work as usual
        assertEquals("true", paused.call(McpMiniAppTools.AUTHORING, none).s("ok"))
    }
}
