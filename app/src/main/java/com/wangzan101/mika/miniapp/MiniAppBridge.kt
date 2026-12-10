// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.miniapp

import android.webkit.JavascriptInterface
import com.wangzan101.mika.core.miniapp.ActionKind
import com.wangzan101.mika.core.miniapp.ActionResult
import com.wangzan101.mika.core.miniapp.MiniAppJson
import com.wangzan101.mika.core.miniapp.MiniAppManifest
import com.wangzan101.mika.core.miniapp.MiniAppPort
import com.wangzan101.mika.core.miniapp.MiniAppStore
import com.wangzan101.mika.core.miniapp.PageCaller
import com.wangzan101.mika.core.miniapp.parseManifest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * The bridge between the mini app page and native code (design doc §8.3), called `MikaBridge` in the page. The wire contract is in the comment at the top of the component library's `mika-ui.js`:
 * the page calls `MikaBridge.call(id, method, argsJson)`, which is handled here in [scope], and then `window.__mikaReply(id, json)` is run through [post].
 *
 * - run: source fixed to `user`, ask_mika allowed (the port lets it through by the manifest's uses: without task declared it answers not_declared);
 *   the call counts as page-initiated ([page]): ask_mika needs the user to have just tapped this page (otherwise needs_gesture), ai runs only one at a time per mini app (otherwise busy)
 * - query: read-only SQL, at most 1,000 rows (not the 50 rows given to the model), values as is (money is in cents)
 * - undo: by undo ID, or by row (the batch that inserted this row); source `user`
 * - schema: when [scriptsAvailable] is false (this phone has no sandbox), script actions carry `"unavailable": "no_sandbox"`, and components grey out the button based on it (design doc §7.5)
 * - toast, share, openFile, pickFile: handed to the UI side [ui]; when there is none (probe run, unit tests) it answers unsupported
 *
 * Only the annotations come from Android: it runs directly in JVM unit tests. [scope] decides which thread does the work (the UI gives the IO thread), and [post] goes back to the main thread itself.
 * [page] is the native record of "the user just tapped this page" (see [PageTouch]); when not given, it is treated as never tapped.
 */
class MiniAppBridge(
    private val appId: String,
    private val port: MiniAppPort,
    private val scope: CoroutineScope,
    private val post: (String) -> Unit,
    private val ui: Ui? = null,
    private val scriptsAvailable: () -> Boolean = { true },
    private val page: PageCaller = PageCaller { false },
) {
    /** The few things the UI has to do. Paths are all relative paths under data/files, already checked not to escape it. */
    interface Ui {
        suspend fun toast(text: String)
        suspend fun shareText(text: String)
        suspend fun shareFile(path: String)
        /** Opens a file under data/files/; when [asText] is true, it is shown to people only as plain text (content that runs things, such as web pages and SVG). */
        suspend fun openFile(path: String, asText: Boolean)

        /** At most [ACTIVE_SNIFF] bytes from the start of the file, used to recognize web pages and SVG without an extension. */
        suspend fun head(path: String): ByteArray

        /** Lets the user pick a file, stores it in data/files/ and returns the relative path; null when cancelled. */
        suspend fun pickFile(accept: String?): String?
    }

    @JavascriptInterface
    fun call(id: String?, method: String?, argsJson: String?) {
        val callId = id ?: return
        scope.launch {
            val reply = try {
                ok(handle(method.orEmpty(), parseArgs(argsJson)))
            } catch (e: CancellationException) {
                throw e
            } catch (e: BridgeError) {
                error(e.code, e.detail)
            } catch (e: Exception) {
                error("failed", e.message ?: e.toString())
            }
            post(replyScript(callId, reply))
        }
    }

    /**
     * When this mini app's data version changes (not counting the one at the start), tells the page to query again.
     * After a cold start, changes doesn't have its key yet (only after the first bump); a missing key counts as 0, so the first bump is a 0->1 change and is still notified.
     */
    fun watch(changes: Flow<Map<String, Long>>): Job = scope.launch {
        changes.map { it[appId] ?: 0L }.distinctUntilChanged().drop(1).collect { post(CHANGED) }
    }

    private suspend fun handle(method: String, args: JsonObject): JsonElement = when (method) {
        "run" -> {
            val action = args.string("action") ?: bad("run needs {\"action\", \"params\"}")
            val params = when (val p = args["params"]) {
                null, is JsonNull -> JsonObject(emptyMap())
                is JsonObject -> p
                else -> bad("params must be an object")
            }
            when (val r = port.run(appId, action, params, SOURCE, allowAsk = true, page = page)) {
                is ActionResult.Rows -> buildJsonObject {
                    put("columns", JsonArray(r.columns.map(::JsonPrimitive)))
                    put("rows", objects(r))
                    put("total", r.total)
                }
                else -> value(r)
            }
        }
        "query" -> {
            val sql = args.string("sql") ?: bad("query needs {\"sql\", \"args\"}")
            val sqlArgs = when (val a = args["args"]) {
                null, is JsonNull -> JsonArray(emptyList())
                is JsonArray -> a
                else -> bad("args must be an array")
            }
            when (val r = port.query(appId, null, sql, JsonObject(mapOf("args" to sqlArgs)), forModel = false)) {
                is ActionResult.Rows -> objects(r)
                else -> value(r)
            }
        }
        "schema" -> {
            val text = port.file(appId, "app.json") ?: throw BridgeError("no_app", "no mini app \"$appId\"")
            schema(parseManifest(text).getOrElse { throw BridgeError("failed", it.message ?: "bad app.json") }, scriptsAvailable())
        }
        "undo" -> {
            val batch = (args["batch"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
            val table = args.string("table")
            val row = (args["row"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
            val b = when {
                batch != null -> batch
                table != null && row != null -> port.batchOf(appId, table, row) ?: run {
                    if (port.file(appId, "app.json") == null) throw BridgeError("no_app", "no mini app \"$appId\"")
                    throw BridgeError("no_batch", "no insert of $table #$row in the change log (it keeps 30 days)")
                }
                else -> bad("undo needs {\"batch\"} or {\"table\", \"row\"}")
            }
            value(port.undo(appId, b, SOURCE))
        }
        "toast" -> JsonNull.also { ui().toast(args.string("text") ?: bad("toast needs {\"text\"}")) }
        "share" -> JsonNull.also {
            val text = args.string("text")
            val path = args.string("path")
            when {
                text != null -> ui().shareText(text)
                path != null -> ui().shareFile(filePath(path))
                else -> bad("share needs {\"text\"} or {\"path\"}")
            }
        }
        "openFile" -> JsonNull.also {
            val p = filePath(args.string("path") ?: bad("openFile needs {\"path\"}"))
            ui().openFile(p, asText = activeContent(p, ui().head(p)))
        }
        "pickFile" -> ui().pickFile(args.string("accept"))?.let(::JsonPrimitive) ?: JsonNull
        else -> throw BridgeError("unknown_method", "no method \"$method\"")
    }

    private fun ui(): Ui = ui ?: throw BridgeError("unsupported", "not available here")

    private fun filePath(path: String): String {
        MiniAppStore.pathIssue(path)?.let { bad("path \"$path\": $it") }
        return path
    }

    private class BridgeError(val code: String, val detail: String) : Exception("$code: $detail")

    private fun bad(detail: String): Nothing = throw BridgeError("bad_args", detail)

    private fun parseArgs(json: String?): JsonObject {
        if (json.isNullOrBlank()) return JsonObject(emptyMap())
        return runCatching { Json.parseToJsonElement(json) }.getOrNull() as? JsonObject ?: bad("arguments must be a JSON object")
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** Results of writes and undos; a refusal becomes an error. */
    private fun value(r: ActionResult): JsonElement = when (r) {
        is ActionResult.Wrote -> buildJsonObject {
            put("batch", r.batch)
            put("op", r.op)
            put("rows", JsonArray(r.rows.map(::JsonPrimitive)))
            r.note?.let { put("note", it) }
        }
        is ActionResult.Rejected -> throw BridgeError(r.code, r.message)
        is ActionResult.Rows -> objects(r)
        is ActionResult.Deferred -> throw BridgeError("failed", "action \"${r.action}\" was not carried out")
    }

    private fun objects(r: ActionResult.Rows) = JsonArray(r.rows.map { row -> JsonObject(r.columns.zip(row).toMap()) })

    companion object {
        private const val SOURCE = "user"

        /** How many bytes from the start of the file are looked at to recognize the content. */
        const val ACTIVE_SNIFF = 512

        /** Extensions that browsers and viewers run as web pages or scripts. */
        private val ACTIVE_EXT = setOf("html", "htm", "xhtml", "xht", "shtml", "svg", "svgz", "xml", "xsl", "xslt", "mht", "mhtml", "hta")

        /**
         * Whether a file in data/files/ is content that runs things: by extension, or its start (after stripping BOM, whitespace, NUL) is `<`.
         * Imported data can bring in web pages and SVG placed there by someone else (design doc §12.2); handed to another app that opens it as a web page, it could run scripts and go online,
         * so such files are always shown to people only as text.
         */
        internal fun activeContent(path: String, head: ByteArray): Boolean {
            val name = path.substringAfterLast('/')
            if (name.contains('.') && name.substringAfterLast('.').lowercase() in ACTIVE_EXT) return true
            val text = String(head.copyOf(minOf(head.size, ACTIVE_SNIFF)), Charsets.ISO_8859_1)
            val start = text.indexOfFirst { it != '\u0000' && !it.isWhitespace() && it !in "\u00EF\u00BB\u00BF\u00FE\u00FF" }
            return start >= 0 && text[start] == '<'
        }

        internal const val CHANGED = "window.__mikaChanged && window.__mikaChanged()"

        /**
         * What `mika.schema()` gives: the tables and actions from app.json, in the same shape (defaults omitted). The probe run's fake bridge also uses it.
         * When [scripts] is false, each script action gets an extra `"unavailable": "no_sandbox"` (the same as the code when the port refuses).
         */
        fun schema(manifest: MiniAppManifest, scripts: Boolean = true): JsonObject {
            val full = MiniAppJson.encodeToJsonElement(MiniAppManifest.serializer(), manifest).jsonObject
            val actions = full["actions"]?.jsonObject ?: JsonObject(emptyMap())
            return buildJsonObject {
                put("tables", full["tables"] ?: JsonObject(emptyMap()))
                put("actions", if (scripts) actions else JsonObject(actions.mapValues { (name, a) ->
                    if (manifest.actions[name]?.kind != ActionKind.script) a else JsonObject(a.jsonObject + ("unavailable" to JsonPrimitive(NO_SANDBOX)))
                }))
            }
        }

        /** Reason code for script actions that can't run on this phone, the same as when `LocalMiniAppPort` refuses. */
        internal const val NO_SANDBOX = "no_sandbox"

        private fun ok(value: JsonElement) = buildJsonObject {
            put("ok", true)
            put("value", value)
        }

        private fun error(code: String, detail: String) = buildJsonObject {
            put("ok", false)
            put("error", buildJsonObject {
                put("code", code)
                put("detail", detail)
            })
        }

        /** `window.__mikaReply(id, "json")`: both arguments are JS string literals, with U+2028/2029 and `</` escaped. */
        internal fun replyScript(id: String, reply: JsonObject): String =
            "window.__mikaReply(${jsString(id)}, ${jsString(reply.toString())})"

        private fun jsString(s: String): String = JsonPrimitive(s).toString()
            .replace("\u2028", "\\u2028").replace("\u2029", "\\u2029").replace("</", "<\\/")
    }
}
