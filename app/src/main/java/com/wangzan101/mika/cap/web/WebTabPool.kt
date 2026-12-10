// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.web

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.util.Log
import android.view.View
import android.webkit.WebView
import android.webkit.WebViewDatabase
import androidx.webkit.WebViewAssetLoader
import com.wangzan101.mika.core.cap.web.TabInfo
import com.wangzan101.mika.core.cap.web.WebUrlPolicy
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.io.Closeable
import com.wangzan101.mika.core.cap.web.ExternalLink as Link
import com.wangzan101.mika.cap.web.cdp.WebDevtools

/** Things that happen in the tab pool: opened, closed (with reason), crashed, blocked app-jump link, reloaded when switched back to after memory reclaim. */
sealed interface PoolEvent {
    data class NewTab(val tabId: String, val taskId: String, val fromPopup: Boolean) : PoolEvent
    /**
     * [reason]: closed for a deliberate close, limit for the least recently used one closed over the limit, task_end for the task ending, page_closed for the page closing its own window (window.close());
     * a borrowed tab ([WebTabPool.attachExternal]) gets returned when handed back, and kept when left in the background at task end ([WebTabPool.release]) (those two tabs are not actually closed).
     */
    data class Closed(val tabId: String, val reason: String) : PoolEvent
    data class Crashed(val tabId: String) : PoolEvent
    data class ExternalLink(val tabId: String, val link: Link) : PoolEvent
    data class Reloaded(val tabId: String) : PoolEvent
}

/**
 * Web tab pool: at most [perTask] tabs per task; all tasks together at most the [budget] limit (one shared across tasks);
 * when over, close this task's least recently used tab, and only if this task has none to close, the least recently used one of another task.
 * At any time only the most recently opened or switched-to tab is attached to [host] and drawn; the rest keep running in the background (their pages see themselves as background tabs).
 * A new window opened by the page gets a new tab in the pool, switched to, only when the user tapped (with a gesture), and can go to any website like a normal tab; when the page closes its own window, that tab is closed.
 * Links that jump to an app are not followed; [PoolEvent.ExternalLink] is sent. Why a tab was closed is kept in [closedReason], and web actions tell the model from it.
 * Renderer process crash: destroy the tab, send [PoolEvent.Crashed], and the next URL open gets a new tab.
 * When system memory is tight, background tabs are closed with only their address kept, and reloaded on switching back; cookies are written to disk when a page finishes loading, a task ends or the app goes to the background, so sign-ins are not lost.
 * Borrowed tab ([attachExternal], the one the user is watching on the browser page): used as the task's current tab but not managed by the pool. It is not attached to [host] (it lives in the user's UI),
 * does not count toward the limit, is not closed to make room or for memory reclaim, and the pool does not handle its events (downloads, popups, sign-in probes are handled by its original owner); closing it or ending the task only hands it back ([detachExternal]), without destroying it.
 *
 * Methods that touch WebViews ([open], [switchTo], [close], [closeAll], [list], [onTrimMemory]) are called on the main thread;
 * [current], [isLive], [crashedTab] can be called from any thread.
 */
class WebTabPool(
    private val context: Context,
    private val host: WebHost,
    private val perTask: Int = 4,
    /** Limit on the total number of tabs shared by all tasks; defaults to the one in the process. */
    private val budget: TabBudget = WebOwner.of(context).tabBudget,
    private val assetLoaders: List<WebViewAssetLoader> = emptyList(),
    private val registry: SiteRegistry? = null,
    /** Entry point to DevTools sessions for tabs in the pool; defaults to the one in the process. */
    private val devtools: WebDevtools = WebDevtools.of(context),
) : WebTab.Listener, Closeable, TabBudget.Member {
    /**
     * [background]: a temporary background tab for reading a page; not the current tab, not in the tab list, not counted toward the limit, closed once read (see [openBackground]).
     * [external]: a borrowed tab (see [attachExternal]), not counted toward the limit, only handed back when closed.
     */
    private class Entry(
        val id: String, val taskId: String, var tab: WebTab?, var url: String?, var title: String, var lastUsed: Long,
        val background: Boolean = false, val external: Boolean = false,
    ) {
        /** A normal tab: counted toward the per-task and global limits, and can be closed to make room. */
        val counted: Boolean get() = !background && !external
    }

    private val entries = LinkedHashMap<String, Entry>()
    private val currentByTask = HashMap<String, String>()
    private val crashedByTask = HashMap<String, String>()
    /** Tabs currently handed to the user (under takeover): the task cannot operate them, and the pool neither closes nor reclaims them. */
    private val locked = HashSet<String>()
    private var counter = 0
    private val main = Handler(Looper.getMainLooper())
    /** Why recently closed tabs were closed (the reason of Closed, crashed for a crash); only the most recent few are kept. */
    private val closedWhy = object : LinkedHashMap<String, String>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > CLOSED_REASONS
    }
    /** Pending sign-in state probes per tab (touched on the main thread). */
    private val loginProbes = HashMap<String, Runnable>()

    private val _events = MutableSharedFlow<PoolEvent>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events: SharedFlow<PoolEvent> = _events.asSharedFlow()

    private val memory = object : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) = this@WebTabPool.onTrimMemory(level)
        override fun onConfigurationChanged(newConfig: Configuration) {}
        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = this@WebTabPool.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
    }

    init {
        context.applicationContext.registerComponentCallbacks(memory)
        budget.join(this)
    }

    /** Open a new tab in the task and switch to it; when [url] is not empty, start loading (without waiting for it to finish). */
    fun open(taskId: String, url: String?): WebTab {
        checkMain()
        makeRoom(taskId, keep = null)
        val tab = create(taskId)
        url?.let { u ->
            val refused = WebUrlPolicy.checkNavigable(u)
            if (refused == null) tab.view.loadUrl(u) else Log.w(TAG, "refused to open a non-web address: $refused")
        }
        emit(PoolEvent.NewTab(tab.id, taskId, fromPopup = false))
        return tab
    }

    /**
     * Open a temporary background tab for reading a page: not switched to, not attached to the host (nobody lays it out, so it is measured once at [width]×[height] to give the page a viewport),
     * not shown in [list], not counted toward the per-task and global tab limits (the caller limits how many exist at once), and never closed to make room or for memory reclaim. Call [close] when done.
     */
    fun openBackground(taskId: String, width: Int, height: Int): WebTab {
        checkMain()
        val id = synchronized(this) { "t${++counter}" }
        val tab = newTab(id, taskId)
        synchronized(this) { entries[id] = Entry(id, taskId, tab, null, "", budget.tick(), background = true) }
        val w = View.MeasureSpec.makeMeasureSpec(width.coerceAtLeast(1), View.MeasureSpec.EXACTLY)
        val h = View.MeasureSpec.makeMeasureSpec(height.coerceAtLeast(1), View.MeasureSpec.EXACTLY)
        tab.view.measure(w, h)
        tab.view.layout(0, 0, width, height)
        return tab
    }

    @Synchronized
    fun current(taskId: String): WebTab? = currentByTask[taskId]?.let { entries[it]?.tab }

    /**
     * Lend a tab the pool does not manage (the one the user is watching on the browser page) to task [taskId] as its current tab: web tools then read it and operate on it
     * just like a pool tab. It is not attached to [host], not counted toward the limit, and its listener is not taken over; if the same tab is already borrowed, just switch to it.
     * Closed or crashed tabs, or ones whose ID clashes with a pool tab, cannot be borrowed and return false. Main thread.
     */
    fun attachExternal(taskId: String, tab: WebTab): Boolean {
        checkMain()
        if (tab.destroyed || tab.crashed) return false
        val entry = synchronized(this) {
            val existing = entries[tab.id]
            if (existing != null && (!existing.external || existing.tab !== tab || existing.taskId != taskId)) return false
            existing ?: Entry(tab.id, taskId, tab, tab.view.url, tab.view.title.orEmpty(), 0, external = true).also {
                entries[tab.id] = it
                crashedByTask.remove(taskId)
            }
        }
        makeCurrent(entry)
        emit(PoolEvent.NewTab(tab.id, taskId, fromPopup = false))
        return true
    }

    /**
     * Hand back the borrowed tab [tabId]: remove it from the pool without destroying it or touching its view; if it is the current tab, switch to this task's other most recently used tab (or none if there is none).
     * Returns false if it is not borrowed. Main thread.
     */
    fun detachExternal(tabId: String): Boolean {
        checkMain()
        if (synchronized(this) { entries[tabId]?.external != true }) return false
        remove(tabId, PoolEvent.Closed(tabId, "returned"), force = true)
        return true
    }

    /**
     * Accept a tab [tab] the pool did not manage as a normal tab of task [taskId] (the browser page that lent the page was closed, and the page is handed to the task to keep using):
     * its events are handled, it counts toward the limit, it can be closed to make room, and it is closed with the others at task end. With [current], or when the task has no current tab yet, switch to it and attach it to the host; otherwise it stays in the background.
     * Closed, crashed, or already-in-pool IDs cannot be accepted and return false. Main thread.
     */
    fun adopt(taskId: String, tab: WebTab, current: Boolean): Boolean {
        checkMain()
        if (tab.destroyed || tab.crashed || synchronized(this) { entries.containsKey(tab.id) }) return false
        makeRoom(taskId, keep = null)
        (tab.view.parent as? android.view.ViewGroup)?.removeView(tab.view)
        tab.ownerTaskId = taskId
        tab.listener = this
        val entry = Entry(tab.id, taskId, tab, tab.view.url, tab.view.title.orEmpty(), budget.tick())
        val makeIt = synchronized(this) {
            entries[tab.id] = entry
            current || currentByTask[taskId] == null
        }
        if (makeIt) makeCurrent(entry)
        emit(PoolEvent.NewTab(tab.id, taskId, fromPopup = false))
        return true
    }

    /**
     * At task end, hand over tab [tabId] that should stay (see [PageKeeper]): remove it from the pool, without destroying it, detaching it from the host, or attaching another tab
     * (if it is the current tab, the task then has no current tab); after that its events are not handled, it does not count toward the limit and is not closed with the task. Sends Closed(kept).
     * Borrowed, temporary background, memory-reclaimed, crashed or nonexistent tabs cannot be handed over and return null. Main thread.
     */
    fun release(tabId: String): WebTab? {
        checkMain()
        val tab = synchronized(this) {
            val e = entries[tabId]?.takeIf { it.counted } ?: return null
            val t = e.tab?.takeIf { !it.destroyed && !it.crashed } ?: return null
            entries.remove(tabId)
            locked -= tabId
            if (currentByTask[e.taskId] == tabId) currentByTask.remove(e.taskId)
            t
        }
        loginProbes.remove(tabId)?.let(main::removeCallbacks)
        tab.listener = null
        emit(PoolEvent.Closed(tabId, "kept"))
        return tab
    }

    /** [tabId] is a borrowed tab (see [attachExternal]). */
    @Synchronized
    fun isExternal(tabId: String): Boolean = entries[tabId]?.external == true

    /** Why tab [tabId] was last closed (see the reason of [PoolEvent.Closed], crashed for a crash); null when not recorded. */
    @Synchronized
    fun closedReason(tabId: String): String? = closedWhy[tabId]

    @Synchronized
    fun isLive(tabId: String): Boolean = entries[tabId]?.tab != null

    /** Takeover starts: lock the tab until [unlock]. */
    @Synchronized
    fun lock(tabId: String) {
        locked += tabId
    }

    @Synchronized
    fun unlock(tabId: String) {
        locked -= tabId
    }

    @Synchronized
    fun isLocked(tabId: String): Boolean = tabId in locked

    /** The tab of this task that crashed most recently, with no new tab opened since; null if none. */
    @Synchronized
    fun crashedTab(taskId: String): String? = crashedByTask[taskId]

    /** Switch to one of this task's tabs; null if it is not this task's or does not exist. A memory-reclaimed tab is reloaded and [PoolEvent.Reloaded] is sent. */
    fun switchTo(taskId: String, tabId: String): WebTab? {
        checkMain()
        val entry = synchronized(this) { entries[tabId]?.takeIf { it.taskId == taskId } } ?: return null
        var reloaded = false
        val tab = entry.tab ?: newTab(entry.id, taskId).also { t ->
            synchronized(this) { entry.tab = t }
            entry.url?.let { t.view.loadUrl(it) }
            reloaded = true
        }
        makeCurrent(entry)
        if (reloaded) emit(PoolEvent.Reloaded(tabId))
        return tab
    }

    /** Close a tab (of any task). A task closing its own tab uses close(taskId, tabId). */
    fun close(tabId: String) = remove(tabId, PoolEvent.Closed(tabId, "closed"))

    /** A task closes its own tab; returns false and does not close if it is not this task's, does not exist, or is currently handed to the user. */
    fun close(taskId: String, tabId: String): Boolean {
        checkMain()
        if (synchronized(this) { entries[tabId]?.taskId != taskId || tabId in locked }) return false
        close(tabId)
        return true
    }

    /** Sign out of a website: expire its cookies, clear its web storage, remove it from the site registry (best effort, see [WebLogin]). Returns the number of expired cookies. */
    fun clearSiteData(host: String): Int {
        checkMain()
        return WebLogin(WebTab.cookieManager(), WebTab.webStorage(), registry).logout(host)
    }

    /** Sign out of everything and clear web data. Open tabs are not closed, but they no longer have a sign-in state. */
    fun clearAll() {
        checkMain()
        val views = synchronized(this) { entries.values.mapNotNull { it.tab?.view } }
        WebLogin(WebTab.cookieManager(), WebTab.webStorage(), registry).logoutAll(views, WebViewDatabase.getInstance(context))
    }

    /** Task end: close all tabs it opened (borrowed ones are handed back), and write cookies to disk (the sign-in state is not lost when tabs close). */
    fun closeAll(taskId: String) {
        checkMain()
        val ids = synchronized(this) { entries.values.filter { it.taskId == taskId }.map { it.id } }
        ids.forEach { remove(it, PoolEvent.Closed(it, if (isExternal(it)) "returned" else "task_end"), force = isExternal(it)) }
        synchronized(this) { crashedByTask.remove(taskId) }
        flushCookies()
    }

    /**
     * Task [taskId] ends and page [keep] should stay: first hand it over ([release]), then close this task's other tabs ([closeAll]).
     * The caller keeps managing the handed-over tab; null when [keep] is null or cannot be handed over (all closed as usual). Main thread.
     */
    fun closeKeeping(taskId: String, keep: String?): WebTab? {
        checkMain()
        val tab = keep?.takeIf { synchronized(this) { entries[it]?.taskId == taskId } }?.let(::release)
        closeAll(taskId)
        return tab
    }

    /** This task's tabs, in opening order. */
    fun list(taskId: String): List<TabInfo> {
        checkMain()
        val (rows, cur) = synchronized(this) { entries.values.filter { it.taskId == taskId && !it.background } to currentByTask[taskId] }
        return rows.map { e ->
            val live = e.tab
            TabInfo(e.id, live?.view?.url ?: e.url.orEmpty(), live?.view?.title ?: e.title, e.id == cur)
        }
    }

    /**
     * When memory is tight (RUNNING_LOW or above, or asked to free memory while in the background), close every task's non-current tabs, keeping only the address;
     * when the app goes to the background (UI_HIDDEN), write cookies to disk.
     */
    fun onTrimMemory(level: Int) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { onTrimMemory(level) }
            return
        }
        @Suppress("DEPRECATION")
        val pressure = level in ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW until ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) flushCookies()
        if (!pressure) return
        val victims = synchronized(this) {
            entries.values.filter { it.tab != null && it.counted && currentByTask[it.taskId] != it.id && it.id !in locked }
        }
        for (e in victims) {
            val tab = e.tab ?: continue
            e.url = tab.view.url ?: e.url
            e.title = tab.view.title ?: e.title
            synchronized(this) { e.tab = null }
            tab.destroy()
            Log.i(TAG, "tab ${e.id} released under memory pressure (level $level)")
        }
    }

    /** Close all tasks' tabs and stop receiving system memory callbacks. */
    override fun close() {
        checkMain()
        val tasks = synchronized(this) { entries.values.map { it.taskId }.toSet() }
        tasks.forEach(::closeAll)
        budget.leave(this)
        context.applicationContext.unregisterComponentCallbacks(memory)
    }

    // ---------- Global limit ----------

    @Synchronized
    override fun tabCount(): Int = entries.values.count { it.counted }

    @Synchronized
    override fun oldestSpare(except: String?): Pair<String, Long>? =
        entries.values.filter { it.id != except && it.counted && it.id !in locked }.minByOrNull { it.lastUsed }?.let { it.id to it.lastUsed }

    override fun evictForBudget(tabId: String) = remove(tabId, PoolEvent.Closed(tabId, "limit"))

    // ---------- Tab events ----------

    override fun onPageFinished(tab: WebTab) {
        val url = tab.view.url
        synchronized(this) {
            entries[tab.id]?.let {
                it.url = url
                it.title = tab.view.title.orEmpty()
            }
        }
        url?.let { u -> WebUrlPolicy.host(u)?.takeIf { u.startsWith("http") }?.let { registry?.visited(it) } }
        flushCookies()
        scheduleLoginProbe(tab, 0)
    }

    /**
     * Page scripts usually draw the account area only after loading finishes: check the sign-in state once the page settles, so the registry follows the page's real state.
     * Another load (redirect) restarts the timer; only tabs the task is using and that are attached to the host are checked; if the address is still changing or still loading, wait again, a few times at most. Main thread.
     */
    private fun scheduleLoginProbe(tab: WebTab, attempt: Int) {
        val r = registry ?: return
        loginProbes.remove(tab.id)?.let(main::removeCallbacks)
        val urlThen = tab.view.url
        val run = Runnable {
            loginProbes.remove(tab.id)
            if (tab.destroyed) return@Runnable
            val current = synchronized(this) { currentByTask[tab.ownerTaskId] == tab.id }
            if (!current || !tab.view.isAttachedToWindow) return@Runnable
            if (tab.loading || tab.view.url != urlThen) {
                if (attempt < LOGIN_PROBE_RETRIES) scheduleLoginProbe(tab, attempt + 1)
                return@Runnable
            }
            LoginProbe.probe(tab) { host, state -> r.loginObserved(host, state) }
        }
        loginProbes[tab.id] = run
        main.postDelayed(run, LOGIN_PROBE_DELAY_MS)
    }

    override fun onCrashed(tab: WebTab) {
        // Destroy outside the callback; do not call destroy inside the WebView's own callback stack
        main.post {
            // A crashed temporary background tab does not count as the task's tab crashing: the page-reading side reports it itself
            synchronized(this) { if (entries[tab.id]?.background != true) crashedByTask[tab.ownerTaskId] = tab.id }
            remove(tab.id, PoolEvent.Crashed(tab.id), force = true)
        }
    }

    /** Downloads triggered by a page go to this (the task routes them to the workspace); ignored when null. Called on the main thread: (tab, URL, UA, Content-Disposition, type). */
    var downloadHandler: ((WebTab, String, String, String?, String?) -> Unit)? = null

    override fun onDownload(tab: WebTab, url: String, userAgent: String, contentDisposition: String?, mime: String?) {
        val h = downloadHandler
        if (h == null) Log.i(TAG, "download ignored on tab ${tab.id}") else h(tab, url, userAgent, contentDisposition, mime)
    }

    override fun onExternalLink(tab: WebTab, link: Link) {
        emit(PoolEvent.ExternalLink(tab.id, link))
    }

    override fun onCreateWindow(tab: WebTab, isUserGesture: Boolean, resultMsg: Message): Boolean {
        // Popups without a user action are never opened
        if (!isUserGesture) return false
        val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
        makeRoom(tab.ownerTaskId, keep = tab.id)
        val popup = create(tab.ownerTaskId)
        transport.webView = popup.view
        resultMsg.sendToTarget()
        emit(PoolEvent.NewTab(popup.id, tab.ownerTaskId, fromPopup = true))
        return true
    }

    override fun onCloseWindow(tab: WebTab) {
        // Close outside the callback; a borrowed tab is managed by its original owner
        main.post { if (synchronized(this) { entries[tab.id]?.let { it.tab === tab && !it.external } == true }) remove(tab.id, PoolEvent.Closed(tab.id, "page_closed")) }
    }

    // ---------- Internals ----------

    private fun create(taskId: String): WebTab {
        val id = synchronized(this) { "t${++counter}" }
        val tab = newTab(id, taskId)
        val entry = Entry(id, taskId, tab, null, "", 0)
        synchronized(this) {
            entries[id] = entry
            crashedByTask.remove(taskId)
        }
        makeCurrent(entry)
        return tab
    }

    private fun newTab(id: String, taskId: String) = WebTab(context, id, taskId, assetLoaders, devtools).also { it.listener = this }

    private fun makeCurrent(entry: Entry) {
        synchronized(this) {
            currentByTask[entry.taskId] = entry.id
            entry.lastUsed = budget.tick()
        }
        // A borrowed tab stays in the user's UI; the tab already attached to the host stays there just the same (running in the background as usual)
        if (!entry.external) entry.tab?.let { host.attach(it) }
    }

    /**
     * Make room for one tab in this task: if this task is full, close its least recently used tab; if all tasks together are full, close this task's first, and if none, the least recently used one elsewhere.
     * [keep] and locked (under takeover) tabs are not closed but still count. If there is really nothing to close, close nothing (better slightly over the limit than touching a page in the user's hands).
     */
    private fun makeRoom(taskId: String, keep: String?) {
        while (true) {
            val (own, perTaskFull) = synchronized(this) {
                val all = entries.values.filter { it.taskId == taskId && it.counted }
                all.filter { it.id != keep && it.id !in locked }.minByOrNull { it.lastUsed } to (all.size >= perTask)
            }
            when {
                perTaskFull && own != null -> remove(own.id, PoolEvent.Closed(own.id, "limit"))
                budget.full() && own != null -> remove(own.id, PoolEvent.Closed(own.id, "limit"))
                budget.full() -> if (!budget.evictOldest(except = keep)) return
                else -> return
            }
        }
    }

    /** Close a tab; one under takeover (locked) is not closed unless [force] (the renderer process is gone, or a borrowed tab is handed back). A borrowed tab is only removed, not destroyed. */
    private fun remove(tabId: String, event: PoolEvent, force: Boolean = false) {
        checkMain()
        val (entry, next) = synchronized(this) {
            if (tabId in locked && !force) {
                Log.i(TAG, "tab $tabId is with the user, not closed")
                return
            }
            locked -= tabId
            val e = entries.remove(tabId) ?: return
            when (event) {
                is PoolEvent.Closed -> closedWhy[tabId] = event.reason
                is PoolEvent.Crashed -> closedWhy[tabId] = "crashed"
                else -> {}
            }
            var nextEntry: Entry? = null
            if (currentByTask[e.taskId] == tabId) {
                nextEntry = entries.values.filter { it.taskId == e.taskId && !it.background }.maxByOrNull { it.lastUsed }
                if (nextEntry == null) currentByTask.remove(e.taskId) else currentByTask[e.taskId] = nextEntry.id
            }
            e to nextEntry
        }
        if (!entry.external) entry.tab?.let {
            host.detach(it.view)
            it.destroy()
        }
        next?.let { n ->
            // If the next current tab was memory-reclaimed, reload it when the task switches to it; a borrowed tab stays with the user
            if (!n.external) n.tab?.let { host.attach(it) }
        }
        emit(event)
    }

    private fun flushCookies() {
        runCatching { WebTab.cookieManager().flush() }
    }

    private fun emit(e: PoolEvent) {
        _events.tryEmit(e)
    }

    private fun checkMain() = check(Looper.myLooper() == Looper.getMainLooper()) { "WebTabPool must be used on the main thread" }

    private companion object {
        const val TAG = "MikaWebTabPool"
        const val LOGIN_PROBE_DELAY_MS = 1_500L
        const val LOGIN_PROBE_RETRIES = 3
        const val CLOSED_REASONS = 32
    }
}
