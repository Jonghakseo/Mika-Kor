// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.web

import com.wangzan101.mika.core.screen.uistate.KeyCombo
import com.wangzan101.mika.core.screen.uistate.ActionResult
import com.wangzan101.mika.core.screen.uistate.ScreenPort
import kotlinx.serialization.json.JsonObject
import com.wangzan101.mika.core.screen.uistate.PageDialog

data class TabInfo(val tabId: String, val url: String, val title: String, val current: Boolean)

/**
 * [externalLink]: the page wanted to jump to an app (intent:/custom scheme/app store) and did not jump.
 * [settled]: with DevTools, true when network idle and page quiet were reached after loading, false when still not quiet at the limit; null without DevTools.
 * [netError]: the error code the browser gave when the main document did not open (such as net::ERR_NAME_NOT_RESOLVED); null when it opened.
 * [upgradedFrom]: the original http URL, when plain http was refused and it retried with https.
 * [download]: the URL was actually a file and opening it became a download; its download record.
 */
data class NavResult(
    val tab: TabInfo,
    val loaded: Boolean,
    val httpStatus: Int?,
    val newTab: Boolean,
    val externalLink: ExternalLink?,
    val settled: Boolean? = null,
    val netError: String? = null,
    val upgradedFrom: String? = null,
    val download: DownloadInfo? = null,
    /** The page showed a dialog while loading and it is still waiting for a reply (the load wait stopped when it appeared). */
    val dialog: PageDialog? = null,
)

/**
 * One segment of the full page text; [links] and [images] are (text or description, URL); [nextOffset] is where the next segment starts, null when everything has been read.
 * [quality] is the read quality signals (present when read per [PageRead]); [netError] is the error code the browser gave when opening the URL in a background tab failed.
 */
data class PageText(
    val url: String,
    val title: String,
    val text: String,
    val links: List<Pair<String, String>>,
    val images: List<Pair<String, String>>,
    val truncated: Boolean,
    val nextOffset: Int?,
    val quality: ReadQuality? = null,
    val netError: String? = null,
)

/** [file] is the sandbox path /workspace/downloads/<name>; [status] is done|failed|running. */
data class DownloadInfo(val file: String, val bytes: Long, val mime: String?, val status: String, val error: String?)

/**
 * Result of web_keep_open: when [keep] is true, this page ([tabId], [url], [title], site [host]) stays running in the background after the task ends,
 * for at most [hours] hours; [replaces] is the site of the other page kept at this moment (it will be closed when the task ends), null if none. When [keep] is false, this task's kept page was revoked.
 */
data class KeepOpenResult(
    val keep: Boolean,
    val tabId: String?,
    val url: String?,
    val title: String?,
    val host: String?,
    val hours: Int,
    val replaces: String? = null,
)

/** The current tab is the page the user is looking at themselves in the Mika browser (borrowed): it is never closed with the task anyway, so there is no need to keep it. */
class WebTabIsUsers(val tabId: String) : Exception("tab $tabId is the user's own page")

/** Result of web_site_mode: [host] is the current page's site, [mobile] means the mobile version is now used, [reloaded] means the current page was reloaded in the new version. */
data class SiteModeResult(val host: String, val mobile: Boolean, val reloaded: Boolean)

sealed interface EvalJs {
    /** [json] is the result after redaction and truncation; [fresh]: the tab's reader world was newly created this time, and everything previously kept in state is gone. */
    data class Ok(val json: String, val truncated: Boolean, val fresh: Boolean = false) : EvalJs

    /**
     * [error] is script_error|timeout|read_only (the script tried to change the page)|invalid_selector|blocked_network|blocked_navigation|
     * limit_exceeded|network_error|too_large|navigated (the page changed document)|devtools_unavailable|no_tab_open.
     */
    data class Failed(val error: String, val message: String) : EvalJs
}

/** Conditions for web_wait_for; [wire] is how it is written in the tool arguments. */
enum class WaitKind(val wire: String) {
    TEXT_PRESENT("text_present"), TEXT_ABSENT("text_absent"), NETWORK_IDLE("network_idle"), URL_CONTAINS("url_contains");

    companion object {
        fun of(wire: String): WaitKind? = entries.firstOrNull { it.wire == wire }
    }
}

/** [met]: the condition held within the time limit; [url] is the address at the end. */
data class WaitOutcome(val met: Boolean, val waitedMs: Long, val url: String?)

/** The current tab has no DevTools session (not supported by the system, can't connect): tools that need network records return devtools_unavailable. */
class DevtoolsUnavailable : Exception("devtools unavailable")

/** Web tab: on the same interface as phone screen reading/actions, plus web-only navigation, page reading, tabs, downloads and uploads. */
interface WebPort : ScreenPort {
    suspend fun navigate(url: String, newTab: Boolean): NavResult
    /** [scrollLazy]: scroll through lazy-loaded content once before reading (moves the page); false when the check gathers evidence: read only, no scrolling. */
    suspend fun readPage(maxChars: Int, offset: Int, scrollLazy: Boolean = true): PageText

    /**
     * How web_read_page reads: with quality signals and folded list blocks; when [PageRead.url] is given, it opens it in a temporary background tab, closes it after reading, and does not touch the current tab.
     * When background reads are not supported and url is given, throws [UnsupportedOperationException].
     */
    suspend fun read(req: PageRead): PageText =
        if (req.url == null) readPage(req.maxChars, req.offset, req.lazy) else throw UnsupportedOperationException("background reads are not available")
    /**
     * Read script: runs [script] read-only in the reader world of the current tab's real page (see [ReadScriptProtocol]), limited to [timeoutMs];
     * [args] are the site command's arguments (args in the script). Calls on the same document in the same tab share state.
     * When DevTools can't be used, reports devtools_unavailable without falling back to another approach.
     */
    suspend fun evaluate(script: String, timeoutMs: Long, args: JsonObject? = null): EvalJs
    suspend fun tabs(): List<TabInfo>
    suspend fun switchTab(tabId: String): TabInfo?
    suspend fun closeTab(tabId: String): Boolean
    /** Throws [UnsupportedOperationException] while downloads are not wired in yet; the tool result is downloads_unavailable. */
    suspend fun downloads(): List<DownloadInfo>
    suspend fun upload(ref: String, snapshotId: String, paths: List<String>): ActionResult
    suspend fun historyBack(): ActionResult
    /**
     * Switch the current tab's site to the mobile or desktop version of the web page (desktop by default), remembered per site, and reload the current page.
     * null when no web page is open; throws [UnsupportedOperationException] when not supported.
     */
    suspend fun setSiteMode(mobile: Boolean): SiteModeResult? = throw UnsupportedOperationException("site mode is not available")

    /**
     * Keep the current tab running after the task ends (with [keep] false, revoke this task's kept page). By default all tabs close when the task ends; the kept page stays at most
     * [KeepOpenResult.hours] hours, and only one page is kept globally. null when no web page is open; throws [WebTabIsUsers] when the current tab is the user's own page;
     * throws [UnsupportedOperationException] when not supported.
     */
    suspend fun keepOpen(keep: Boolean, reason: String): KeepOpenResult? = throw UnsupportedOperationException("keeping a page open is not available")

    /** The version the current tab is using now: `mobile` or `desktop`; null when no web page is open or it is unknown. */
    suspend fun siteMode(): String? = null

    /**
     * Runs [code] (an async function body) in an isolated world of the current tab's real page; `mika.*` calls come back to Mika through [bridge]; limited to [timeoutMs].
     * When DevTools can't be used, reports devtools_unavailable without falling back to another approach.
     */
    suspend fun runScript(code: String, timeoutMs: Long, bridge: ScriptBridge): ScriptRun =
        ScriptRun.Failed(DEVTOOLS_UNAVAILABLE, "Page scripts need the page's DevTools connection, which is not available here.")

    // web_interact: actions that need a DevTools session; returns devtools_unavailable when it can't connect, instead of pretending it was done
    suspend fun hover(at: WebPoint): ActionResult = ActionResult.Failed(DEVTOOLS_UNAVAILABLE)
    suspend fun drag(from: WebPoint, to: WebPoint, steps: Int): ActionResult = ActionResult.Failed(DEVTOOLS_UNAVAILABLE)
    /** Select one item in a native dropdown; [option] is the option's display text or value. */
    suspend fun selectOption(ref: String, snapshotId: String, option: String): ActionResult = ActionResult.Failed(DEVTOOLS_UNAVAILABLE)
    /** Answer the page dialog waiting for a reply on the current tab (see [PageDialogs]); [text] only for input dialogs. Reports no_dialog when there is no dialog. */
    suspend fun answerDialog(accept: Boolean, text: String?): ActionResult = ActionResult.Failed(NO_DIALOG)
    /** Press a key combination once on the current focus. */
    suspend fun pressCombo(combo: KeyCombo): ActionResult = ActionResult.Failed(DEVTOOLS_UNAVAILABLE)
    /** XHR/fetch responses recorded on the current tab (without bodies), oldest first. Throws [DevtoolsUnavailable] without DevTools. */
    suspend fun captures(urlContains: String?, method: String?, sinceLastAction: Boolean): List<CapturedResponse> = throw DevtoolsUnavailable()

    /** Get one response, with its body when the body can be fetched (JSON/text, not too large); null if not in the record. Throws [DevtoolsUnavailable] without DevTools. */
    suspend fun capture(id: String): CapturedResponse? = throw DevtoolsUnavailable()

    /** Wait for [kind] to hold, at most [timeoutMs]. Conditions that look at the network throw [DevtoolsUnavailable] without DevTools. */
    suspend fun waitFor(kind: WaitKind, value: String?, timeoutMs: Long): WaitOutcome = throw DevtoolsUnavailable()

}

/** Where web_interact lands: a screen-read ref, or view pixel coordinates. */
sealed interface WebPoint {
    data class Ref(val ref: String, val snapshotId: String) : WebPoint
    data class Xy(val x: Int, val y: Int) : WebPoint
}

const val DEVTOOLS_UNAVAILABLE = "devtools_unavailable"
const val NO_DIALOG = "no_dialog"
/** A page dialog is waiting for a reply: no other action is done; reply first. */
const val DIALOG_OPEN = "dialog_open"

/** The current tab is handed to the user (taken over); methods that do not return ActionResult report with this, and the tool result is handed_over. */
class WebTabHandedOver(val tabId: String) : Exception("tab $tabId is with the user")

/** A page dialog is pending on the current tab (the page is paused): methods that read the page or open URLs report with this, and the tool result is dialog_open. */
class WebDialogOpen(val tabId: String) : Exception("tab $tabId has a page dialog open")

/** The tab's renderer process crashed (or was reclaimed by the system) and the tab is destroyed; methods that do not return ActionResult report with this, and the tool result is tab_crashed. */
class WebTabCrashed(val tabId: String) : Exception("tab $tabId crashed")
