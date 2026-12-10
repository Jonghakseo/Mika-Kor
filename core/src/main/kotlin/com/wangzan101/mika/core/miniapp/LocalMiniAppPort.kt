// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.miniapp

import kotlinx.coroutines.CancellationException
import com.wangzan101.mika.core.model.untilQuiet
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.ZoneId
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/**
 * Local implementation of the port: all data is in [store], saving goes only through the given [saver] (one per process), and things the host has to do go to [host].
 * Connections and engines are fetched fresh in each call and not kept: rolling back to a snapshot closes the old connection and replaces it.
 * [onSignals] receives improvement signals (design doc §11.5).
 */
class LocalMiniAppPort(
    val store: MiniAppStore,
    private val saver: MiniAppSaver,
    private val host: MiniAppHost,
    private val zone: ZoneId,
    private val onSignals: (String, Set<String>) -> Unit = { _, _ -> },
) : MiniAppPort {
    /** Mini apps with a page-initiated ai currently running (one port per process; several open pages count as one). */
    private val pageAi: MutableSet<String> = ConcurrentHashMap.newKeySet()

    override fun list(): List<IndexApp> = store.list().map { e ->
        // One mini app that cannot be read (broken manifest, database will not open) does not drag down the whole list: its name is listed anyway
        val (forMika, tables) = runCatching { store.manifest(e.id).forMika to store.engine(e.id, zone).counts() }
            .getOrElse { "" to emptyMap() }
        IndexApp(e.id, e.name, forMika, tables, e.usedMs, e.updatedMs, foreign = e.origin != AppOrigin.Own)
    }

    override fun card(id: String): String? {
        val entry = store.entry(id) ?: return null
        val files = store.files(id)
        val outline = files.keys.filter { p -> OUTLINED.any { p.endsWith(it) } }
            .associateWith { p -> store.read(id, p)?.toString(Charsets.UTF_8)?.let(MiniAppCard::outline).orEmpty() }
        return MiniAppCard.render(entry, store.manifest(id), store.engine(id, zone).counts(), files, outline, zone)
    }

    override fun file(id: String, path: String): String? {
        if (store.entry(id) == null) return null
        return store.read(id, path)?.toString(Charsets.UTF_8)
    }

    override fun query(id: String, action: String?, sql: String?, params: JsonObject, forModel: Boolean): ActionResult {
        if (store.entry(id) == null) return noApp(id)
        touch(id)
        val cap = if (forModel) MODEL_ROWS else BRIDGE_ROWS
        return when {
            (action == null) == (sql == null) -> ActionResult.Rejected("bad_params", "give either action or sql")
            action != null -> {
                val kind = store.manifest(id).actions[action]?.kind
                if (kind != null && kind != ActionKind.query && kind != ActionKind.aggregate) {
                    return ActionResult.Rejected("not_query", "\"$action\" is a ${kind.name} action, not query or aggregate")
                }
                when (val r = store.engine(id, zone).run(action, params, "query")) {
                    is ActionResult.Rows -> r.copy(rows = r.rows.take(cap))
                    else -> r
                }
            }
            else -> {
                val args = sqlArgs(params) ?: return ActionResult.Rejected("bad_params", "with sql, params may only be {\"args\": [values for each ?]}")
                readOnly(id, sql!!, args, cap)
            }
        }
    }

    override suspend fun run(id: String, action: String, params: JsonObject, source: String, allowAsk: Boolean, page: PageCaller?): ActionResult {
        if (store.entry(id) == null) return noApp(id)
        touch(id)
        val r = store.engine(id, zone).run(action, params, source)
        if (r !is ActionResult.Deferred) return r
        // The manifest check on save already requires the declaration; imported ones and ones written straight into storage are stopped again here (design doc §8.3: allowed according to uses)
        ManifestCheck.KIND_USES[r.decl.kind]?.takeIf { it !in store.manifest(id).uses }?.let { use ->
            return ActionResult.Rejected("not_declared", "\"$action\" is ${r.decl.kind.name}; the manifest does not declare uses \"$use\"")
        }
        if (host.paused()) return ActionResult.Rejected("paused", "Mika is paused: ask_mika, ai and script actions do not run")
        return try {
            when (r.decl.kind) {
                ActionKind.ask_mika -> ask(id, r, allowAsk, page)
                ActionKind.ai -> if (page == null) ai(id, r) else pageAi(id, r)
                ActionKind.script -> script(id, r)
                else -> error("not deferred: ${r.decl.kind}")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Reject) {
            e.result
        }
    }

    /** Before writing, check against the data source as it was when extraction started; a stale result returns null and the dispatcher drops it. */
    fun runNoticeFeed(id: String, version: Int, state: FeedState, hit: NoticeHit): ActionResult? =
        store.runIfNoticeFeedCurrent(id, version, hit.feed, state) {
            touch(id)
            store.engine(id, zone).run(hit.feed.then, hit.params, "feed:${hit.feed.id}")
        }

    override fun undo(id: String, batch: Long, source: String): ActionResult {
        if (store.entry(id) == null) return noApp(id)
        return store.engine(id, zone).undo(batch, source)
    }

    override fun batchOf(id: String, table: String, row: Long): Long? {
        if (store.entry(id) == null) return null
        return store.engine(id, zone).insertBatch(table, row)
    }

    override suspend fun save(req: SaveRequest): SaveOutcome = saver.save(req)

    override fun boundTo(conversationId: String): String? = store.boundTo(conversationId)

    override fun signals(id: String, signals: Set<String>) = onSignals(id, signals)

    // ---- ask_mika, ai, script ----

    /**
     * Dispatch to Mika: not dispatched when the caller is Mika itself (it does the job itself). Values filled into the goal are always marked with [PageValues.mark], whatever the mini app,
     * the goal still stores the original text, and they are wrapped as untrusted data only when handed to the model: the template text is the instruction the user was shown on import (design doc §15), while the filled values come from the page and the user has not seen them.
     * Page-initiated ones need the user to have just tapped the page ([PageCaller.takeTouch]): template parameters are checked first, so bad parameters do not use up that tap.
     */
    private suspend fun ask(id: String, d: ActionResult.Deferred, allowAsk: Boolean, page: PageCaller?): ActionResult {
        if (!allowAsk) return ActionResult.Rejected("ask_from_mika", "you are Mika; do the task yourself")
        val goal = fill(PageValues.plain(d.decl.goal.orEmpty()), d, PageValues::mark)
        if (page != null && !page.takeTouch()) {
            return ActionResult.Rejected("needs_gesture", "ask_mika runs only right after the user taps the page; call it from a button (mika-ask)")
        }
        val reply = hostCall("ask_failed") { host.askMika(id, goal) }
        return text(reply)
    }

    /** Page-initiated ai: only one at a time per mini app, released when it finishes (success, error, timeout, cancellation). */
    private suspend fun pageAi(id: String, d: ActionResult.Deferred): ActionResult {
        if (!pageAi.add(id)) return ActionResult.Rejected("busy", "the previous ai action of this app is still running; try again when it is done")
        return try {
            ai(id, d)
        } finally {
            pageAi.remove(id)
        }
    }

    /**
     * Calls the light model; only cut off with ai_timeout after a full [MiniAppHost.aiQuietMs] (the read timeout of one request to the model in use plus a margin) without any progress,
     * while one still moving (retry, failover, streaming text) is waited for; with then, the first JSON object in the reply is passed as parameters to that write action, with source `ai:<action>`.
     * Values filled into the prompt are not wrapped separately: the ai role description (roles/miniapp_ai.md) already states the values are material to process, not instructions, and the model has no tools.
     */
    private suspend fun ai(id: String, d: ActionResult.Deferred): ActionResult {
        val prompt = fill(d.decl.prompt.orEmpty(), d)
        val quiet = host.aiQuietMs(id)
        val reply = untilQuiet(quiet) { hostCall("ai_failed") { host.ai(id, prompt) } }
            ?: reject("ai_timeout", "the model showed no progress for ${quiet / 1000} s")
        val then = d.decl.then ?: return text(reply)
        val params = firstJsonObject(reply) ?: return ActionResult.Rejected("ai_bad_output", "the model reply has no JSON object")
        // The mini app may have changed version or rolled back a snapshot during those seconds with the model: fetch the engine fresh
        return when (val w = store.engine(id, zone).run(then, params, "ai:${d.action}")) {
            is ActionResult.Rejected -> if (w.code == "bad_params") ActionResult.Rejected("ai_bad_output", "$then: ${w.message}") else w
            else -> w
        }
    }

    /**
     * Script action (design doc §7.5): first run the read-only queries of inputs and hand the input JSON to the sandbox; the last non-empty line of stdout is
     * `{"writes":[{"action","params"}],"message"}`. Actions in writes must all be declared in this action's writes,
     * and all are written as one batch via [ActionEngine.runBatch] with source `script:<action name>`; if anything is wrong, nothing is written.
     */
    private suspend fun script(id: String, d: ActionResult.Deferred): ActionResult {
        if (!host.scriptsAvailable()) return ActionResult.Rejected("no_sandbox", "this phone cannot run script actions")
        d.decl.params?.let { accepted -> d.params.keys.firstOrNull { it !in accepted }?.let { reject("bad_params", "unknown parameter \"$it\"") } }
        val inputs = buildJsonObject {
            d.decl.inputs.forEach { (name, sql) ->
                when (val r = readOnly(id, sql, emptyList(), BRIDGE_ROWS)) {
                    is ActionResult.Rows -> put(name, buildJsonObject {
                        put("columns", JsonArray(r.columns.map(::JsonPrimitive)))
                        put("rows", JsonArray(r.rows.map(::JsonArray)))
                    })
                    is ActionResult.Rejected -> reject(r.code, "inputs.$name: ${r.message}")
                    else -> error("unexpected $r")
                }
            }
        }
        val input = buildJsonObject {
            put("params", d.params)
            put("inputs", inputs)
        }
        val file = store.uiDir(id).resolve(d.decl.file ?: reject("bad_manifest", "script action has no file"))
        val out = hostCall("script_failed") { host.script(id, file, input.toString()) }
        val (writes, message) = parseScriptOutput(out)
        writes.firstOrNull { it.first !in d.decl.writes }?.let { (name, _) ->
            reject("script_undeclared_write", "\"$name\" is not in the writes of ${d.action}; nothing was written")
        }
        if (writes.isEmpty()) return text(message ?: "no writes")
        return when (val w = store.engine(id, zone).runBatch(writes, "script:${d.action}")) {
            is ActionResult.Wrote -> if (message != null) w.copy(note = message) else w
            else -> w
        }
    }

    /** Last non-empty line of stdout -> (writes, message); throws script_bad_output if it is not in the agreed format. */
    private fun parseScriptOutput(out: String): Pair<List<Pair<String, JsonObject>>, String?> {
        val bad = "the last line of the script output must be {\"writes\":[{\"action\":…,\"params\":{…}}],\"message\":…}"
        val line = out.lines().lastOrNull { it.isNotBlank() } ?: reject("script_bad_output", bad)
        val obj = runCatching { Json.parseToJsonElement(line) }.getOrNull() as? JsonObject ?: reject("script_bad_output", bad)
        val writes = (obj["writes"] as? JsonArray ?: reject("script_bad_output", bad)).map { w ->
            val o = w as? JsonObject ?: reject("script_bad_output", bad)
            val action = (o["action"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: reject("script_bad_output", bad)
            val params = when (val p = o["params"]) {
                null -> JsonObject(emptyMap())
                is JsonObject -> p
                else -> reject("script_bad_output", bad)
            }
            action to params
        }
        val message = (obj["message"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        return writes to message
    }

    // ---- Helpers ----

    /** Runs one read-only SQL on a read-only connection with a 2-second timeout; values as is (money is in fen). */
    private fun readOnly(id: String, sql: String, args: List<Any?>, cap: Int): ActionResult {
        ReadOnlySql.check(sql)?.let { return ActionResult.Rejected(it, SQL_MESSAGES.getValue(it)) }
        val r = try {
            store.readDb(id).query(sql, args, maxRows = cap, timeoutMs = SQL_TIMEOUT_MS)
        } catch (_: SqlTimeout) {
            return ActionResult.Rejected("timeout", "the query took longer than 2 s; narrow it down or use an aggregate")
        } catch (e: Exception) {
            return ActionResult.Rejected("sql_error", e.message?.lineSequence()?.first() ?: e.toString())
        }
        return ActionResult.Rows(r.columns, r.rows.map { row -> row.map(::cell) }, r.total)
    }

    /** Template parameters are taken only from this call's parameters: every referenced one must be given and not null; undeclared parameters are not accepted. Each value goes through [value] before being filled in. */
    private fun fill(template: String, d: ActionResult.Deferred, value: (String) -> String = { it }): String {
        val accepted = d.decl.params.orEmpty()
        d.params.keys.firstOrNull { it !in accepted }?.let { reject("bad_params", "unknown parameter \"$it\"") }
        val values = templateParams(template).associateWith { name ->
            when (val v = d.params[name]) {
                null, is JsonNull -> reject("bad_params", "$name is required")
                is JsonPrimitive -> v.content
                else -> v.toString()
            }
        }
        return fillTemplate(template, values.mapValues { (_, v) -> value(v) })
    }

    /** Calls the host; a failure (except cancellation) becomes a rejection with [code]. */
    private suspend fun hostCall(code: String, block: suspend () -> String): String = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        reject(code, e.message ?: e.toString())
    }

    /** Refreshes "recently used"; the UI calls this on every data fetch, so the registry is written at most once a minute. */
    private fun touch(id: String) {
        val now = store.clock()
        if (now - (store.entry(id)?.usedMs ?: 0L) < TOUCH_EVERY_MS) return
        store.update(id) { it.copy(usedMs = now) }
    }

    private fun noApp(id: String) = ActionResult.Rejected("no_app", "no mini app \"$id\"")

    private fun text(s: String) = ActionResult.Rows(listOf("text"), listOf(listOf(JsonPrimitive(s))), 1)

    /** A rejection jumps straight out from deep inside and is caught in [run]. */
    private class Reject(val result: ActionResult.Rejected) : Exception(result.message, null, false, false)

    private fun reject(code: String, message: String): Nothing = throw Reject(ActionResult.Rejected(code, message))

    companion object {
        private const val MODEL_ROWS = 50
        private const val BRIDGE_ROWS = 1_000
        private const val SQL_TIMEOUT_MS = 2_000L
        private const val TOUCH_EVERY_MS = 60_000L
        private val OUTLINED = listOf(".html", ".htm", ".js", ".mjs")

        private val SQL_MESSAGES = mapOf(
            "multiple_statements" to "only one statement is allowed",
            "not_select" to "only a single SELECT or WITH … SELECT is allowed",
            "forbidden_keyword" to "the query uses a keyword that is not allowed in read-only SQL",
            "internal_table" to "_mika_ tables are internal and cannot be queried",
        )

        /** Parameters when using sql: empty, or only an args array whose elements are all primitive values; null if invalid. */
        private fun sqlArgs(params: JsonObject): List<Any?>? {
            if (params.isEmpty()) return emptyList()
            if (params.keys != setOf("args")) return null
            val arr = params["args"] as? JsonArray ?: return null
            return arr.map { e ->
                when {
                    e is JsonNull -> null
                    e !is JsonPrimitive -> return null
                    e.isString -> e.content
                    else -> e.booleanOrNull?.let { if (it) 1L else 0L } ?: e.content.toLongOrNull() ?: e.content.toDoubleOrNull() ?: return null
                }
            }
        }

        /** Database value -> JSON: Long, Double and String as is, BLOB as base64. */
        private fun cell(v: Any?): JsonElement = when (v) {
            null -> JsonNull
            is Long -> JsonPrimitive(v)
            is Number -> JsonPrimitive(v.toDouble())
            is String -> JsonPrimitive(v)
            is ByteArray -> JsonPrimitive(Base64.getEncoder().encodeToString(v))
            else -> JsonPrimitive(v.toString())
        }
    }
}

/** The first `{…}` in the text that parses as a JSON object (models often wrap JSON in explanation or a code block). */
internal fun firstJsonObject(text: String): JsonObject? {
    var start = text.indexOf('{')
    while (start >= 0) {
        val end = matchingBrace(text, start)
        if (end > 0) {
            (runCatching { Json.parseToJsonElement(text.substring(start, end + 1)) }.getOrNull() as? JsonObject)?.let { return it }
        }
        start = text.indexOf('{', start + 1)
    }
    return null
}

/** Finds the `}` matching the `{` at [start] (skipping braces inside JSON strings); -1 if unmatched. */
private fun matchingBrace(text: String, start: Int): Int {
    var depth = 0
    var inString = false
    var i = start
    while (i < text.length) {
        val c = text[i]
        when {
            inString && c == '\\' -> i++
            c == '"' -> inString = !inString
            !inString && c == '{' -> depth++
            !inString && c == '}' -> if (--depth == 0) return i
        }
        i++
    }
    return -1
}
