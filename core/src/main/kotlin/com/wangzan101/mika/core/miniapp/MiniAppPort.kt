// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.miniapp

import kotlinx.serialization.json.JsonObject
import java.io.File

/**
 * One mini app in the opening index (design doc §10.2): [tables] is the row count per table, [foreign] true means someone else wrote it (import, directory).
 */
data class IndexApp(
    val id: String,
    val name: String,
    val forMika: String,
    val tables: Map<String, Int>,
    val usedMs: Long,
    val updatedMs: Long,
    val foreign: Boolean,
)

/**
 * Things the port cannot do by itself and the host (App) has to do. The core only knows this interface; the App side implements it; tests use a fake.
 */
interface MiniAppHost {
    /** "Pause Mika" is on: ask_mika, ai and script do not run (design doc §13). */
    fun paused(): Boolean

    /** Whether this phone can run script actions (sandbox installed, arm64). */
    fun scriptsAvailable(): Boolean

    /** Dispatches [goal] to Mika as a user-present task; returns a "dispatched" note. */
    suspend fun askMika(appId: String, goal: String): String

    /** Calls the light model once (the main model if none is configured); returns the model's raw text. */
    suspend fun ai(appId: String, prompt: String): String

    /**
     * How long [ai] may go without any progress (sending a request, receiving a reply, data arriving on the stream): the read timeout of one request to the model used this time (users may raise it for slow local inference)
     * plus [AI_QUIET_MARGIN_MS]. The port only cuts calls that have gone silent; moving ones (retry, key switch, failover within the group, streaming text) are not cut, so what could finish before still finishes.
     * The default uses the default read timeout of model requests (120 seconds).
     */
    fun aiQuietMs(appId: String): Long = DEFAULT_AI_QUIET_MS

    companion object {
        const val AI_QUIET_MARGIN_MS = 30_000L
        const val DEFAULT_AI_QUIET_MS = 120_000L + AI_QUIET_MARGIN_MS
    }

    /** Runs [file] in this mini app's sandbox workspace, with [input] as the input JSON; returns the full stdout, throws on failure. */
    suspend fun script(appId: String, file: File, input: String): String
}

/**
 * A call the page makes through the bridge (design doc §8.3). The page script can call whenever it likes: on open, in a loop, on a timer,
 * so for jobs handed to the model the port uses this to check whether the user is really present (§6: ask_mika is a "user present" dispatch).
 */
fun interface PageCaller {
    /**
     * The user has just really tapped this page (a native touch, key press or accessibility click, which page scripts cannot fake): if so, consume it and return true,
     * so one tap lets through only one dispatch; otherwise return false.
     */
    fun takeTouch(): Boolean
}

/**
 * All callers (model tools, the UI bridge, MCP, data sources) use mini apps through here.
 * When the mini app is not found: reads return null, actions return `Rejected("no_app", …)`.
 */
interface MiniAppPort {
    /** All mini apps, one entry each (opening index, list). */
    fun list(): List<IndexApp>

    /** The mini app's "card" ([MiniAppCard]); null if there is no such mini app. */
    fun card(id: String): String?

    /** Full text of a file in the current version (app.json included); null if missing. */
    fun file(id: String, path: String): String?

    /**
     * Runs either a declared query/aggregate action ([action]) or one read-only SQL ([sql]).
     * With [forModel] at most 50 rows, otherwise 1,000 rows; [ActionResult.Rows.total] is the row count without truncation.
     * With [sql], [params] can only be empty, or `{"args":[…]}` filling the `?` in the SQL in order.
     */
    fun query(id: String, action: String?, sql: String?, params: JsonObject, forModel: Boolean): ActionResult

    /**
     * Runs a declared action; writes record [source] as the source. ask_mika, ai and script are also completed here;
     * when [allowAsk] is false (the caller is Mika), ask_mika is rejected.
     * [page] not null means it was initiated by the page (the UI bridge): ask_mika needs the user to have just tapped the page (otherwise `needs_gesture`),
     * and ai runs only one at a time per mini app (otherwise `busy`). Other callers pass null.
     */
    suspend fun run(id: String, action: String, params: JsonObject, source: String, allowAsk: Boolean, page: PageCaller? = null): ActionResult

    /** Undoes a batch by its undo number. */
    fun undo(id: String, batch: Long, source: String): ActionResult

    /**
     * The batch that inserted row [row] of [table] (the latest insert in the change log; putting it back on undo counts too);
     * the per-row "Undo this" in the UI relies on it to find the undo number. Null if not in the change log (cleared after 30 days, or the row came from a migration) or there is no such mini app.
     */
    fun batchOf(id: String, table: String, row: Long): Long?

    /** Create, or save a new version (design doc §11). */
    suspend fun save(req: SaveRequest): SaveOutcome

    /** The mini app bound to this conversation; with several bound, the most recently created or bound one. */
    fun boundTo(conversationId: String): String?

    /** Improvement signals for this mini app that came up in one task (design doc §11.5), handed to whoever drafts suggestions. */
    fun signals(id: String, signals: Set<String>)
}
