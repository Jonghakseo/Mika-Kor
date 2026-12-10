// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.web

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import com.wangzan101.mika.core.cap.web.WebUrlPolicy
import com.wangzan101.mika.takeover.HandoverActivity
import com.wangzan101.mika.task.TaskService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Web takeover: moves the **same** WebView from the background host into [WebTakeoverPage] on the main screen for the user to operate, and puts it back afterwards.
 * Page state (forms, scroll, one-time tokens in a sign-in flow) is kept as is. At most one takeover at a time in the process.
 *
 * Two uses:
 * - Task takeover ([show]): buttons in the UI go through [Session.onAction] to the task service (Done / I did it myself / Cancel task / back key puts it aside);
 *   on hand-back the takeover state machine calls [end], getting the number of actions during the takeover and the page title, and the view goes back to [Session.home].
 * - Sign-in from settings ([showLogin]): opens a new visible tab with only "Done"; on Done it looks at the page and records the site as signed in unless it still looks signed out.
 * On hand-back of a task takeover it is recorded only if the page visibly shows signed in ([LoginProbe]); otherwise not (the user may only have handled a CAPTCHA).
 */
object WebHandover {
    enum class Action { HandBack, FinishedMyself, Cancel, PutAside, Done }

    /**
     * One takeover. When [home] is null there is no background host (sign-in from settings), and the tab is destroyed at the end. A null [reason] means sign-in-from-settings mode.
     * [message] is a one-sentence explanation for the user (including the payment details when there are any).
     */
    class Session internal constructor(
        val tab: WebTab,
        val home: WebHost?,
        val reason: String?,
        val message: String?,
        val waitKey: Int,
        val onAction: (Action) -> Unit,
    ) {
        /** Number of touches and key presses the user made on the page in the takeover UI. */
        @Volatile var inputs: Int = 0
            internal set

        /** Page URL and title, kept up to date by the takeover UI on the main thread: the end may be on another thread, where WebView can't be read. */
        @Volatile var url: String? = null
            internal set
        @Volatile var title: String? = null
            internal set
        val loginMode: Boolean get() = reason == null
    }

    private val main = Handler(Looper.getMainLooper())
    /** Upper bound for waiting for the page's reply after "Done" is tapped in sign-in from settings. */
    private const val CONFIRM_WAIT_MS = 1_500L

    /** Website sign-in from settings is open: a task's web takeover has to wait until it closes. */
    val loginOpen: Boolean get() = _session.value?.loginMode == true
    private val _session = MutableStateFlow<Session?>(null)
    val session: StateFlow<Session?> = _session.asStateFlow()

    /**
     * Task takeover: opens the takeover UI and moves the tab there. Returns false when a takeover is already in progress, or the tab doesn't belong to [taskId] or is no longer usable.
     * [currentKey] gives the task's current wait key: if it has already changed when a button is pressed (this wait is over), nothing happens.
     */
    fun show(
        context: Context, tab: WebTab, home: WebHost, reason: String, message: String?, waitKey: Int, taskId: String,
        onAction: (Action) -> Unit = taskActions(context.applicationContext, waitKey, null),
        currentKey: (() -> Int?)? = null,
    ): Boolean {
        if (_session.value != null || tab.crashed || tab.destroyed || home.closed || tab.ownerTaskId != taskId) return false
        val guarded: (Action) -> Unit = { a ->
            val now = currentKey?.invoke()
            // "Cancel task" counts no matter which wait it is
            if (a != Action.Cancel && currentKey != null && now != waitKey) android.util.Log.i("MikaWebHandover", "ignored $a for a past wait ($waitKey, now $now)")
            else onAction(a)
        }
        _session.value = Session(tab, home, reason, message, waitKey, guarded)
        context.startActivity(WebTakeoverPage.intent(context))
        return true
    }

    /** "Open sign-in" on the settings page: opens a visible tab on the main screen, the user signs in themselves, and tapping "Done" ends it. Called on the main thread. */
    fun showLogin(context: Context, host: String, onDone: (String) -> Unit = { WebSites.registry(context).markLoggedIn(it) }): Boolean {
        if (_session.value != null) return false
        val url = "https://${host.trim().removePrefix("https://").removePrefix("http://").trimEnd('/')}/"
        if (WebUrlPolicy.checkNavigable(url) != null) return false
        val tab = WebTab(context.applicationContext, "login", "settings")
        tab.view.loadUrl(url)
        _session.value = Session(tab, null, null, null, -1) { action ->
            if (action != Action.Done) {
                end()
                return@Session
            }
            // Button pressed on the main thread: the user says it is done; record it unless the page still looks signed out; close the tab after reading
            val fallback = (tab.view.url ?: _session.value?.url)?.let(WebUrlPolicy::host)
            val decided = java.util.concurrent.atomic.AtomicBoolean(false)
            fun finish(host: String?, state: LoginState) {
                if (!decided.compareAndSet(false, true)) return
                if (host != null && state != LoginState.SignedOut) onDone(host)
                end()
            }
            LoginProbe.probe(tab) { host, state -> finish(host, state) }
            main.postDelayed({ finish(fallback, LoginState.Unknown) }, CONFIRM_WAIT_MS)
        }
        context.startActivity(WebTakeoverPage.intent(context))
        return true
    }

    /**
     * Ends this takeover: the UI closes and the view goes back to the background host (for sign-in from settings, the tab is destroyed). Returns the number of actions during the takeover and the page title;
     * null when no takeover is in progress. With [loggedIn] (the user handed back), it looks at the page after the view is put back and records it in [registry] only if it visibly shows signed in. Can be called from any thread.
     */
    fun end(loggedIn: Boolean = false, registry: SiteRegistry? = null, tab: WebTab? = null): HandoverActivity? {
        val s = _session.value ?: return null
        // When [tab] is given, end only the takeover of this tab (leave other tasks' alone when running in parallel); end a given one only once
        if (tab != null && s.tab !== tab) return null
        if (!_session.compareAndSet(s, null)) return null
        main.post {
            restore(s)
            if (loggedIn && registry != null) LoginProbe.probe(s.tab) { host, state ->
                if (state == LoginState.SignedIn) registry.markLoggedIn(host)
                else android.util.Log.i("MikaWebHandover", "takeover on $host handed back; sign-in not confirmed ($state), not recorded")
            }
        }
        return HandoverActivity(s.inputs, s.title?.takeIf { it.isNotBlank() }, s.url?.takeIf { it.isNotBlank() })
    }

    /** Puts the view back into the background host; destroys it when there is no host (sign-in from settings). */
    internal fun restore(s: Session) {
        if (s.tab.destroyed) return
        val home = s.home
        if (home == null) {
            s.tab.destroy()
            return
        }
        // The tab crashed or the host is closed (the task has ended): don't attach it back, leave it for the tab pool to clean up
        if (s.tab.crashed || home.closed) {
            (s.tab.view.parent as? android.view.ViewGroup)?.removeView(s.tab.view)
            return
        }
        home.attach(s.tab)
    }

    /** Task takeover buttons -> task service actions, carrying this wait's key and the task ID (with several tasks running at once, it only acts on this one). */
    fun taskActions(context: Context, waitKey: Int, runKey: String?): (Action) -> Unit = { action ->
        when (action) {
            Action.HandBack, Action.Done -> TaskService.handBack(context, waitKey, runKey)
            Action.FinishedMyself -> TaskService.finishedMyself(context, waitKey, runKey)
            Action.Cancel -> TaskService.cancel(context, runKey)
            Action.PutAside -> TaskService.putAside(context, waitKey, runKey)
        }
    }
}
