// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.phone

import com.wangzan101.mika.core.screen.uistate.ScreenPort
import com.wangzan101.mika.core.screen.uistate.SkipNode
import com.wangzan101.mika.core.screen.uistate.SkipScan
import com.wangzan101.mika.core.screen.uistate.SplashMemory
import com.wangzan101.mika.core.screen.uistate.VisibleTextLine
import com.wangzan101.mika.core.screen.uistate.screenAttempt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Splash ads: the "跳过" (Skip) button on screen in the first few seconds after an App opens. After opening the App and before handing the screen to the model, it is recognized locally and tapped away,
 * saving a model call and the ad countdown. Only looks during this just-opened window; "跳过" buttons elsewhere (onboarding pages, video intros) are not its business.
 *
 * How it finds them (generic Android, not brand-specific): instead of reading the whole tree, ask the system for a targeted query by text and control id ([ScreenPort.skipScan]), getting back only the few matching controls.
 * How it recognizes them: text or description like "跳过", "跳过 3", "3s 跳过", "Skip Ad", "关闭广告" (Close ad); or a small button with no text whose id contains skip.
 * The button must be small (under half the screen width and an eighth of the screen height), and the page must have few elements (a splash page only has a handful).
 * When the control tree cannot read it (ad drawn on a canvas or in a web page) and the page has almost nothing, use on-device text recognition to find the same words and tap by position.
 */
object SplashAd {
    /** A "跳过" (Skip) to tap: pixel coordinates, [how] is how it was recognized (tree / ocr). */
    data class Target(val x: Int, val y: Int, val label: String, val how: String)

    private val SKIP_WORD = "(跳过|跳過|skip)"
    private val COUNT = "(\\d{1,2}(s|秒|sec)?)"
    private val AD_WORD = "(广告|廣告|ads?)"
    private val SKIP_TEXT = Regex("^$COUNT?$SKIP_WORD$AD_WORD?$COUNT?$", RegexOption.IGNORE_CASE)
    private val CLOSE_AD_TEXT = Regex("^$COUNT?(关闭|關閉|close)$AD_WORD$COUNT?$|^$COUNT(关闭|關閉|close)$", RegexOption.IGNORE_CASE)
    private val PUNCT = Regex("[\\s|｜/()（）\\[\\]【】<>《》·•:：,，.。>»›-]+")
    private val SKIP_ID = Regex("skip|splash_?close|ad_?close|close_?ad", RegexOption.IGNORE_CASE)
    // 한국어는 어순이 다르다:「광고 건너뛰기」「건너뛰기 3」「5초 후 건너뛰기」「광고 닫기」「3초 후 닫기」. 「닫기」만으로는 안 건다
    private val KO_COUNT = "(\\d{1,2}초?후?)"
    private val KO_SKIP_TEXT = Regex("^$KO_COUNT?(광고)?(건너뛰기|스킵)$KO_COUNT?$|^$KO_COUNT?광고닫기$KO_COUNT?$|^" + KO_COUNT + "닫기$")

    /** Only run text recognition when the page has no more meaningful elements than this (the control tree yields basically nothing). */
    const val OCR_PAGE_ELEMENTS = 10

    fun isSkipText(raw: String): Boolean {
        val t = raw.replace(PUNCT, "").lowercase()
        if (t.isEmpty() || t.length > 12) return false
        return SKIP_TEXT.matches(t) || CLOSE_AD_TEXT.matches(t) || KO_SKIP_TEXT.matches(t)
    }

    /**
     * Pick from the targeted query results; [pkg] is the App just opened, and if the screen is not it, do not tap. Does not check whether the page is full: some ads are laid over an already loaded home page,
     * so mis-taps are prevented by the wording (only "跳过" plus a countdown / "广告" (Ad)) and by the button being small.
     */
    fun pick(scan: SkipScan, pkg: String): SkipNode? {
        if (scan.packageName != pkg) return null
        return scan.nodes.firstOrNull { n ->
            small(n.bounds) && (isSkipText(n.text) || (n.text.isBlank() && n.id?.substringAfterLast('/')?.let(SKIP_ID::containsMatchIn) == true))
        }
    }

    /** Find by text recognition results; bounds in [lines] are 0–999 and are converted to pixels. */
    fun findInText(lines: List<VisibleTextLine>, width: Int, height: Int): Target? =
        lines.firstOrNull { isSkipText(it.text) && it.bounds.size == 4 && small(it.bounds) }?.let { l ->
            Target(px((l.bounds[0] + l.bounds[2]) / 2, width), px((l.bounds[1] + l.bounds[3]) / 2, height), l.text, "ocr")
        }

    /** bounds are already normalized to 0–999. */
    private fun small(b: List<Int>): Boolean =
        b.size == 4 && (b[2] - b[0]) in 1..500 && (b[3] - b[1]) in 1..125

    private fun px(n: Int, size: Int) = if (size <= 1) 0 else (n * (size - 1) / 999.0).toInt()
}

/**
 * Run once after opening [pkg]: do a targeted query whenever the UI changes (cheap, does not read the whole tree; also queries every [POLL_MS] without changes), tap when a "跳过" (Skip) appears, and tap a second one if it follows;
 * stop once it is a normal page or it has waited long enough. Ports without targeted queries return right away.
 * Text recognition (over a second) runs on the side, not blocking queries and taps; a text recognition error counts as nothing recognized, not as a failure to open.
 */
object SplashAdSkipper {
    /** Without a UI change, query at least once every this long (an App just starting on a white screen sends almost no events, and one query then takes only a few milliseconds). */
    const val POLL_MS = 100L
    /** Minimum gap between two queries: events come in bursts at startup, and querying every time would hog the App's main thread. */
    const val MIN_GAP_MS = 40L
    /** How long after opening (or after a tap) with no ad before letting it through; a full page (normal page) is let through immediately, so this only runs out when the splash screen is still empty. */
    const val APPEAR_MS = 4_000L
    const val AFTER_TAP_MS = 1_200L
    /** Maximum number of taps per opening. */
    const val MAX_TAPS = 3
    /** Normal page: with this many meaningful controls, assume there is no ad. */
    const val LOADED_ELEMENTS = 25
    /** Maximum time spent per opening. */
    const val MAX_MS = 5_000L
    /** Keep looking this long after seeing a normal page. */
    const val LINGER_MS = 600L
    /**
     * Wait at most this long for counting the page's controls; if counting does not finish, treat the page as large (normal page). No "跳过" query while counting: counting on the side would compete with the query for the App's main thread,
     * dragging one query from tens of milliseconds to over a second (tried on a real device), so better to pause briefly here.
     */
    const val COUNT_BUDGET_MS = 250L
    /** Every few rounds, query all texts and control ids; the other rounds only query the most common ones. */
    const val THOROUGH_EVERY = 3
    /** After a tap, wait at most this long for the UI to react; if the same spot is still there, tap again with a gesture instead. */
    const val TAP_SETTLE_MS = 500L

    /** Text recognition takes over a second each time: at most this many times per opening, and only when the page is readable and has had almost nothing for this long. */
    const val MAX_OCR = 2
    const val OCR_AFTER_SPARSE_MS = 1_000L
    const val OCR_TIMEOUT_MS = 1_500L

    data class Result(val tapped: List<SplashAd.Target>)

    /** Keep watching in the background this long after handing over the screen (some ads only pop up once the home page appears, e.g. four or five seconds after opening). */
    const val WATCH_MS = 6_000L
    const val WATCH_POLL_MS = 200L
    const val WATCH_TAPS = 2

    /** The few things needed to watch for ads: targeted query, tapping a control, tapping by coordinates, waiting a moment after tapping. Mika's screen and the user's own screen each have one. */
    interface Port {
        suspend fun skipScan(thorough: Boolean, ids: List<String>): SkipScan?
        val memory: SplashMemory
        suspend fun clickSkip(key: Int): Boolean
        suspend fun tap(x: Int, y: Int)
        suspend fun settle(ms: Long)
        /** Signal that the UI changed. */
        fun changes(): Flow<Unit>
    }

    /**
     * Wait until the next time to query: wake as soon as the UI changes (padding out to [MIN_GAP_MS] since the last query if needed), and wait at most [maxMs] if nothing changes.
     * It listens from the moment it is built, so changes arriving during a query are not missed either.
     */
    class Waker(scope: CoroutineScope, changes: Flow<Unit>) {
        private val ch = Channel<Unit>(Channel.CONFLATED)
        private val job = scope.launch(start = CoroutineStart.UNDISPATCHED) { changes.collect { ch.trySend(Unit) } }
        private val clock = kotlin.time.TimeSource.Monotonic
        private var last = clock.markNow()

        suspend fun next(maxMs: Long) {
            withTimeoutOrNull(maxMs) { ch.receive() }
            val since = last.elapsedNow().inWholeMilliseconds
            if (since < MIN_GAP_MS) delay(MIN_GAP_MS - since)
            last = clock.markNow()
        }

        fun close() = job.cancel()
    }

    /**
     * Remember buttons that were tapped away: on opening, take the ids remembered for this App and pass them to each round's query; after tapping a button with an id, if the next query is still in the same App
     * and that id is gone, it counts as tapped away and is remembered. Jumping to another App after the tap (the ad was hit) is not remembered.
     */
    internal class Recall(private val memory: SplashMemory, private val pkg: String) {
        private val known = memory.ids(pkg)
        private var pending: String? = null

        /** The ids to query first this round: the remembered ones, plus the one just tapped and not yet verified (without querying it, there is no telling whether it is still there). */
        fun ids(): List<String> = pending?.let { (known + it).distinct() } ?: known

        fun tapped(node: SkipNode?) { pending = node?.id?.takeIf { it.contains(":id/") } }

        fun seen(scan: SkipScan) {
            val id = pending ?: return
            pending = null
            if (scan.packageName == pkg && scan.nodes.none { it.id == id }) memory.remember(pkg, id)
        }
    }

    fun port(screen: ScreenPort) = object : Port {
        override suspend fun skipScan(thorough: Boolean, ids: List<String>) = screen.skipScan(thorough, ids)
        override val memory get() = screen.splashMemory
        override suspend fun clickSkip(key: Int) = screen.clickSkip(key)
        override suspend fun tap(x: Int, y: Int) { screen.tapSkip(x, y) }
        override suspend fun settle(ms: Long) { screen.awaitChange(ms) }
        override fun changes() = screen.uiChanges()
    }

    fun watch(scope: CoroutineScope, screen: ScreenPort, pkg: String, onTap: (SplashAd.Target) -> Unit = {}): Job =
        watch(scope, port(screen), pkg, WATCH_MS, onTap)

    /**
     * Watch in [scope] for [ms]: on every UI change do one cheap targeted query, tap when a "跳过" (Skip) appears, and call [onTap] after tapping.
     * Stop when it switches to another App, the screen is gone, enough taps were made, or the port errors during a query or tap (e.g. the foreground switched to an App the user blocked). On Mika's screen the model may be operating too, but with the ad covering the page it could not tap anything else anyway.
     */
    fun watch(scope: CoroutineScope, port: Port, pkg: String, ms: Long, onTap: (SplashAd.Target) -> Unit = {}): Job = scope.launch {
        val clock = kotlin.time.TimeSource.Monotonic.markNow()
        var round = 0
        val tapped = mutableListOf<SplashAd.Target>()
        val wake = Waker(this, port.changes())
        val recall = Recall(port.memory, pkg)
        try { while (clock.elapsedNow().inWholeMilliseconds < ms && tapped.size < WATCH_TAPS) {
            val scan = port.skipScan(thorough = round++ % THOROUGH_EVERY == 0, ids = recall.ids()) ?: break
            recall.seen(scan)
            if (scan.packageName != null && scan.packageName != pkg) break
            val node = SplashAd.pick(scan, pkg)
            if (node == null) { wake.next(WATCH_POLL_MS); continue }
            val t = SplashAd.Target(node.centerX, node.centerY, node.text.ifBlank { node.id.orEmpty() }, "watch")
            // The first time use an accessibility click; the second time at the same spot use a real gesture
            if (tapped.none { it.x == t.x && it.y == t.y }) {
                if (!port.clickSkip(node.key)) port.tap(t.x, t.y)
            } else port.tap(t.x, t.y)
            recall.tapped(node)
            tapped += t
            onTap(t)
            port.settle(TAP_SETTLE_MS)
        } } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            // Errors while watching in the background have no caller to receive them: stop just as when the App changed, and do not throw out of the scope
        } finally { wake.close() }
    }

    suspend fun run(screen: ScreenPort, pkg: String, log: ((String) -> Unit)? = null): Result {
        // The side text recognition is not awaited by this call: even if cancelled it would have to wait for it to finish reading, and the wrap-up must not be held up by it
        val side = CoroutineScope(currentCoroutineContext().minusKey(Job) + SupervisorJob())
        try {
            return skip(screen, pkg, side, log)
        } finally {
            side.cancel()
        }
    }

    private suspend fun skip(screen: ScreenPort, pkg: String, side: CoroutineScope, log: ((String) -> Unit)?): Result {
        val tapped = mutableListOf<SplashAd.Target>()
        val clock = kotlin.time.TimeSource.Monotonic.markNow()
        fun now() = clock.elapsedNow().inWholeMilliseconds
        // The page's control count from the previous round; -1 if not counted yet
        var n = -1
        var ocr: Deferred<List<VisibleTextLine>?>? = null
        var ocrLeft = MAX_OCR
        var waitUntil = APPEAR_MS
        var sparseSince: Long? = null
        var round = 0
        var loadedAt: Long? = null
        val wake = Waker(side, screen.uiChanges())
        val recall = Recall(screen.splashMemory, pkg)
        while (tapped.size < MAX_TAPS && now() < MAX_MS && now() < waitUntil) {
            val at = now()
            val scan = screen.skipScan(thorough = round++ % THOROUGH_EVERY == 0, ids = recall.ids()) ?: return Result(tapped)
            recall.seen(scan)
            log?.invoke("t=$at scanMs=${now() - at} pkg=${scan.packageName} n=$n ids=${recall.ids().size} hits=${scan.nodes.map { it.text + "#" + it.id?.substringAfterLast('/') }}")
            val sameApp = scan.packageName == null || scan.packageName == pkg
            // After a tap it jumped to another App (the ad's landing page); stop looking
            if (!sameApp && tapped.isNotEmpty()) break
            val node = SplashAd.pick(scan, pkg)
            var target = node?.let { SplashAd.Target(it.centerX, it.centerY, it.text.ifBlank { it.id.orEmpty() }, "a11y") }
            if (target == null) {
                // Only count the page's controls when there was no hit (count after the query, so as not to compete with it for the App's main thread); reaching the count means a normal page. A splash page's tree is small and counted in no time;
                // slow counting means a large page, which also counts as a normal page (do not wait for it to finish counting; let it end on its own on the side)
                if (loadedAt == null) {
                    val counting = side.async { screen.pageContent(LOADED_ELEMENTS) }
                    n = withTimeoutOrNull(COUNT_BUDGET_MS) { counting.await() ?: -1 } ?: LOADED_ELEMENTS.also { log?.invoke("count slow at ${now()}") }
                    // A normal page appeared: keep looking a little longer with the cheap query, since some ads get laid over the home page right after
                    if (sameApp && n >= LOADED_ELEMENTS) loadedAt = now()
                }
                if (loadedAt != null && now() - loadedAt >= LINGER_MS) break
                // The window is readable but has almost nothing (ad drawn on a canvas or in a web page, unreadable from the control tree): run text recognition once on the side. When the window is not readable yet it is most likely a white screen, so do not recognize
                sparseSince = if (scan.packageName == pkg && n in 0..SplashAd.OCR_PAGE_ELEMENTS) sparseSince ?: at else null
                val pending = ocr
                if (pending != null && pending.isCompleted) {
                    ocr = null
                    target = pending.await()?.let { SplashAd.findInText(it, scan.width, scan.height) }
                    log?.invoke("ocr done at ${now()} -> $target")
                } else if (pending == null && ocrLeft > 0 && sparseSince != null && at - sparseSince >= OCR_AFTER_SPARSE_MS) {
                    ocrLeft--
                    sparseSince = null
                    log?.invoke("ocr at $at")
                    // Text recognition waits for the image to settle, and with a moving splash screen it can wait tens of seconds: give up when time is up; errors also count as nothing recognized (cancellation and app access refusals are still thrown as before)
                    ocr = side.async { withTimeoutOrNull(OCR_TIMEOUT_MS) { screenAttempt { screen.readVisibleText() } } }
                }
                if (target == null) { wake.next(POLL_MS); continue }
            }
            val t = target ?: continue
            val before = tapped.count { it.x == t.x && it.y == t.y }
            // Tapped twice at the same spot with no reaction (the button ignores clicks, so only the countdown will do): stop tapping
            if (before >= 2) break
            // The first time use an accessibility click (fastest); the second time at the same spot use a real gesture
            if (node != null && before == 0) {
                if (!screen.clickSkip(node.key)) screen.tapSkip(t.x, t.y)
            } else screen.tapSkip(t.x, t.y)
            recall.tapped(node)
            tapped += t
            log?.invoke("tap $t at ${now()}")
            ocr?.cancel()
            ocr = null
            n = -1
            loadedAt = null
            screen.awaitChange(TAP_SETTLE_MS)
            waitUntil = now() + AFTER_TAP_MS
            sparseSince = null
        }
        return Result(tapped)
    }
}
