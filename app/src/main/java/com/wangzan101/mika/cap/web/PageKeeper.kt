// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.web

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.wangzan101.mika.core.cap.web.KeptPageClose
import com.wangzan101.mika.core.cap.web.WebUrlPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/**
 * The process's single "web page left open after the task ends": when a task ends ([WebStack.close]), the page the model marked with web_keep_open is taken out of the task's tab pool
 * and handed here together with the background web display it is attached to. The page stays on the display it had during the task, visible and running as usual just as during the task, with nothing else done to it.
 * At most one page globally ([KeptPageSlot]); it closes automatically after [KEEP_OPEN_HOURS][com.wangzan101.mika.core.cap.web.KEEP_OPEN_HOURS] hours;
 * it also closes when the system asks to free memory, when the renderer process crashes or is reclaimed by the system, when the user closes it, or when another page is kept. On close the tab is destroyed, the display released, Cookies written to disk,
 * and the page passed to [onClosed] (which records the reason in that turn of the source conversation).
 * The kept page is in no task's tab pool: later tasks can't list it or close it; it counts toward the tab total shared by all tasks (see [TabBudget]), but is never closed to make room.
 * The process is kept alive by the task service's foreground notification (see TaskService). Everything that touches WebView runs on the main thread; [close] may be called from any thread.
 */
class PageKeeper(
    private val context: Context,
    private val budget: TabBudget,
    clock: () -> Long = System::currentTimeMillis,
) : TabBudget.Member {
    /** The tab holding the page and the display it is attached to. */
    class Held(val tab: WebTab, val host: WebHost)

    private val main = Handler(Looper.getMainLooper())

    /** After a page is closed (may also be called off the main thread): records the reason in that turn of the source conversation. Wired up by App. */
    @Volatile var onClosed: (KeptPage, KeptPageClose) -> Unit = { _, _ -> }

    private val slot: KeptPageSlot<Held> = KeptPageSlot(clock, release = ::release, onClosed = { p, r ->
        Log.i(TAG, "kept page ${p.id} closed: ${r.wire}")
        main.removeCallbacks(expiry)
        onClosed(p, r)
    })

    /** The page kept at this moment; null when there is none. */
    val page: StateFlow<KeptPage?> get() = slot.page

    private val expiry: Runnable = object : Runnable {
        override fun run() {
            if (slot.expireIfDue()) return
            // This timer stops while the system is in deep sleep: check against the wall clock every so often, and close if the time has passed on wake-up
            slot.remainingMs()?.let { main.postDelayed(this, it.coerceIn(1_000L, CHECK_MS)) }
        }
    }

    private val memory = object : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) {
            @Suppress("DEPRECATION")
            if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL || level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE) close(KeptPageClose.Memory)
        }
        override fun onConfigurationChanged(newConfig: Configuration) {}
        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = Unit
    }

    /** Events on the kept page: only crashes are handled; dialogs, downloads and app jumps are never taken (no task is watching it). */
    private inner class Listener(val id: Long) : WebTab.Listener {
        override fun onCrashed(tab: WebTab) {
            // Close outside WebView's own callback
            main.post { slot.closeIf(id, if (tab.reclaimed) KeptPageClose.Memory else KeptPageClose.Crashed) }
        }
    }

    init {
        context.applicationContext.registerComponentCallbacks(memory)
        budget.join(this)
    }

    /**
     * Accepts [tab] (already taken out of the task's tab pool) and its display [host], and keeps it running in the background; any other page kept at this moment is closed first.
     * Can't accept it when the tab is closed, has crashed or the display is closed; returns null and the caller destroys it itself. Main thread.
     */
    fun keep(tab: WebTab, host: WebHost, origin: KeptOrigin): KeptPage? {
        check(Looper.myLooper() == Looper.getMainLooper()) { "PageKeeper.keep must run on the main thread" }
        if (tab.destroyed || tab.crashed || host.closed) return null
        val url = tab.view.url
        val site = url?.let(WebUrlPolicy::host) ?: url.orEmpty()
        // Attach it back to its own display (at task end it may not be the attached one); the page still believes it is visible
        host.attach(tab)
        runCatching { WebTab.cookieManager().flush() }
        val p = slot.keep(Held(tab, host), origin, site, url, tab.view.title)
        tab.listener = Listener(p.id)
        main.removeCallbacks(expiry)
        main.postDelayed(expiry, (p.closesAt - p.keptAt).coerceIn(1_000L, CHECK_MS))
        Log.i(TAG, "kept page ${p.id} on $site from conversation ${p.conversationId}")
        return p
    }

    /** Closes the kept page (user tapped close, the button on the notification, low memory, etc.); returns false when nothing is kept. Any thread. */
    fun close(reason: KeptPageClose): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            if (slot.page.value == null) return false
            main.post { slot.close(reason) }
            return true
        }
        return slot.close(reason)
    }

    /** How long until it closes automatically (milliseconds); null when nothing is kept. */
    fun remainingMs(): Long? = slot.remainingMs()

    /** The kept tab (tests and on-device acceptance check whether the page is still running); null when there is none. */
    fun keptTab(): WebTab? = slot.handle()?.tab

    /** The kept page to record in that turn of run [runId]: (site, reason it was closed), see [KeptPageSlot.recordFor]. */
    fun recordFor(runId: String?): Pair<String, String?>? = slot.recordFor(runId)

    /** Live frames of the kept page, one every [FRAME_MS] (same source as the picture-in-picture during the task: the latest frame of its display); emits null when there is no frame. */
    fun frames(): Flow<Bitmap?> = flow {
        while (true) {
            emit(slot.handle()?.host?.takeIf { !it.closed }?.latestFrame())
            delay(FRAME_MS)
        }
    }.flowOn(Dispatchers.IO)

    // ---------- Global limit ----------

    override fun tabCount(): Int = if (slot.page.value != null) 1 else 0

    /** The kept page is never closed to make room: the user wants it to stay open. */
    override fun oldestSpare(except: String?): Pair<String, Long>? = null

    override fun evictForBudget(tabId: String) = Unit

    private fun release(h: Held) {
        val run = Runnable {
            runCatching { WebTab.cookieManager().flush() }
            runCatching { h.tab.destroy() }
            runCatching { h.host.close() }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) run.run() else main.post(run)
    }

    private companion object {
        const val TAG = "MikaPageKeeper"
        /** How often to check against the wall clock whether the time is up. */
        const val CHECK_MS = 60_000L
        const val FRAME_MS = 500L
    }
}
