// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.web

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.http.SslError
import android.os.Message
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.net.Uri
import android.webkit.GeolocationPermissions
import android.webkit.HttpAuthHandler
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.ValueCallback
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.wangzan101.mika.core.cap.web.DialogReply
import com.wangzan101.mika.core.cap.web.ExternalLink
import com.wangzan101.mika.core.cap.web.PageDialogs
import com.wangzan101.mika.core.screen.uistate.PageDialog
import com.wangzan101.mika.core.cap.web.WebUrlPolicy
import com.wangzan101.mika.cap.web.cdp.WebDevtools
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One web tab: a WebView plus its loading state. Opens the desktop version of web pages by default; can switch back to the phone version per site (see [WebDevtools]).
 * Must be created on the main thread; [assetLoaders] are only for web pages bundled with the App such as local fixtures (one per domain).
 * When the system supports multiple profiles, a separate web profile named mika is used (Cookies and storage kept apart from other WebViews on the system).
 * The page's permission requests (location, camera, microphone, MIDI, protected media) are silently denied by default; for tabs the user looks at themselves, the UI asks the user.
 * App-jump links don't jump; downloads are not accepted for now.
 * Page dialogs (alert/confirm/prompt, leave-page confirmation) don't show system dialogs; they are recorded in [dialogs] waiting for the Agent (or the browser page the user uses) to reply.
 */
@SuppressLint("SetJavaScriptEnabled")
class WebTab(
    context: Context,
    val id: String,
    ownerTaskId: String,
    private val assetLoaders: List<WebViewAssetLoader> = emptyList(),
    /** DevTools session entry point for this tab; by default the process's single one. */
    val devtools: WebDevtools = WebDevtools.of(context),
) {
    /** The tab pool receives what happens on tabs. All callbacks are on the main thread. */
    interface Listener {
        fun onPageFinished(tab: WebTab) {}
        fun onCrashed(tab: WebTab) {}
        fun onExternalLink(tab: WebTab, link: ExternalLink) {}
        /** The page wants to open a new window; returning true means it was taken (the new tab's WebView is handed to [resultMsg]). */
        fun onCreateWindow(tab: WebTab, isUserGesture: Boolean, resultMsg: Message): Boolean = false
        /** The page wants to close its own window (window.close()). */
        fun onCloseWindow(tab: WebTab) {}
        /** The page triggered a download (only saved, never opened or installed). */
        fun onDownload(tab: WebTab, url: String, userAgent: String, contentDisposition: String?, mime: String?) {}
        /** The page URL, title or loading progress changed (for visible tabs to refresh the address bar and progress bar). */
        fun onPageChanged(tab: WebTab) {}
        /** The main document starts switching to a new page (not just a URL change or in-page jump). */
        fun onNavigationStarted(tab: WebTab) {}
        /** The page showed a dialog, recorded in [dialogs] waiting for a reply. */
        fun onDialog(tab: WebTab) {}
        /** Received the site icon of the current page. */
        fun onIcon(tab: WebTab, icon: Bitmap) {}
        /** A tab the user looks at themselves wants to pick a file: the UI shows the system picker, and [callback] receives the chosen files (null on cancel). Returning true means it was taken. */
        fun onFileChooser(tab: WebTab, callback: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams): Boolean = false
        /** A tab the user looks at themselves wants the camera, microphone, etc.: the UI asks the user, and [request] is approved or denied by the UI. Returning true means it was taken. */
        fun onPermissionRequest(tab: WebTab, request: PermissionRequest): Boolean = false
        fun onPermissionRequestCanceled(tab: WebTab, request: PermissionRequest) {}
        /** A tab the user is viewing wants the location: the UI asks the user, and the UI answers [callback]. Returns true to take it on. */
        fun onGeolocationRequest(tab: WebTab, origin: String?, callback: GeolocationPermissions.Callback): Boolean = false
        fun onGeolocationPermissionsHidePrompt(tab: WebTab) {}
        /** The page wants to play video full screen: the UI lays [view] over the whole screen and keeps the callback, handing it to the caller on exit. Returns true to take it on. */
        fun onFullscreen(tab: WebTab, view: View, callback: WebChromeClient.CustomViewCallback): Boolean = false
        /** The page wants to leave full screen. */
        fun onExitFullscreen(tab: WebTab) {}
    }

    /**
     * Files that web_upload has placed here for the page's file chooser (content:// addresses of workspace files);
     * taken once when the chooser opens. With no pending files the chooser is cancelled right away. Read and written on the main thread only.
     */
    var pendingUpload: List<Uri>? = null

    /** How many times the page opened a chooser while there were no pending files (so it was cancelled). */
    var choosersRefused: Int = 0
        private set

    /** Which task this tab belongs to (a user's own browser page uses its own ID); changed to that task when the user closes a page lent to a task and the task accepts it. */
    var ownerTaskId: String = ownerTaskId
        internal set

    val view: WebView = WebView(context)

    /** Page dialogs on this tab that are waiting for an answer. */
    val dialogs = PageDialogs()

    var listener: Listener? = null

    /** Proxy authentication retry allowance for the current main document (touched on the main thread only). */
    private val proxyAuth = WebProxyAuth()

    /** Whether the main document is loading. Read and written on the main thread only. */
    var loading: Boolean = false
        private set

    /** Load progress of the main document (0–100). Read and written on the main thread only. */
    var progress: Int = 0
        private set

    /** Whether the last [load] waited until loading finished (error pages included); false on timeout. */
    var lastLoadFinished: Boolean = false
        private set

    /** HTTP error status of the last main document (4xx/5xx); null when unavailable or when there was no error. */
    var httpErrorStatus: Int? = null
        private set

    /** Error code the browser gave the last time the main document failed to open (such as net::ERR_NAME_NOT_RESOLVED); null when it opened or there was no error. */
    var mainFrameError: String? = null
        private set

    /** During the last [load] the page turned into a download (the main document is a file). */
    var loadBecameDownload: Boolean = false
        private set

    /** The last blocked link that would jump to an app; cleared when [load] starts. */
    var lastExternalLink: ExternalLink? = null
        private set

    /** true after [destroy]. */
    @Volatile var destroyed: Boolean = false
        private set

    /** true after the renderer process crashed or was reclaimed by the system; the tab can no longer be used and the upper layer reopens it. */
    @Volatile var crashed: Boolean = false
        private set

    /** The renderer process did not crash by itself; the system reclaimed it to free memory ([crashed] is true as well). */
    @Volatile var reclaimed: Boolean = false
        private set

    private var pending: CompletableDeferred<Boolean>? = null
    // After starting a new load, onPageFinished counts only after that load's own onPageStarted; a late finish callback from the previous navigation does not count
    private var armed = false
    private var mainFrameFailed = false
    private var mainUrl: String? = null

    init {
        // The profile must be set before the WebView does anything else
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            ProfileStore.getInstance().getOrCreateProfile(PROFILE)
            WebViewCompat.setProfile(view, PROFILE)
        }
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            safeBrowsingEnabled = true
            @Suppress("DEPRECATION")
            saveFormData = false
            setGeolocationEnabled(false)
            // New windows go to the tab pool via onCreateWindow; scripts cannot open windows on their own without a user action
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = false
        }
        devtools.prepare(this, context)
        // Third-party cookies are off (decided); if a site really needs them later, decide that separately
        cookieManager().setAcceptThirdPartyCookies(view, false)
        view.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(v: WebView, request: WebResourceRequest): WebResourceResponse? =
                assetLoaders.firstNotNullOfOrNull { it.shouldInterceptRequest(request.url) }

            override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest): Boolean {
                val url = request.url.toString()
                // Links that jump to an app (intent:, custom schemes, app stores) are not followed; only main-document ones are reported to the tab pool (in subframes they are blocked silently)
                WebUrlPolicy.external(url)?.let { link ->
                    if (request.isForMainFrame) {
                        lastExternalLink = link
                        listener?.onExternalLink(this@WebTab, link)
                    }
                    return true
                }
                return false
            }

            override fun onPageStarted(v: WebView, url: String?, favicon: Bitmap?) {
                proxyAuth.onPageStarted()
                loading = true
                armed = true
                mainFrameFailed = false
                mainFrameError = null
                httpErrorStatus = null
                mainUrl = url
                devtools.onPageStarted(this@WebTab, url)
                listener?.onNavigationStarted(this@WebTab)
                listener?.onPageChanged(this@WebTab)
            }

            override fun doUpdateVisitedHistory(v: WebView, url: String?, isReload: Boolean) {
                listener?.onPageChanged(this@WebTab)
            }

            override fun onPageFinished(v: WebView, url: String?) {
                if (!armed) return
                loading = false
                finish(!mainFrameFailed)
                listener?.onPageFinished(this@WebTab)
            }

            override fun onReceivedError(v: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) {
                    mainFrameFailed = true
                    mainFrameError = error.description?.toString()?.takeIf { it.isNotBlank() } ?: "net::error ${error.errorCode}"
                }
            }

            override fun onReceivedHttpError(v: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (request.isForMainFrame) {
                    httpErrorStatus = response.statusCode
                    mainFrameFailed = true
                }
            }

            // The network proxy asks for a username and password: answer only the HTTP proxy in Settings › Network proxy, and stop answering if it keeps asking after a few answers (wrong credentials);
            // a website's own sign-in box is not filled in here
            override fun onReceivedHttpAuthRequest(v: WebView, handler: HttpAuthHandler, host: String?, realm: String?) {
                val credentials = proxyAuth.credentialsFor(host)
                if (credentials == null) {
                    handler.cancel()
                    return
                }
                handler.proceed(credentials.first, credentials.second)
            }

            // Certificate problems never continue
            override fun onReceivedSslError(v: WebView, handler: SslErrorHandler, error: SslError) {
                handler.cancel()
                if (error.url == mainUrl) {
                    mainFrameFailed = true
                    mainFrameError = "certificate_error ${error.primaryError}"
                }
            }

            // Only returning true keeps the whole app from being killed along with it; the tab is discarded and the tab pool destroys it
            override fun onRenderProcessGone(v: WebView, detail: RenderProcessGoneDetail): Boolean {
                Log.w(TAG, "renderer gone for tab $id crashed=${detail.didCrash()}")
                crashed = true
                reclaimed = !detail.didCrash()
                loading = false
                (view.parent as? ViewGroup)?.removeView(view)
                finish(false)
                listener?.onCrashed(this@WebTab)
                return true
            }
        }
        view.webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(v: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message?): Boolean {
                if (resultMsg == null) return false
                return listener?.onCreateWindow(this@WebTab, isUserGesture, resultMsg) ?: false
            }

            override fun onCloseWindow(window: WebView) {
                listener?.onCloseWindow(this@WebTab)
            }

            override fun onProgressChanged(v: WebView, newProgress: Int) {
                progress = newProgress
                listener?.onPageChanged(this@WebTab)
            }

            override fun onReceivedTitle(v: WebView, title: String?) {
                listener?.onPageChanged(this@WebTab)
            }

            override fun onReceivedIcon(v: WebView, icon: Bitmap?) {
                if (icon != null) listener?.onIcon(this@WebTab, icon)
            }

            // Page dialogs: record and return (true means we handle it and the system shows no dialog), without holding the UI thread; the page's scripts stay paused until answered
            override fun onJsAlert(v: WebView, url: String?, message: String?, result: JsResult): Boolean =
                held(PageDialog.ALERT, message, null, result)

            override fun onJsConfirm(v: WebView, url: String?, message: String?, result: JsResult): Boolean =
                held(PageDialog.CONFIRM, message, null, result)

            override fun onJsPrompt(v: WebView, url: String?, message: String?, defaultValue: String?, result: JsPromptResult): Boolean =
                held(PageDialog.PROMPT, message, defaultValue, result)

            override fun onJsBeforeUnload(v: WebView, url: String?, message: String?, result: JsResult): Boolean =
                held(PageDialog.BEFORE_UNLOAD, message, null, result)

            // The user may not see this tab, so do not tap approve for the user; a tab the user is viewing is asked by the UI
            override fun onPermissionRequest(request: PermissionRequest) {
                if (listener?.onPermissionRequest(this@WebTab, request) == true) return
                request.deny()
            }

            override fun onPermissionRequestCanceled(request: PermissionRequest) {
                listener?.onPermissionRequestCanceled(this@WebTab, request)
            }

            override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: GeolocationPermissions.Callback?) {
                if (callback != null && listener?.onGeolocationRequest(this@WebTab, origin, callback) == true) return
                callback?.invoke(origin, false, false)
            }

            override fun onGeolocationPermissionsHidePrompt() {
                listener?.onGeolocationPermissionsHidePrompt(this@WebTab)
            }

            // File chooser: the agent first uses the workspace files web_upload placed in advance (cleared once taken); a tab the user is viewing hands it to the UI to show the system picker
            // Full-screen video: handed to the visible tab's side to lay over the whole screen; if nobody takes it, exit right away
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (listener?.onFullscreen(this@WebTab, view, callback) == true) return
                callback.onCustomViewHidden()
            }

            override fun onHideCustomView() {
                listener?.onExitFullscreen(this@WebTab)
            }

            // File chooser: hand over only the workspace files web_upload placed in advance, cleared once taken; with none, cancel, and do not show the system picker
            override fun onShowFileChooser(v: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                val files = pendingUpload
                pendingUpload = null
                if (!files.isNullOrEmpty()) {
                    val picked = if (params.mode == FileChooserParams.MODE_OPEN_MULTIPLE) files else files.take(1)
                    callback.onReceiveValue(picked.toTypedArray())
                    return true
                }
                if (listener?.onFileChooser(this@WebTab, callback, params) == true) return true
                choosersRefused++
                callback.onReceiveValue(null)
                return true
            }
        }
        // Downloads are not accepted for now; the download module takes over
        // Downloads go to the tab pool (saved to the workspace); files are not opened or installed
        view.setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
            val l = listener
            if (l == null) Log.i(TAG, "download ignored on tab $id: ${url.take(80)}")
            else l.onDownload(this, url, userAgent.orEmpty(), contentDisposition, mimetype)
            // The navigation being waited on turned into a download: the page will not load any more, no need to wait for the timeout
            if (pending != null) {
                loadBecameDownload = true
                loading = false
                finish(false)
            }
        }
    }

    /** Record a page dialog; the answer is given to the browser on the main thread (a JsResult can be answered only once). */
    private fun held(kind: String, message: String?, defaultText: String?, result: JsResult): Boolean {
        val text = message.orEmpty().take(PageDialog.MAX_MESSAGE)
        dialogs.open(PageDialog(kind, text, defaultText?.take(PageDialog.MAX_MESSAGE)), object : DialogReply {
            override fun accept(text: String?) {
                view.post { if (result is JsPromptResult && text != null) result.confirm(text) else result.confirm() }
            }
            override fun dismiss() {
                view.post { result.cancel() }
            }
        })
        Log.i(TAG, "page dialog $kind held on tab $id")
        listener?.onDialog(this)
        // Dialog during loading: the page has stopped here, so the load wait no longer runs to the timeout
        if (pending != null) finish(true)
        return true
    }

    private fun finish(ok: Boolean) {
        pending?.complete(ok)
        pending = null
        armed = false
    }

    /** Open the URL and wait for the main document to load; returns false on timeout, a main-document error or HTTP 4xx/5xx. Accepts only http/https URLs. */
    suspend fun load(url: String, timeoutMs: Long = 20_000): Boolean = withContext(Dispatchers.Main) {
        if (crashed) return@withContext false
        WebUrlPolicy.checkNavigable(url)?.let {
            Log.w(TAG, "refused to load a non-web address on tab $id: $it")
            lastLoadFinished = false
            return@withContext false
        }
        // Set up the desktop emulation before the first navigation (if it cannot connect, wait at most a short while, then open as usual)
        devtools.beforeLoad(this@WebTab, url)
        if (crashed || destroyed) return@withContext false
        finish(false)
        lastExternalLink = null
        lastLoadFinished = false
        mainFrameError = null
        loadBecameDownload = false
        val done = CompletableDeferred<Boolean>()
        pending = done
        loading = true
        // When Mika opens a URL it wants the page as it is at this moment: the main document asks the server first, like a browser "Reload" (304 if unchanged, then the cache is used),
        // and an old copy without a stated lifetime is not taken as fresh; images and scripts on the page use the cache as usual
        view.loadUrl(url, REVALIDATE)
        val ok = withTimeoutOrNull(timeoutMs) { done.await() }
        lastLoadFinished = ok != null
        if (ok == null) {
            if (pending === done) finish(false)
            view.stopLoading()
            loading = false
        }
        ok ?: false
    }

    /**
     * Pause video and audio on the page: in the main document and same-origin iframes (a cross-origin iframe's document cannot be entered).
     * Used when the tab stays but the UI has no place to mute it (leaving the browser page); it does not resume playing on return, the user has to tap again. Call on the main thread.
     */
    fun pauseMedia() {
        if (destroyed) return
        view.evaluateJavascript(PAUSE_MEDIA, null)
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        dialogs.close()
        devtools.release(this)
        listener = null
        finish(false)
        (view.parent as? ViewGroup)?.removeView(view)
        view.stopLoading()
        view.destroy()
    }

    companion object {
        private const val TAG = "MikaWebTab"
        private const val PROFILE = "mika"
        /** Pause video and audio on the page: main document and same-origin iframes, at most 4 levels down; reading a cross-origin document throws, which is caught and returned from. */
        private const val PAUSE_MEDIA = "(function(){function p(w,d){var m,i,f;try{m=w.document.querySelectorAll('video,audio')}catch(e){return}" +
            "for(i=0;i<m.length;i++){try{m[i].pause()}catch(e){}}if(d<=0)return;" +
            "f=w.document.querySelectorAll('iframe');for(i=0;i<f.length;i++){try{if(f[i].contentWindow)p(f[i].contentWindow,d-1)}catch(e){}}}" +
            "p(window,4)})()"
        private val REVALIDATE = mapOf("Cache-Control" to "max-age=0")

        /**
         * The cookie store holding web sign-in data: the mika profile's when multiple profiles are supported, otherwise the default one. Call on the main thread.
         * Without multi-profile support it is shared with every other WebView in this app's process: no other WebView in the app may handle website sign-ins, or the sign-in states get mixed.
         */
        fun cookieManager(): CookieManager =
            if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                ProfileStore.getInstance().getOrCreateProfile(PROFILE).cookieManager
            } else {
                CookieManager.getInstance()
            }

        /** Web storage (localStorage, IndexedDB, etc.) of the same profile as [cookieManager]. Call on the main thread. */
        fun webStorage(): WebStorage =
            if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                ProfileStore.getInstance().getOrCreateProfile(PROFILE).webStorage
            } else {
                WebStorage.getInstance()
            }
    }
}
