// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.web

import android.webkit.WebSettings
import com.wangzan101.mika.core.cap.web.PageText
import com.wangzan101.mika.core.cap.web.PageDigest
import com.wangzan101.mika.core.cap.web.PageRead
import com.wangzan101.mika.core.cap.web.WebBarrier
import com.wangzan101.mika.core.cap.web.WebDialogOpen
import com.wangzan101.mika.core.cap.web.WebTabCrashed
import com.wangzan101.mika.core.cap.web.WebUrlPolicy
import com.wangzan101.mika.core.cap.web.SettlePolicy
import com.wangzan101.mika.core.cap.web.segment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import com.wangzan101.mika.cap.web.WebScreen.Companion.QUIET_MS
import com.wangzan101.mika.cap.web.WebScreen.Companion.CAP_MS
import com.wangzan101.mika.cap.web.WebScreen.Companion.CONTENT_POLL_MS
import com.wangzan101.mika.cap.web.WebScreen.Companion.CONTENT_STABLE_POLLS
import com.wangzan101.mika.cap.web.WebScreen.Companion.CONTENT_EMPTY_POLLS
import com.wangzan101.mika.cap.web.WebScreen.Companion.CONTENT_CAP_MS
import com.wangzan101.mika.cap.web.WebScreen.Companion.CONTENT_AFTER_SCROLL_CAP_MS
import com.wangzan101.mika.cap.web.WebScreen.Companion.BACKGROUND_READS
import com.wangzan101.mika.cap.web.WebScreen.Companion.backgroundReads
import com.wangzan101.mika.cap.web.WebScreen.Companion.BACKGROUND_CRASHED
import com.wangzan101.mika.cap.web.WebScreen.Companion.BACKGROUND_DOWNLOAD
import com.wangzan101.mika.cap.web.WebScreen.Companion.BACKGROUND_DIALOG
import com.wangzan101.mika.cap.web.WebScreen.Companion.NO_POOL
import com.wangzan101.mika.cap.web.WebScreen.Companion.NAVIGATE_TIMEOUT_MS
import com.wangzan101.mika.cap.web.WebScreen.Companion.CLEARTEXT

// Web screen: extracting the main text per tab and reading in the background
/**
 * Before reading the first section ([PageRead.lazy] and offset 0), wait for the main text to be stable, scroll a few screens to trigger lazy loading and wait again, then scroll back after reading;
 * later sections neither wait nor scroll. How the main text is assembled, folded and its quality judged: see [PageDigest].
 */
internal suspend fun WebScreen.digestTab(tab: WebTab, req: PageRead): PageText {
    val s = script(tab)
    val first = req.lazy && req.offset == 0
    var lazy: String? = null
    try {
        if (first) {
            contentStable(tab, CONTENT_CAP_MS)
            lazy = s.startLazy()
            if (lazy != null) contentStable(tab, CONTENT_AFTER_SCROLL_CAP_MS)
        }
        val raw = s.digest()
        if (tab.crashed) throw WebTabCrashed(tab.id)
        raw ?: return PageText(url(tab).orEmpty(), title(tab), "", emptyList(), emptyList(), false, null)
        val d = PageDigest.parse(raw)
        val r = PageDigest.render(d, req.unfold)
        val status = tab.httpErrorStatus
        val pageUrl = d.url.ifEmpty { url(tab).orEmpty() }
        val check = WebBarrier.classify(PageDigest.barrierFacts(d, status, WebUrlPolicy.host(pageUrl)))
        val seg = req.segment(r.text)
        return PageText(
            url = pageUrl, title = d.title, text = seg.text, links = r.links, images = d.images,
            truncated = seg.truncated, nextOffset = seg.nextOffset,
            quality = PageDigest.quality(d, r, check, status),
        )
    } finally {
        lazy?.let { s.endLazy(it) }
    }
}

/** The main text (length, digest) counts as stable only when unchanged several times in a row, at most [capMs]. */
internal suspend fun WebScreen.contentStable(tab: WebTab, capMs: Long): Boolean = SettlePolicy.contentStable(
    clock, { if (tab.crashed) null else script(tab).contentSample() }, CONTENT_POLL_MS, CONTENT_STABLE_POLLS, CONTENT_EMPTY_POLLS, capMs,
)

/**
 * Opens [url] in a temporary background tab, reads one section and closes it (also on error or cancellation). At most [BACKGROUND_READS] at a time (whole process).
 * Failure to open, turning into a download, and crashes are all reported truthfully in [PageText.netError].
 */
internal suspend fun WebScreen.readInBackground(req: PageRead, url: String): PageText {
    val pool = pool ?: throw UnsupportedOperationException(NO_POOL)
    val task = taskId!!
    return backgroundReads.withPermit {
        val tab = withContext(Dispatchers.Main) {
            pool.openBackground(task, host.width, host.height).also {
                // Reading by URL wants the data as of this moment: the main document asks the server first on every load (WebTab.load), but prices and stock the page script fetches separately
                // may also come from an old copy without a stated expiry, and a data source would then store the old price as the current one. The temporary tab closes after reading, so skipping the cache for the whole page only costs one more download
                it.view.settings.cacheMode = WebSettings.LOAD_NO_CACHE
            }
        }
        fun failed(error: String) = PageText(url, "", "", emptyList(), emptyList(), false, null, netError = error)
        try {
            tab.load(url, NAVIGATE_TIMEOUT_MS)
            if (!tab.crashed && tab.mainFrameError?.contains(CLEARTEXT) == true && url.startsWith("http://", ignoreCase = true)) {
                tab.load("https://" + url.substring("http://".length), NAVIGATE_TIMEOUT_MS)
            }
            when {
                tab.crashed -> failed(BACKGROUND_CRASHED)
                tab.loadBecameDownload -> failed(BACKGROUND_DOWNLOAD)
                tab.mainFrameError != null -> failed(tab.mainFrameError!!)
                else -> {
                    if (tab.lastLoadFinished) awaitQuiet(tab, QUIET_MS, CAP_MS)
                    // The same gate as reading the current tab: don't read while the page shows a JS dialog (the page script doesn't reply then); the temporary tab closes right away, say so truthfully
                    try { dialogGuard(tab); digestTab(tab, req) } catch (e: WebTabCrashed) { failed(BACKGROUND_CRASHED) } catch (e: WebDialogOpen) { failed(BACKGROUND_DIALOG) }
                }
            }
        } finally {
            withContext(NonCancellable + Dispatchers.Main) { pool.close(tab.id) }
        }
    }
}
