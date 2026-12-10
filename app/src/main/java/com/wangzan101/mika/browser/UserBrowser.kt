// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.browser

import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import android.content.Context
import android.content.Intent
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewDatabase
import com.wangzan101.mika.cap.web.DataUrl
import com.wangzan101.mika.cap.web.LoginProbe
import com.wangzan101.mika.cap.web.LoginState
import com.wangzan101.mika.cap.web.PageScript
import com.wangzan101.mika.cap.web.SiteRegistry
import com.wangzan101.mika.cap.web.WebSites
import com.wangzan101.mika.cap.web.WebTab
import com.wangzan101.mika.core.cap.web.ExternalLink
import com.wangzan101.mika.core.cap.web.WebUrlPolicy
import com.wangzan101.mika.core.screen.uistate.PageDialog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.IdentityHashMap
import java.util.UUID

/**
 * The web page open in the browser screen at this moment. [desktop]: the tab is using the desktop version of the site right now; [loginFor]: this is a "Sign in for Mika", the site to sign in to
 * (opened with the identity Mika uses for tasks, see [BrowserIdentity]); null for normal browsing.
 */
data class BrowserPage(
    val url: String,
    val title: String,
    val progress: Int,
    val loading: Boolean,
    val canBack: Boolean,
    val canForward: Boolean,
    val desktop: Boolean = false,
    val loginFor: String? = null,
)

/** A file chooser opened by a web page in the user's browser; the chosen URIs go only to the tab that made the request. */
class FilePickRequest(val tab: WebTab, val callback: ValueCallback<Array<Uri>>, val params: WebChromeClient.FileChooserParams) {
    val id: String = UUID.randomUUID().toString()
    @Volatile var started = false
}

/** One item in the tab list: [active] is the one being viewed right now. */
data class BrowserTab(val id: String, val title: String, val url: String, val host: String?, val active: Boolean)

/** Fullscreen video: the view given by the page and the callback it asks for. */
class FullscreenVideo(val view: View, val callback: WebChromeClient.CustomViewCallback)

/** A web page wants to open an app and waits for the user to agree: [appName] is null when more than one app can handle it; [store] means the app to install is missing and the app store is opened. Call [UserBrowser.answerAppLink] to answer. */
class AppLinkAsk(val id: Long, val appName: String?, val store: Boolean, internal val intent: Intent)

/** Find in page: whether it is open, the search term, how many matches in total, and which one is current (both counted from 1). */
data class FindState(val active: Boolean = false, val query: String = "", val matches: Int = 0, val index: Int = 0)

/** WebView counts the current match index from 0; the UI counts from 1, and shows 0 when there are no matches. */
internal fun findMatchIndex(active: Int, matches: Int): Int =
    if (matches > 0) (active + 1).coerceIn(1, matches) else 0

/**
 * The browser the user uses directly (sidebar "Browser"): one visible [WebTab], sharing the same web profile (cookies, web storage) as the Agent's tabs.
 * Signing in here means Mika is signed in too when doing tasks. Which version of a site is used is decided by [BrowserIdentity]: normally mobile by default, switchable to desktop per site
 * (recorded in [modes]); during "Sign in for Mika" it is the version Mika uses for tasks. The rules are installed only on this tab (WebDevtools.setModePolicy),
 * and the Agent's tabs are not affected.
 *
 * It is not in any task's tab pool and does not go through the one-time takeover of [com.wangzan101.mika.cap.web.WebHandover]: the Agent's tabs and takeovers go on as usual, without affecting each other.
 * Tabs live in the process: rotation, page recreation, and leaving the browser screen and coming back all keep using the same set of WebViews; they are closed only when the user closes them. When the UI has more than one instance,
 * the browser screen may be shown in several places at once: which place the view is attached to, and which place leaving counts as leaving, see [PageHosts].
 * The WebView's context is a [MutableContextWrapper]: when attached to the UI it switches to that Activity (needed by dropdowns and long-press menus), and switches back to the App when detached.
 * Before a page opens it goes through [WebUrlPolicy.checkNavigable]; visited pages are recorded in [recent]; after a page settles its sign-in state is checked and recorded in the site registry.
 * When the user asks Mika on a page, the page being viewed is lent to that conversation's task as its current web tab (see [loans]): when the page opens or closes a popup the loan follows it,
 * and when the page is closed it is handed to the task to keep using instead of being destroyed; when the user touches the page by hand ([userTouched]) the task borrowing it is told.
 * Call only on the main thread.
 */
class UserBrowser private constructor(private val app: Context) {
    val sites: SiteRegistry = WebSites.registry(app)
    private val dir = File(app.filesDir, "web")
    val recent = RecentPages(dir)
    val favorites = BrowserFavorites(dir)
    val bookmarks = PageBookmarks(dir)
    val looks = SiteLooks(dir)
    /** Downloads of the user's browser: handed to the system download manager, and the list is also asked from the system. */
    val downloads = BrowserDownloads(app, dir)
    /** The search engine used by the start page and the address bar; the user can switch it on the start page or add their own. */
    val searchEngine = SearchEngineStore(dir)
    private val modes = UserSiteModes(dir)
    /** The page being viewed is lent to a task (see [PageLoans]). */
    val loans = PageLoans<WebTab>()
    /** Tab ID: every one is different (a page and the window it pops up may be lent to the same task one after the other). */
    private var tabCount = 0

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val wrapper = MutableContextWrapper(app)
    /** Normal tabs (popup windows are not in it), in opening order. */
    private val openTabs = ArrayList<WebTab>()
    private var tab: WebTab? = null
        set(value) {
            if (field !== value) denyPendingPermissions()
            field = value
        }
    /** A popup window opened by a page (it is also a tab in [openTabs]) → the page that opened it. When the popup closes, return to that page. */
    private val openers = IdentityHashMap<WebTab, WebTab>()
    private val hosts = PageHosts<ViewGroup, Context>()
    /** The "Sign in for Mika" site of each tab; null for normal browsing. */
    private val loginFor = HashMap<WebTab, String?>()
    /** The sign-in probe job of each tab. */
    private val probes = HashMap<WebTab, Runnable>()
    /** The local (blob:, data:) downloads each tab has not finished yet; cancelled together when the tab is closed, replaced or handed to a task. */
    private val localDownloads = IdentityHashMap<WebTab, MutableSet<Job>>()
    /** The page script each tab uses to read blob: and get download names (only the parts downloads need); registered when the tab is created, present from the first page. */
    private val scripts = IdentityHashMap<WebTab, PageScript>()
    /** At most this many local downloads are read at the same time: each can go through up to [PageDownloads.MAX_BYTES] in memory, so they are not all maxed out together. */
    private val localSlots = Semaphore(LOCAL_DOWNLOAD_SLOTS)

    private val _page = MutableStateFlow<BrowserPage?>(null)
    /** Null when no web page is open (the start page is shown). */
    val page: StateFlow<BrowserPage?> = _page.asStateFlow()

    private val _tabs = MutableStateFlow<List<BrowserTab>>(emptyList())
    /** Open normal tabs, in opening order; [BrowserTab.active] is the one being viewed. */
    val tabs: StateFlow<List<BrowserTab>> = _tabs.asStateFlow()

    private val _find = MutableStateFlow(FindState())
    /** State of find in page; when closed, [FindState.active] = false. */
    val find: StateFlow<FindState> = _find.asStateFlow()

    private val _fullscreen = MutableStateFlow<FullscreenVideo?>(null)
    /** The video playing in fullscreen; null when there is none. */
    val fullscreen: StateFlow<FullscreenVideo?> = _fullscreen.asStateFlow()

    private val _dialog = MutableStateFlow<PageDialog?>(null)
    /** A dialog the page popped up, waiting for the user to respond. */
    val dialog: StateFlow<PageDialog?> = _dialog.asStateFlow()

    private val _appLink = MutableStateFlow<AppLinkAsk?>(null)
    /** The app a web page wants to open, waiting for the user to answer; see [AppLinks]. */
    val appLink: StateFlow<AppLinkAsk?> = _appLink.asStateFlow()
    private var appLinkIds = 0L

    private val _notice = MutableStateFlow<String?>(null)
    /** A one-line notice for the user (what was blocked, the page crashed); call [noticeShown] after showing it. */
    val notice: StateFlow<String?> = _notice.asStateFlow()

    private val _filePick = MutableStateFlow<FilePickRequest?>(null)
    /** A web page wants to pick a file, waiting for the UI to bring up the system chooser; call [answerFileChooser] once chosen. */
    val filePick: StateFlow<FilePickRequest?> = _filePick.asStateFlow()

    private val mediaPermissions = BrowserPermissionRequests<PermissionRequest>()
    /** A web page wants the camera, microphone and so on, waiting for the UI to ask the user; call [answerPagePermission] to answer. */
    internal val pagePermission = mediaPermissions.pending

    private val locationPermissions = BrowserPermissionRequests<GeolocationPermissions.Callback>()
    /** A web page wants location, waiting for the UI to ask the user; call [answerGeolocation] to answer. */
    internal val geoPermission = locationPermissions.pending

    /** The system chooser came back: hand the result back to the page; on cancel (empty) hand null. */
    fun answerFileChooser(id: String, uris: List<Uri>?) {
        val r = _filePick.takeFileRequest(id, FilePickRequest::id) ?: return
        r.callback.onReceiveValue(uris?.takeIf { tab === r.tab && it.isNotEmpty() }?.toTypedArray())
    }

    /** The user allows or denies the page's use of the camera or microphone. */
    fun answerPagePermission(id: String, grant: Boolean) {
        val request = mediaPermissions.take(id)?.value ?: return
        if (grant) {
            // Grant only camera and microphone; MIDI and protected media bundled into the request are not let through
            val allowed = request.resources
                .filter { it == PermissionRequest.RESOURCE_AUDIO_CAPTURE || it == PermissionRequest.RESOURCE_VIDEO_CAPTURE }
                .toTypedArray()
            request.grant(allowed)
        } else {
            request.deny()
        }
    }

    /** The user allows or denies the page's use of location. */
    fun answerGeolocation(id: String, grant: Boolean) {
        val r = locationPermissions.take(id) ?: return
        r.value.invoke(r.origin, grant, false)
    }

    private fun answerPendingRequests() {
        _filePick.value?.callback?.onReceiveValue(null)
        _filePick.value = null
        denyPendingPermissions()
    }

    private fun denyPendingPermissions() {
        pagePermission.value?.let { answerPagePermission(it.id, false) }
        geoPermission.value?.let { answerGeolocation(it.id, false) }
    }

    /**
     * Opens the text from the address bar or search box (see [AddressInput]). When it can't be opened, returns the reason to show the user and leaves the current page alone.
     */
    fun submit(input: String): String? {
        val url = AddressInput.resolve(input, searchEngine.choices.value.selected) ?: return null
        return open(url)
    }

    /** Opens a URL during normal browsing; returns the reason when it can't be opened. Links that jump to an app (such as weixin:// typed in the address bar) are handled the same as ones tapped on a page. */
    fun open(url: String): String? {
        WebUrlPolicy.external(url)?.let { appLink(it); return null }
        return load(url, null)
    }

    /** A link that jumps to an app: if an app can handle it, ask the user; if not, open the fallback URL the site gave; if neither, tell the user (see [AppLinks]). */
    private fun appLink(link: ExternalLink) {
        when (val p = AppLinks.plan(app, link)) {
            is AppLinks.Plan.Ask -> _appLink.value = AppLinkAsk(++appLinkIds, p.appName, p.store, p.intent)
            is AppLinks.Plan.Fallback -> load(p.url, null)
            AppLinks.Plan.None -> _notice.value = tr(R.string.browser_app_link_none)
        }
    }

    /** Answers [appLink]: when [open] is true, hand it to the system to open. */
    fun answerAppLink(id: Long, open: Boolean) {
        val ask = _appLink.value?.takeIf { it.id == id } ?: return
        _appLink.value = null
        if (!open) return
        try {
            wrapper.startActivity(Intent(ask.intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Log.w(TAG, "app link failed", e)
            _notice.value = tr(R.string.browser_app_link_none)
        }
    }

    /** Opens a page in a new tab; when [select] is false it stays in the background without switching to it. [login] is as in [load]. Returns the reason when it can't be opened. */
    fun openInNewTab(url: String, select: Boolean, login: String? = null): String? {
        refusal(url)?.let { return it }
        val prev = tab
        newTab()
        val error = load(url, login)
        if (error != null) {
            tab?.let { closeTab(it.id) }
            prev?.let { selectTab(it.id) }
            return error
        }
        if (!select && prev != null) selectTab(prev.id)
        return null
    }

    /**
     * Opens a favorite site: one not signed in yet goes through "Sign in for Mika" and is opened in the version Mika uses for tasks.
     * When a web page is being viewed it opens in a new tab (when Mika asks the user to sign in, the page the user is reading is not replaced); on the start page this empty tab is used.
     */
    fun openFavorite(site: FavoriteSite): String? {
        val url = "https://${site.host}/"
        val login = site.host.takeIf { BrowserIdentity.loginFlow(site) }
        return if (_page.value == null) load(url, login) else openInNewTab(url, select = true, login = login)
    }

    /**
     * Switches the current site to the desktop version ([desktop]) or back to mobile and remembers it for next time; it no longer counts as "Sign in for Mika".
     * Reopens the current page in the new version.
     */
    fun setDesktop(desktop: Boolean) {
        val t = tab ?: return
        val url = currentUrl() ?: return
        val host = WebUrlPolicy.host(url) ?: return
        modes.set(host, desktop)
        loginFor[t] = null
        navigate(t, url)
    }

    /** The site "Sign in for Mika" is signing in to right now; null for normal browsing. Call only on the main thread. */
    fun loginHost(): String? = tab?.let { loginFor[it] }

    /**
     * "Signed in" was tapped during "Sign in for Mika": take a look at the page. If it shows not signed in yet, show a notice; if it shows signed in, or can't tell (trust the user),
     * record this site as signed in and return to the start page. When the page can't be checked because it is still loading and so on, wait [CONFIRM_WAIT_MS] and then treat it as can't tell.
     */
    fun confirmLogin() {
        val t = tab ?: return
        val site = loginFor[t] ?: return
        var done = false
        fun finish(state: LoginState) {
            if (done || t !== tab || t.destroyed) return
            done = true
            if (state == LoginState.SignedOut) {
                _notice.value = tr(R.string.browser_not_logged_in)
                return
            }
            sites.markLoggedIn(site)
            currentUrl()?.let(WebUrlPolicy::host)?.takeIf { it != site && BrowserFavorites.siteKey(it) == BrowserFavorites.siteKey(site) }?.let(sites::markLoggedIn)
            WebTab.cookieManager().flush()
            Log.i(TAG, "browser login confirmed for $site ($state)")
            _notice.value = LOGGED_IN_NOTICE
            closeActiveTab()
        }
        val timeout = Runnable { finish(LoginState.Unknown) }
        main.postDelayed(timeout, CONFIRM_WAIT_MS)
        LoginProbe.probe(t) { _, state ->
            main.post {
                main.removeCallbacks(timeout)
                finish(state)
            }
        }
    }

    private fun load(url: String, login: String?): String? {
        refusal(url)?.let { return it }
        stopFind()
        val t = tab ?: newTopTab()
        loginFor[t] = login
        _page.value = BrowserPage(url, "", 0, true, false, false, desktop = !t.devtools.isMobile(t), loginFor = login)
        navigate(t, url)
        return null
    }

    private fun navigate(t: WebTab, url: String) {
        scope.launch {
            // Same as the Agent's tabs: before navigating, switch the desktop or mobile settings and emulation per this tab's rules (waiting a short while at most)
            t.devtools.beforeLoad(t, url)
            if (!t.destroyed) t.view.loadUrl(url)
        }
    }

    private fun currentUrl(): String? = tab?.view?.url?.takeIf { it.startsWith("http") } ?: _page.value?.url

    fun back() { tab?.view?.takeIf { it.canGoBack() }?.goBack() }
    fun forward() { tab?.view?.takeIf { it.canGoForward() }?.goForward() }
    fun reload() { tab?.view?.reload() }
    fun stop() {
        tab?.view?.stopLoading()
        refresh()
    }

    /**
     * System back key: if the page can go back, go back; if not, and this page is a popup window whose opener page still exists, close it and return to that page. Both cases return true (the back key was consumed).
     * Otherwise returns false and the caller leaves the browser screen with the tabs kept; when [closeTab] is true (this page was opened from a link elsewhere in the App) or it is an empty tab on the start page,
     * the current tab is closed before leaving.
     */
    fun systemBack(closeTab: Boolean): Boolean {
        val v = tab?.view ?: return false
        if (v.canGoBack()) {
            v.goBack()
            return true
        }
        val t = tab!!
        if (openers[t]?.let { it in openTabs } == true) {
            this.closeTab(t.id)
            return true
        }
        if (closeTab || _page.value == null) closeActiveTab()
        return false
    }

    /**
     * The last browser screen left (not a rotation): all tabs are kept to continue later, and the view is detached first; requests waiting for the UI (file picking, permissions) are voided,
     * find in page and fullscreen are closed, and video and audio playing in the kept tabs are paused. The page lent to a task is handed to the task to keep using (as when the user closes it; the task has to attach it to its own web display to go on operating),
     * and once the task accepts it, it is taken away from here; if the task can't accept it, it stays here as before.
     */
    private fun leave() {
        answerPendingRequests()
        stopFind()
        clearFullscreen()
        loans.current?.tab?.let { lent -> if (loans.closing(lent)) takeAway(lent) }
        loans.withdraw()
        // The tabs are kept, the page's sound is not: after leaving the browser screen there is no place in the UI to turn it off (before #1251 the tabs were destroyed too, and the sound stopped with them)
        (listOfNotNull(tab) + openTabs).distinct().forEach { it.pauseMedia() }
        showActive()
        publishTabs()
    }

    /** Tab [t] has been handed to a task: take it away from here (a popup goes back to the page that opened it, a normal tab switches to a neighbouring one). */
    private fun takeAway(t: WebTab) {
        loginFor.remove(t)
        probes.remove(t)?.let(main::removeCallbacks)
        release(t)
        handedOff(t)
        val index = openTabs.indexOf(t)
        if (index < 0) return
        val next = unlink(t, index)
        if (t === tab) tab = next
    }

    /** Removes [t] (at [index]) from the tab list and forgets its popup relations; returns the tab to switch to if it was the page being viewed: the page that opened it, otherwise a neighbouring one. */
    private fun unlink(t: WebTab, index: Int): WebTab? {
        openTabs.removeAt(index)
        val back = openers.remove(t)?.takeIf { it in openTabs }
        openers.entries.removeAll { it.value === t }
        return back ?: openTabs.getOrNull(index) ?: openTabs.lastOrNull()
    }

    /** Opens an empty tab and shows the start page. */
    fun newTab() {
        stopFind()
        clearFullscreen()
        newTopTab()
        _page.value = null
        _dialog.value = null
    }

    /** Switches to tab [id]; does nothing when not found. */
    fun selectTab(id: String) {
        val target = openTabs.firstOrNull { it.id == id } ?: return
        if (target === tab) return
        stopFind()
        exitFullscreen()
        val prev = tab
        if (prev != null && loans.closing(prev)) takeAway(prev)
        tab = target
        showActive()
        publishTabs()
    }

    /** Closes tab [id]; if it is the one being viewed, switches to a neighbouring one, or back to the start page if there is none. */
    fun closeTab(id: String) {
        val t = openTabs.firstOrNull { it.id == id } ?: return
        if (t === tab) denyPendingPermissions()
        // Closing a popup: return to the page that opened it; closing a page that opened popups: the popups stay and become normal tabs
        val next = unlink(t, openTabs.indexOf(t))
        loginFor.remove(t)
        probes.remove(t)?.let(main::removeCallbacks)
        release(t)
        // Only a lent or viewed tab goes through the loan logic; closing a background tab must not void the loan promised for the current page
        val handed = if (t === tab || loans.current?.tab === t) loans.closing(t) else false
        if (!handed) t.destroy() else handedOff(t)
        if (t === tab) {
            stopFind()
            clearFullscreen()
            tab = next
            if (tab == null) {
                _page.value = null
                _dialog.value = null
                wrapper.baseContext = app
            } else {
                showActive()
            }
        }
        publishTabs()
    }

    /** Closes the tab being viewed (a popup returns to the page that opened it). */
    fun closeActiveTab() {
        tab?.let { closeTab(it.id) } ?: run {
            _page.value = null
            publishTabs()
        }
    }

    private fun newTopTab(): WebTab = createTab().also {
        openTabs += it
        tab = it
        loginFor[it] = null
        place()
        publishTabs()
    }

    private fun publishTabs() {
        val active = tab
        _tabs.value = openTabs.map { t ->
            val url = t.view.url?.takeIf { it.startsWith("http") }.orEmpty()
            val title = t.view.title?.takeIf { it.isNotBlank() && it != url } ?: url
            BrowserTab(t.id, title, url, WebUrlPolicy.host(url), t === active)
        }
    }

    /** Attaches the tab being viewed to the UI; a newly opened tab that has not loaded yet goes back to the start page. */
    private fun showActive() {
        val t = tab ?: run {
            _page.value = null
            return
        }
        place()
        val url = t.view.url
        if (url == null || url.isEmpty() || url == "about:blank") _page.value = null else refresh()
        _dialog.value = t.dialogs.current
    }

    // ---------- Find in page ----------

    /** Opens the find-in-page bar. */
    fun startFind() {
        if (tab == null) return
        _find.value = FindState(active = true)
    }

    fun setFindQuery(query: String) {
        val v = tab?.view ?: return
        val q = query.trim()
        if (q.isEmpty()) {
            v.clearMatches()
            _find.value = FindState(active = true)
        } else {
            v.findAllAsync(q)
            _find.value = FindState(active = true, query = query, matches = 0, index = 0)
        }
    }

    fun findNext(forward: Boolean) {
        tab?.view?.findNext(forward)
    }

    fun stopFind() {
        tab?.view?.clearMatches()
        _find.value = FindState()
    }

    // ---------- Fullscreen video ----------

    /** Exits fullscreen and lets the page go back to inline playback. */
    fun exitFullscreen() {
        val f = _fullscreen.value ?: return
        _fullscreen.value = null
        f.callback.onCustomViewHidden()
    }

    private fun clearFullscreen() {
        val f = _fullscreen.value ?: return
        _fullscreen.value = null
        (f.view.parent as? ViewGroup)?.removeView(f.view)
    }

    // ---------- Clear browsing data ----------

    /** Clears the selected browsing data. Site data signs out of all sites, including the ones Mika uses for tasks. */
    fun clearBrowsingData(history: Boolean, siteData: Boolean, cache: Boolean) {
        if (history) recent.clear()
        if (siteData) {
            runCatching {
                WebTab.cookieManager().removeAllCookies(null)
                WebTab.cookieManager().flush()
                WebTab.webStorage().deleteAllData()
                WebViewDatabase.getInstance(app).clearHttpAuthUsernamePassword()
                sites.clear()
            }
            loginFor.keys.forEach { loginFor[it] = null }
            refresh()
        }
        // The cache is shared by the whole web profile: clear it with an open tab if there is one, otherwise (when cleared from the settings screen) open one temporarily
        if (cache) WebSites.clearCache(app, listOfNotNull(tab?.view) + openTabs.map { it.view })
    }

    // A tab handed to a task: no longer belongs here (the task has attached the view to its web display); switch the context back to the App (do not keep the UI)
    private fun handedOff(t: WebTab) {
        wrapper.baseContext = app
        Log.i(TAG, "browser page ${t.id} handed to the task that borrowed it")
    }

    // ---------- Ask Mika on this page ----------

    /** The page being viewed right now (for the note to Mika); null when no web page is open. */
    fun pageInfo(): com.wangzan101.mika.core.agent.AttachedPage.Page? {
        val url = currentUrl()?.takeIf { it.startsWith("http") } ?: return null
        val title = tab?.view?.title?.takeIf { it != url }.orEmpty().ifEmpty { _page.value?.title.orEmpty() }
        return com.wangzan101.mika.core.agent.AttachedPage.Page(url, title)
    }

    /** Reads the text the user selected on the page and passes it to [onText] (null when nothing is selected or it can't be read). */
    fun readSelection(onText: (String?) -> Unit) {
        val t = tab ?: return onText(null)
        t.view.evaluateJavascript(SELECTION_SCRIPT) { raw ->
            val text = runCatching { org.json.JSONArray("[$raw]").optString(0) }.getOrNull()
            onText(text?.takeIf { raw != "null" && it.isNotBlank() })
        }
    }

    /** The user asked on this page; the page is lent to the task that conversation [conversationId] starts next. */
    fun lend(conversationId: String) = loans.offer(conversationId)

    /** The task [runKey] of conversation [conversationId] comes to take the page promised to it when it starts; null if nothing was promised, the page is gone, or it is already lent. */
    fun claim(conversationId: String, runKey: String): PageLoans.Loan<WebTab>? =
        loans.claim(conversationId, runKey, tab?.takeIf { !it.destroyed && !it.crashed })

    /** The user touched the page being viewed by hand (a real touch, not input sent by Mika itself). */
    fun userTouched() {
        tab?.let(loans::touched)
    }

    /** Answers a page dialog. */
    fun answerDialog(accept: Boolean, text: String?) {
        tab?.dialogs?.answer(accept, text)
        _dialog.value = tab?.dialogs?.current
    }

    fun noticeShown() {
        _notice.value = null
    }

    /** The slot one browser screen (on one instance of the UI) uses; pass it to [openHost], [setContainer], [hostStarted], [closeHost]. */
    fun newHost(activity: Context): PageHosts.Host<ViewGroup, Context> = PageHosts.Host(activity)

    /** This place entered the browser page. */
    fun openHost(host: PageHosts.Host<ViewGroup, Context>) {
        hosts.open(host)
        place()
    }

    /** This place came back to the foreground: the web view is attached here. */
    fun hostStarted(host: PageHosts.Host<ViewGroup, Context>) {
        hosts.started(host)
        place()
    }

    /** The container this place keeps for the web page appeared ([container]) or went away (null). */
    fun setContainer(host: PageHosts.Host<ViewGroup, Context>, container: ViewGroup?) {
        val old = host.container
        hosts.setContainer(host, container)
        if (old !== container) old?.removeAllViews()
        place()
    }

    /**
     * This place left the browser screen. When it is the last place and it is not a rotation ([keepPage] is false), it counts as leaving ([leave]: tabs kept, view detached);
     * when it is not the last place the page is left to the other places (the view moves there).
     */
    fun closeHost(host: PageHosts.Host<ViewGroup, Context>, keepPage: Boolean) {
        host.container?.removeAllViews()
        if (hosts.close(host) && !keepPage) leave() else place()
    }

    /**
     * Attaches the web view to the place it should be attached to ([PageHosts.target]) and switches the context to that place's UI; when there is nowhere to attach it, detaches it and switches the context back to the App
     * (so the old UI is not kept).
     */
    private fun place() {
        val v = tab?.view
        val target = hosts.target()
        val container = target?.container
        if (v == null || container == null) {
            v?.let { (it.parent as? ViewGroup)?.removeView(it) }
            wrapper.baseContext = app
            return
        }
        if (v.parent === container) return
        (v.parent as? ViewGroup)?.removeView(v)
        wrapper.baseContext = target.activity
        container.addView(v, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun refusal(url: String): String? {
        WebUrlPolicy.checkNavigable(url) ?: return null
        return if (WebUrlPolicy.external(url) != null) tr(R.string.browser_external_link) else tr(R.string.browser_bad_scheme)
    }

    private fun createTab(): WebTab = WebTab(wrapper, "browser${++tabCount}", OWNER).also { t ->
        t.view.settings.apply {
            builtInZoomControls = true
            displayZoomControls = false
        }
        // The user views and taps by hand: even the desktop version does not fix the zoom, so pinch-to-zoom works
        t.devtools.setHandOperated(t)
        t.devtools.setModePolicy(t) { host ->
            BrowserIdentity.mobile(loginForMika = loginFor[t] != null, agentMobile = t.devtools.agentWantsMobile(host), userDesktop = modes.isDesktop(host))
        }
        t.view.setFindListener { active, matches, _ ->
            if (t === tab) {
                // activeMatchOrdinal counts from 0; the UI counts from 1, and shows 0 when there are 0 matches
                _find.value = _find.value.copy(
                    matches = matches.coerceAtLeast(0),
                    index = findMatchIndex(active, matches),
                )
            }
        }
        t.listener = listener
        scripts[t] = PageScript(t, downloadsOnly = true).also { it.registerDocumentStart() }
    }

    private fun refresh() {
        val t = tab ?: return
        val v = t.view
        val url = v.url?.takeIf { it.isNotEmpty() && it != "about:blank" } ?: _page.value?.url ?: return
        _page.value = BrowserPage(
            url, v.title.orEmpty().takeIf { it != url }.orEmpty(), t.progress, t.loading, v.canGoBack(), v.canGoForward(),
            desktop = !t.devtools.isMobile(t), loginFor = loginFor[t],
        )
    }

    private val listener = object : WebTab.Listener {
        override fun onPageChanged(tab: WebTab) {
            publishTabs()
            val url = tab.view.url
            if (url != null && url.startsWith("http")) tab.view.title?.let { recent.retitle(url, it) }
            if (tab === this@UserBrowser.tab) refresh()
        }

        /** The main document started navigating: the blob:/data: downloads on this page that are not finished reading need not keep reading. */
        override fun onNavigationStarted(tab: WebTab) {
            cancelLocalDownloads(tab)
        }
        override fun onPageFinished(tab: WebTab) {
            publishTabs()
            val url = tab.view.url ?: return
            if (!url.startsWith("http")) return
            recent.add(url, tab.view.title?.takeIf { it != url })
            bookmarks.retitle(url, tab.view.title.orEmpty())
            WebTab.cookieManager().flush()
            readName(tab, url)
            scheduleProbe(tab, 0)
            if (tab === this@UserBrowser.tab) refresh()
        }

        override fun onIcon(tab: WebTab, icon: Bitmap) {
            val host = tab.view.url?.takeIf { it.startsWith("http") }?.let(WebUrlPolicy::host) ?: return
            if (icon.width < MIN_ICON_PX || icon.height < MIN_ICON_PX) return
            val side = minOf(maxOf(icon.width, icon.height), MAX_ICON_PX)
            val scaled = runCatching { Bitmap.createScaledBitmap(icon, side, side, true) }.getOrNull() ?: return
            scope.launch {
                val targets = looks.iconTargets(host)
                val saved = withContext(Dispatchers.IO) {
                    targets.filter { h ->
                        runCatching {
                            val f = looks.iconFile(h)
                            f.parentFile?.mkdirs()
                            f.outputStream().use { scaled.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        }.getOrDefault(false)
                    }
                }
                saved.forEach(looks::iconSaved)
            }
        }

        /** The tab the user is viewing wants to pick a file: let the UI bring up the system chooser. */
        override fun onFileChooser(tab: WebTab, callback: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams): Boolean {
            if (tab !== this@UserBrowser.tab) return false
            val previous = _filePick.value
            _filePick.value = FilePickRequest(tab, callback, params)
            previous?.callback?.onReceiveValue(null)
            return true
        }

        /** The tab the user is viewing wants the camera, microphone and so on: let the UI ask the user. */
        override fun onPermissionRequest(tab: WebTab, request: PermissionRequest): Boolean {
            if (tab !== this@UserBrowser.tab) return false
            // Only accept camera and microphone; MIDI, protected media and the like are denied as before
            if (request.resources.none { it == PermissionRequest.RESOURCE_AUDIO_CAPTURE || it == PermissionRequest.RESOURCE_VIDEO_CAPTURE }) return false
            mediaPermissions.replace(request.origin.toString(), request)?.value?.deny()
            return true
        }

        override fun onPermissionRequestCanceled(tab: WebTab, request: PermissionRequest) {
            pagePermission.value?.takeIf { it.value === request }?.let { mediaPermissions.take(it.id) }
        }

        /** The tab the user is viewing wants location: let the UI ask the user. */
        override fun onGeolocationRequest(tab: WebTab, origin: String?, callback: GeolocationPermissions.Callback): Boolean {
            if (tab !== this@UserBrowser.tab || origin.isNullOrBlank()) return false
            geoPermission.value?.let { answerGeolocation(it.id, false) }
            locationPermissions.replace(origin, callback)
            return true
        }

        override fun onGeolocationPermissionsHidePrompt(tab: WebTab) {
            if (tab === this@UserBrowser.tab) geoPermission.value?.let { locationPermissions.take(it.id) }
        }

        override fun onDialog(tab: WebTab) {
            if (tab === this@UserBrowser.tab) _dialog.value = tab.dialogs.current
        }

        override fun onFullscreen(tab: WebTab, view: View, callback: WebChromeClient.CustomViewCallback): Boolean {
            if (tab !== this@UserBrowser.tab) return false
            clearFullscreen()
            _fullscreen.value = FullscreenVideo(view, callback)
            return true
        }

        override fun onExitFullscreen(tab: WebTab) {
            if (tab === this@UserBrowser.tab) clearFullscreen()
        }

        override fun onExternalLink(tab: WebTab, link: ExternalLink) {
            if (tab !== this@UserBrowser.tab) return
            // The page lent to Mika follows the Agent's rules: no jump (Mika learns of it from lastExternalLink)
            if (loans.current?.tab === tab) _notice.value = tr(R.string.browser_blocked_app_link) else appLink(link)
        }

        /** Downloads triggered by the page itself: http(s) goes to the system download manager (or is downloaded by the app with cookies); blob: is read out by the page; data: is decoded directly. */
        override fun onDownload(tab: WebTab, url: String, userAgent: String, contentDisposition: String?, mime: String?) {
            // Normalize the scheme case before branching: detecting the type, checking cookies and handing to the system download manager all use the same URL
            val target = PageDownloads.normalized(url)
            val kind = PageDownloads.kind(target) ?: run {
                if (tab === this@UserBrowser.tab) _notice.value = tr(R.string.browser_download_failed_start)
                return
            }
            // Register the local read first, then let the coroutine run; it can only be cancelled after registration: so that it doesn't finish right after being recorded and leave a useless record
            val job = if (kind == PageDownloads.Kind.WEB) null else {
                scope.launch(start = CoroutineStart.LAZY) {
                    localSlots.withPermit {
                        val saved = try {
                            localSave(tab, kind, target, contentDisposition, mime)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w(TAG, "download failed", e)
                            PageDownloads.LocalSave(null)
                        }
                        noticeFor(tab, saved)
                    }
                }.also { localDownloads.getOrPut(tab) { mutableSetOf() }.add(it) }
            }
            if (job != null) {
                job.invokeOnCompletion {
                    main.post { settled(tab, job) }
                }
                job.start()
                return
            }
            scope.launch {
                val saved = try {
                    PageDownloads.LocalSave(withContext(Dispatchers.IO) { downloads.enqueue(target, userAgent, contentDisposition, mime) })
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "download failed", e)
                    PageDownloads.LocalSave(null)
                }
                noticeFor(tab, saved)
            }
        }

        override fun onCrashed(tab: WebTab) {
            // Destroy outside the callback
            main.post {
                closeTab(tab.id)
                _notice.value = tr(R.string.browser_crashed)
            }
        }

        /**
         * The page wants to open a new window (target=_blank, window.open): only accepted when the user tapped for it. The new window is a new tab right next to the current page in the tab list, and is switched to;
         * a popup can open further popups. The page that opened it is kept ([openers]): popups like "sign in with a third-party account" have to hand the result back to the page that opened them after signing in,
         * and if that page is gone they stop on a blank screen. When the popup closes itself, or there is nowhere left to go back to in the popup, return to the page that opened it.
         */
        override fun onCreateWindow(tab: WebTab, isUserGesture: Boolean, resultMsg: Message): Boolean {
            if (!isUserGesture || tab !== this@UserBrowser.tab) return false
            val at = openTabs.indexOf(tab)
            if (at < 0) return false
            val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
            stopFind()
            exitFullscreen()
            val popup = createTab()
            transport.webView = popup.view
            resultMsg.sendToTarget()
            (tab.view.parent as? ViewGroup)?.removeView(tab.view)
            openTabs.add(at + 1, popup)
            openers[popup] = tab
            loginFor[popup] = null
            this@UserBrowser.tab = popup
            place()
            // What is lent to the task is the visible one: switch it to the popup window too
            loans.swapped(tab, popup)
            publishTabs()
            return true
        }

        override fun onCloseWindow(tab: WebTab) {
            // Close outside the callback
            main.post { closeTab(tab.id) }
        }
    }

    /**
     * Reads and saves a local (blob:, data:) download; if the tab is closed, changes its main document or is handed to a task meanwhile,
     * when the read comes back and finds the tab voided, nothing is saved (the cancellation was already sent by [cancelLocalDownloads]).
     */
    private suspend fun localSave(
        tab: WebTab, kind: PageDownloads.Kind, url: String, contentDisposition: String?, mime: String?,
    ): PageDownloads.LocalSave = coroutineScope {
        val script = scripts[tab] ?: return@coroutineScope PageDownloads.LocalSave(null)
        // blob: start reading first and get the name at the same time: getting the name does not hold up the read
        val read = if (kind == PageDownloads.Kind.BLOB) async { script.readBlob(url, PageDownloads.MAX_BYTES) } else null
        val pageName = script.downloadName(url)
        if (tab.destroyed || tab.crashed) return@coroutineScope PageDownloads.LocalSave(null).also { read?.cancel() }
        when (kind) {
            PageDownloads.Kind.DATA -> downloads.saveDataUrl(url, contentDisposition, pageName)
            PageDownloads.Kind.BLOB -> when (val r = read!!.await()) {
                is PageScript.Blob.Ok -> downloads.saveBytes(r.bytes, contentDisposition, pageName, r.mime ?: mime)
                is PageScript.Blob.Failed -> PageDownloads.LocalSave(null, tooLarge = r.error == DataUrl.TOO_LARGE)
            }
            PageDownloads.Kind.WEB -> PageDownloads.LocalSave(null)
        }
    }

    /** Notices only appear while the tab that started the download is still being viewed, so that they don't leak onto another tab. */
    private fun noticeFor(tab: WebTab, saved: PageDownloads.LocalSave) {
        if (tab !== this.tab) return
        _notice.value = when {
            saved.name != null -> tr(R.string.browser_download_started, saved.name)
            saved.tooLarge -> tr(R.string.browser_download_too_large)
            else -> tr(R.string.browser_download_failed_start)
        }
    }

    /** After a local download ends (done, failed or cancelled), remove its record under [tab]. */
    private fun settled(tab: WebTab, job: Job) {
        val jobs = localDownloads[tab] ?: return
        jobs -= job
        if (jobs.isEmpty()) localDownloads.remove(tab)
    }

    /** When a tab is closed, changes its main document or is handed to a task: cancel its unfinished local reads, so they don't keep reading in the background for nothing or get saved. */
    private fun cancelLocalDownloads(t: WebTab) {
        localDownloads.remove(t)?.forEach { it.cancel() }
    }

    /** The tab no longer belongs here (closed, handed to a task): cancel local downloads and drop its page script. */
    private fun release(t: WebTab) {
        cancelLocalDownloads(t)
        scripts.remove(t)
    }

    /**
     * Page scripts mostly draw the account area only after loading: wait a moment before checking sign-in state; if still loading or the URL changed, wait again, a few times at most.
     * Sites in the registry are recorded or removed per what is seen; sites not in it are recorded only when seen as signed in (the user signed in to a new site here).
     */
    private fun scheduleProbe(t: WebTab, attempt: Int) {
        probes.remove(t)?.let(main::removeCallbacks)
        val urlThen = t.view.url
        val run = Runnable {
            probes.remove(t)
            if (t.destroyed || (t !in openTabs && t !== tab)) return@Runnable
            if (t.loading || t.view.url != urlThen) {
                if (attempt < PROBE_RETRIES) scheduleProbe(t, attempt + 1)
                return@Runnable
            }
            LoginProbe.probe(t) { host, state ->
                val known = sites.list().any { it.host == host }
                val login = loginFor[t]
                val wasIn = login != null && BrowserFavorites.loggedIn(sites.list(), login)
                when {
                    known -> sites.loginObserved(host, state)
                    state == LoginState.SignedIn -> sites.markLoggedIn(host)
                    else -> Unit
                }
                // During "Sign in for Mika" it saw by itself that sign-in is done: tell the user (the banner collapses with the sign-in state)
                if (login != null && !wasIn && state == LoginState.SignedIn && BrowserFavorites.siteKey(host) == BrowserFavorites.siteKey(login)) {
                    _notice.value = LOGGED_IN_NOTICE
                }
                Log.i(TAG, "browser login probe $host: $state (known=$known)")
            }
        }
        probes[t] = run
        main.postDelayed(run, PROBE_DELAY_MS)
    }

    /** After a page finishes loading, reads the site name (the site name declared by the page, or the title) and records it in [looks]. */
    private fun readName(t: WebTab, url: String) {
        val host = WebUrlPolicy.host(url) ?: return
        if (AddressInput.searchQuery(url, searchEngine.choices.value.all) != null) return
        t.view.evaluateJavascript(SiteNames.SCRIPT) { raw ->
            if (t.destroyed) return@evaluateJavascript
            val (declared, title) = SiteNames.parse(raw) ?: return@evaluateJavascript
            val (name, rank) = SiteNames.pick(declared, title, SiteNames.isHomePage(url)) ?: return@evaluateJavascript
            looks.named(host, name, rank)
        }
    }

    companion object {
        private const val TAG = "MikaUserBrowser"
        /** This tab does not belong to any task. */
        const val OWNER = "user-browser"
        private const val PROBE_DELAY_MS = 1_500L
        private const val PROBE_RETRIES = 3
        private const val CONFIRM_WAIT_MS = 2_500L
        /** How many local downloads are read at the same time (see [localSlots]). */
        private const val LOCAL_DOWNLOAD_SLOTS = 2
        /** Site icons are accepted only at least this large, and stored at most this large (pixels). */
        private const val MIN_ICON_PX = 16
        private const val MAX_ICON_PX = 128
        val LOGGED_IN_NOTICE: String get() = tr(R.string.browser_logged_in)
        /** The text selected on the page (including the selected part inside an input field). */
        private const val SELECTION_SCRIPT = "(function(){var s=window.getSelection();var t=s?String(s):'';" +
            "var a=document.activeElement;if(!t&&a&&typeof a.selectionStart==='number'&&a.type!=='password')" +
            "t=String(a.value||'').substring(a.selectionStart,a.selectionEnd);return t;})()"

        /** The instance already in the process; null when the browser screen has never been opened (does not create one for it). */
        fun existing(): UserBrowser? = instance

        @Volatile private var instance: UserBrowser? = null

        fun of(context: Context): UserBrowser =
            instance ?: synchronized(this) { instance ?: UserBrowser(context.applicationContext).also { instance = it } }
    }
}
