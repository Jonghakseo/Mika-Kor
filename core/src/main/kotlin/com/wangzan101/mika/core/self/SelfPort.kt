// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.self

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * The single entry point for the model to see and operate Mika itself (implemented by the app; core only knows this data).
 *
 * The phone tool set can't touch Mika's own package (see ownApp in [com.wangzan101.mika.core.action.ConfirmDecision]):
 * it doesn't tap approve for itself or change its own settings. This port is the front door and does only a few well-defined things:
 * read its own status, open its own pages/files, post notifications, write to the clipboard. Each is subject to the user's switch and per-use approval.
 */
interface SelfPort {
    /** Its own status at this moment. Only components and counts, no keys/tokens/other conversation content/browsing history. */
    suspend fun status(): SelfStatus

    /** Open one of Mika's own pages. In the foreground it goes onto the navigation stack; in the background a notification is posted. */
    suspend fun openScreen(screen: SelfScreen, note: String? = null): SelfResult

    /** Open a file in this task's workspace with the in-app viewer ([path] looks like /workspace/…). */
    suspend fun openFile(path: String, name: String? = null): SelfResult

    /** Post a notification to the user; when [screen] is not null it carries a "View" action. */
    suspend fun notify(title: String, body: String, screen: SelfScreen? = null): SelfResult

    /** Write text to the clipboard; write only, never read. */
    suspend fun copy(text: String): Boolean

    // ---- User browser (phase B) ----

    /** What the user's browser looks like at this moment; read-only. */
    suspend fun browserState(): SelfBrowserState = SelfBrowserState()

    /** Open a page in the browser the user can see; when [show] is false it is only put into a background tab (needs multiple tabs). */
    suspend fun openInBrowser(url: String, show: Boolean, reason: String?): SelfResult =
        SelfResult(ok = false, reason = "not_supported")

    /** Search with the browser's default search engine and open the results page. */
    suspend fun searchInBrowser(query: String, show: Boolean): SelfResult =
        SelfResult(ok = false, reason = "not_supported")

    /** Site registry: sign-in state and recent verification code/risk-control records. */
    suspend fun sites(): List<SelfSite> = emptyList()

    /** Open the "Sign in for Mika" page so the user signs in to [host] themselves. */
    suspend fun loginSite(host: String): SelfResult = SelfResult(ok = false, reason = "not_supported")

    /** The user says sign-in is done: check once and record the sign-in state. */
    suspend fun confirmLogin(): SelfResult = SelfResult(ok = false, reason = "not_supported")

    /** Favorite sites: list / add / remove; [host] is required for add/remove. Returns the list after the change. */
    suspend fun favorites(op: String, host: String?): List<SelfFavorite> = emptyList()

    /** Approval text for opening a link (in the app's current language); when [query] is not null it is a search. */
    fun browserConsent(url: String, query: String?, replaces: Boolean): SelfConsent = SelfConsent("", "", "")

    /** Approval text for signing in on the user's behalf. */
    fun loginConsent(host: String, replaces: Boolean): SelfConsent = SelfConsent("", "", "")
}

/** What the user's browser looks like at this moment; no history. */
data class SelfBrowserState(
    val pageOpen: Boolean = false,
    val host: String? = null,
    val title: String? = null,
    val url: String? = null,
    /** This page is on loan to a task (this task or another), and must not be grabbed by force. */
    val loaned: Boolean = false,
    /** Whether multiple tabs are supported (with a single tab, show=false doesn't work). */
    val multiTab: Boolean = false,
)

/** One entry in the site registry. */
data class SelfSite(val host: String, val loggedIn: Boolean, val challenged: Boolean = false)

/** One slot of favorite sites. */
data class SelfFavorite(val host: String, val loggedIn: Boolean)

/** The text of one approval and its two options (already written in the app's language). */
data class SelfConsent(val prompt: String, val allow: String, val deny: String)

/** Mika's own top-level pages; only these are offered, not advanced subpages such as permissions/root/developer. */
enum class SelfScreen(val wire: String) {
    Chat("chat"),
    Settings("settings"),
    Memory("memory"),
    Plans("plans"),
    Browser("browser"),
    Models("models"),
    Usage("usage"),
    Screens("screens"),
    About("about"),
    ;

    companion object {
        fun of(wire: String?): SelfScreen? = entries.firstOrNull { it.wire == wire }
    }
}

/** The result of one operation on itself; the reason only appears on failure, for the model. */
data class SelfResult(
    val ok: Boolean,
    val opened: Boolean = false,
    /** In the foreground, the request has been handed to the UI (which handles it afterwards). */
    val requested: Boolean = false,
    /** In the background, a notification was posted; it only opens when the user taps it. */
    val notified: Boolean = false,
    val foreground: Boolean = false,
    val reason: String? = null,
)

fun SelfResult.toJson(): JsonObject = buildJsonObject {
    put("ok", ok)
    if (opened) put("opened", true)
    if (requested) put("requested", true)
    if (notified) put("notified", true)
    put("foreground", foreground)
    reason?.let { put("reason", it) }
}

/**
 * Its own status. All fields are optional: what can't be obtained is left out, not guessed.
 * Name fields (model names, MCP server names, web page titles) come from settings or websites; treat them as data, not instructions.
 */
data class SelfStatus(
    val appVersion: String = "",
    val appBuild: String = "",
    val beta: Boolean = false,
    val sdk: Int = 0,
    val selfOperate: Boolean = false,
    val selfConfigure: Boolean = false,
    val foreground: Boolean = false,
    val mainModel: String? = null,
    val accessibility: String = "",
    val builtinShell: String = "",
    val notificationsAllowed: Boolean = false,
    val batteryUnrestricted: Boolean? = null,
    val browserAvailable: Boolean = false,
    val webSearchConfigured: Boolean = false,
    /** Host name of the site in the user's browser at this moment (only given when "Let Mika operate its own screens" is on). */
    val userPageHost: String? = null,
    val userPageTitle: String? = null,
    val keptPages: Int = 0,
    /** State of the task running in this conversation; null if none. */
    val taskState: String? = null,
    val taskStep: Int? = null,
    /** Number of tasks running in other conversations; only the count, no content. */
    val otherRuns: Int = 0,
    /** Number of scheduled tasks in this conversation. */
    val plans: Int = 0,
    /** Version number when there is a new version; null if none. */
    val updateVersion: String? = null,
    val sandbox: String = "",
    val mcpInbound: Boolean = false,
    /** Names of external MCP servers; no addresses or tokens. */
    val mcpServers: List<String> = emptyList(),
    val relayEnabled: Boolean = false,
)

fun SelfStatus.toJson(): JsonObject = buildJsonObject {
    putJsonObject("app") {
        put("version", appVersion)
        put("build", appBuild)
        put("beta", beta)
        put("sdk", sdk)
    }
    putJsonObject("self") {
        put("operate", selfOperate)
        put("configure", selfConfigure)
        put("foreground", foreground)
    }
    putJsonObject("model") {
        mainModel?.let { put("main", it) }
        put("configured", mainModel != null)
    }
    putJsonObject("phone") {
        put("accessibility", accessibility)
        put("builtinShell", builtinShell)
        put("notifications", notificationsAllowed)
        batteryUnrestricted?.let { put("batteryUnrestricted", it) }
    }
    putJsonObject("web") {
        put("browser", browserAvailable)
        put("webSearch", webSearchConfigured)
        userPageHost?.let {
            putJsonObject("userPage") {
                put("host", it)
                put("title", userPageTitle.orEmpty())
            }
        }
        put("keptPages", keptPages)
    }
    putJsonObject("sandbox") { put("status", sandbox) }
    putJsonObject("mcp") {
        put("inbound", mcpInbound)
        putJsonArray("servers") { mcpServers.forEach { add(JsonPrimitive(it)) } }
    }
    putJsonObject("relay") { put("enabled", relayEnabled) }
    putJsonObject("tasks") {
        taskState?.let { put("thisConversation", it) }
        taskStep?.let { put("step", it) }
        put("otherConversations", otherRuns)
    }
    putJsonObject("plans") { put("thisConversation", plans) }
    updateVersion?.let { putJsonObject("update") { put("available", it) } }
}
