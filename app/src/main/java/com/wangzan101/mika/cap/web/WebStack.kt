// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.web

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import android.content.Context
import com.wangzan101.mika.core.cap.web.WebUrlPolicy
import android.os.SystemClock
import android.util.Log
import androidx.webkit.WebViewAssetLoader
import com.wangzan101.mika.core.run.ResourceScope
import com.wangzan101.mika.takeover.HandoverActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import com.wangzan101.mika.core.workspace.WorkspaceFileGate
import com.wangzan101.mika.core.net.NetProxy
import java.io.File
import com.wangzan101.mika.core.workspace.SandboxTree

/**
 * A task's built-in browser: its own background web display, a pool of tabs, a web port and an isolated script engine.
 * One set per task (in parallel, each current tab is attached to its own display and renders as usual). Created and closed on the main thread.
 */
class WebStack private constructor(
    private val context: Context,
    val taskId: String,
    val host: WebHost,
    val pool: WebTabPool,
    workspace: Workspace?,
    /** Receives the page kept after the task ends; when null no page can be kept (web_keep_open reports unavailable). */
    private val keeper: PageKeeper?,
) {
    /**
     * This conversation's workspace: [dir] is the host directory (work/<conversation>, created if missing, does not require the sandbox to be installed);
     * downloads write into it and uploads read from it, both through [gate] (opened once, verified by handle).
     */
    class Workspace(val dir: File, val gate: WorkspaceFileGate, val tree: SandboxTree)

    // Downloads run in the background; all are cancelled when the task ends, and unfinished ones are marked cancelled with their partial files deleted
    private val transfers = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Downloads and uploads; null when there is no workspace (both report unavailable). */
    val files: WebFiles? = workspace?.let { w ->
        // Getting Cookies has to go through the main thread: with multi-profile support, WebTab.cookieManager() goes through ProfileStore (marked main-thread only),
        // while downloads ask from an interceptor on an IO thread; network transfer and disk writes stay on IO, and only this one query switches to the main thread.
        val cookies: (String) -> String? = { url -> runBlocking(Dispatchers.Main.immediate) { WebTab.cookieManager().getCookie(url) } }
        val downloads = WebDownloads(w.dir, w.gate, w.tree, NetProxy.shared.client(), cookies = cookies, scope = transfers)
        WebFiles(context, w.dir, downloads, w.gate, transfers)
    }

    val screen: WebScreen = WebScreen(pool, taskId, host, SystemClock::uptimeMillis, files, keptNow = keeper?.let { k -> { k.page.value } })

    /** Whom the kept page is recorded under (conversation, run record, the user's own words); taken when the task ends. No page is kept when not given. */
    @Volatile var keepOrigin: (() -> KeptOrigin)? = null

    init {
        files?.let { f -> pool.downloadHandler = { tab, url, ua, cd, mime -> onDownload(f, tab, url, ua, cd, mime) } }
    }

    // Downloads triggered by the page: http(s) is fetched directly, blob: is read by the page script, data: is decoded directly; anything else (such as intent:) is ignored. Files are only saved, never opened.
    // All three first ask for the name the page gives on the link (<a download>): the download listener only carries the name from the response header, and blob:/data: don't even have a response header
    private fun onDownload(f: WebFiles, tab: WebTab, url: String, ua: String, cd: String?, mime: String?) {
        val d = f.downloads
        val pageName: suspend () -> String? = { screen.downloadName(tab, url) }
        when {
            url.startsWith("http://", true) || url.startsWith("https://", true) -> {
                val referer = tab.view.url
                // When we can't connect ourselves because of TLS, the page fetches it with the browser's network stack instead: only for addresses same-origin with the current page
                val viaPage: (suspend (Long) -> Pair<ByteArray, String?>?)? = if (!sameOrigin(url, referer)) null else { max ->
                    (screen.readBlob(tab, url, max) as? PageScript.Blob.Ok)?.let { it.bytes to it.mime }
                }
                d.withPageName(pageName) { name -> d.start(url, ua, cd, mime, referer, name, viaPage) }
            }
            url.startsWith("blob:", true) -> d.withPageName(pageName) { name ->
                d.startFrom(url, cd, mime, name) { max ->
                    when (val b = screen.readBlob(tab, url, max)) {
                        is PageScript.Blob.Ok -> b.bytes to b.mime
                        is PageScript.Blob.Failed -> throw WebDownloads.BlobRefused(b.error)
                    }
                }
            }
            url.startsWith("data:", true) -> d.withPageName(pageName) { name -> d.dataUrl(url, cd, name) }
            else -> Log.i(TAG, "download with an unsupported address ignored")
        }
    }

    /** Whether two URLs are same-origin (same scheme, host and port); false when either is missing. */
    private fun sameOrigin(a: String, b: String?): Boolean {
        fun origin(u: String?) = u?.toHttpUrlOrNull()?.let { "${it.scheme}://${it.host}:${it.port}" }
        val x = origin(a) ?: return false
        return x == origin(b)
    }

    /** The tab currently handed to the user (under takeover); null when there is none. */
    @Volatile private var handedTab: WebTab? = null

    /** The page is in the user's hands at this moment (under takeover). */
    val handedOver: Boolean get() = handedTab != null

    /** Whether this task has a current tab (the current tab is attached to the web display and visible); there is none when pages were only read in temporary background tabs. */
    val hasVisibleTab: Boolean get() = pool.current(taskId) != null

    /** The current tab is the borrowed page the user is looking at (see [borrow]): it isn't on a web display, so the picture-in-picture shows no frames. */
    val onBorrowedTab: Boolean get() = pool.current(taskId)?.let { pool.isExternal(it.id) } == true

    // ---------- Borrowed tabs ----------

    /**
     * Borrows the tab [tab] the user is looking at on the browser page as this task's current tab (see [WebTabPool.attachExternal]); its lifetime still belongs to the original owner.
     * Returns false when it can't be borrowed (closed, crashed). Main thread.
     */
    fun borrow(tab: WebTab): Boolean = pool.attachExternal(taskId, tab).also { if (it) Log.i(TAG, "task $taskId borrowed tab ${tab.id}") }

    /** Returns the borrowed tab [tab] (task ended, or the user's side no longer offers it); leaves it alone if it isn't borrowed. Main thread. */
    fun giveBack(tab: WebTab) {
        if (pool.detachExternal(tab.id)) Log.i(TAG, "task $taskId returned tab ${tab.id}")
    }

    /**
     * The borrowed tab became [next] (the user's page opened or closed a popup window, and another one is now visible): the old one is returned and the new one borrowed;
     * if the old one was the current tab, so is the new one. Main thread.
     */
    fun swapBorrowed(prev: WebTab, next: WebTab) {
        val wasCurrent = pool.current(taskId) === prev
        giveBack(prev)
        if (wasCurrent || pool.current(taskId) == null) borrow(next)
    }

    /**
     * The user closed the browser page holding the lent page, and the tab is handed to this task ([adopt]): the borrow is returned, and the same WebView is accepted into the pool as a regular tab,
     * attached to the web display and running as usual, without losing page state (scroll, forms, single-page app state); it closes with the other tabs when the task ends. Returns false when it can't be accepted (closed, crashed),
     * and the caller destroys it itself. Main thread.
     */
    fun adopt(tab: WebTab): Boolean {
        val wasCurrent = pool.current(taskId) === tab
        giveBack(tab)
        return pool.adopt(taskId, tab, current = wasCurrent).also { if (it) Log.i(TAG, "task $taskId adopted tab ${tab.id}") }
    }

    /**
     * Takeover: locks the current tab and brings it into the takeover UI on the main screen. Returns false when there is no current tab or the UI can't open.
     * [actions] hands the UI buttons to the task (Done, I did it myself, cancel, put aside); [currentKey] is the task's current wait key.
     */
    fun showForTakeover(reason: String, message: String?, waitKey: Int, actions: (WebHandover.Action) -> Unit, currentKey: () -> Int?): Boolean {
        val tab = pool.current(taskId) ?: return false
        pool.lock(tab.id)
        // A borrowed tab is already in front of the user (the browser page): don't move it; lock it and wait for the user to finish there and hand it back
        val shown = if (pool.isExternal(tab.id)) !tab.destroyed
            else WebHandover.show(context, tab, host, reason, message, waitKey, taskId, actions, currentKey)
        if (shown) handedTab = tab else pool.unlock(tab.id)
        // A human verification or access block really stopped the task (it must go to the user): record the task's site as having hit a block
        if (shown && reason in SiteRegistry.CHALLENGE_KINDS) {
            tab.view.url?.takeIf { it.startsWith("http") }?.let(WebUrlPolicy::host)?.let { WebSites.registry(context).challenged(it, reason) }
        }
        return shown
    }

    /** Hand back: ends the takeover UI, puts the tab back in the background and unlocks it; with [loggedIn], records the site as signed in if the page visibly shows signed in. null when not under takeover. */
    fun returnFromTakeover(loggedIn: Boolean): HandoverActivity? {
        val tab = handedTab ?: return null
        handedTab = null
        if (pool.isExternal(tab.id)) {
            pool.unlock(tab.id)
            if (loggedIn && !tab.destroyed) LoginProbe.probe(tab) { host, state -> if (state == LoginState.SignedIn) WebSites.registry(context).markLoggedIn(host) }
            return HandoverActivity(borrowedTouches?.invoke(tab) ?: 0, tab.view.title?.takeIf { it.isNotBlank() })
        }
        val r = WebHandover.end(loggedIn, WebSites.registry(context), tab)
        pool.unlock(tab.id)
        return r
    }

    /** How many times the user touched the borrowed tab (recorded in the result on takeover hand-back); provided by the lending side. */
    @Volatile var borrowedTouches: ((WebTab) -> Int)? = null

    /**
     * Task ended: if still under takeover, take it back first, then close this task's tabs and display. When the model marked a page with web_keep_open, that page together with this display goes to [keeper]
     * and keeps running in the background (the display isn't closed then); if it can't be handed over (that page is closed, crashed), everything closes as usual.
     */
    fun close() {
        runCatching { returnFromTakeover(loggedIn = false) }.onFailure { Log.w(TAG, "takeover not returned cleanly", it) }
        // Take the page to keep out of the pool first, so closing the other tabs doesn't attach another page to the display and push it off
        val kept = runCatching { pool.closeKeeping(taskId, screen.keepMark?.tabId) }.onFailure { Log.w(TAG, "kept page not released", it) }.getOrNull()
        runCatching { pool.close() }
        val handed = kept != null && runCatching { handOff(kept) }.onFailure { Log.w(TAG, "kept page not handed off", it) }.getOrDefault(false)
        if (kept != null && !handed) runCatching { kept.destroy() }
        if (!handed) runCatching { host.close() }
        runCatching { files?.close() }
        transfers.cancel()
    }

    /** Hands the kept page to [keeper]; returns true if accepted. */
    private fun handOff(tab: WebTab): Boolean {
        val k = keeper ?: return false
        val origin = keepOrigin?.invoke() ?: return false
        return k.keep(tab, host, origin) != null
    }

    companion object {
        private const val TAG = "MikaWebStack"

        /** Parallel subtasks each use their own background browser, created only on the first navigation or URL read, and closed when the subtask ends. */
        internal fun childPort(
            context: Context, childId: String, widthPx: Int, heightPx: Int, densityDpi: Int,
            resources: ResourceScope, assetLoaders: List<WebViewAssetLoader> = emptyList(),
        ): LazyWebPort = LazyWebPort {
            resources.acquire(Dispatchers.Main, WebStack::close) {
                create(context, childId, widthPx, heightPx, densityDpi, assetLoaders, keeper = null)
            }.screen
        }

        /** Builds one set; throws when it can't be built (system WebView unavailable, etc.), and the caller then offers only the phone UI. Called on the main thread. */
        fun create(
            context: Context, taskId: String, widthPx: Int, heightPx: Int, densityDpi: Int,
            assetLoaders: List<WebViewAssetLoader> = emptyList(),
            workspace: Workspace? = null,
            keeper: PageKeeper? = WebOwner.of(context).pageKeeper,
        ): WebStack {
            val host = WebHost(context, widthPx, heightPx, densityDpi)
            return try {
                val pool = WebTabPool(context, host, assetLoaders = assetLoaders, registry = WebSites.registry(context))
                WebStack(context.applicationContext, taskId, host, pool, workspace, keeper)
            } catch (e: Exception) {
                host.close()
                throw e
            }
        }
    }
}
