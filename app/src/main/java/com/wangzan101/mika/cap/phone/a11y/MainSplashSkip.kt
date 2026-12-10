// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.a11y

import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.util.Log
import android.view.Display
import android.view.WindowManager
import com.wangzan101.mika.core.cap.phone.SplashAdSkipper
import com.wangzan101.mika.core.screen.uistate.SkipScan
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Skips splash ads when the user opens an app themselves: when a new app comes up on the main screen (cold start or back from the background), watch for [WATCH_MS] and check once whenever the UI changes,
 * using the same targeted search ([SplashScan]) and rules ([SplashAdSkipper.watch]) as on Mika's screen; tap "跳过" (Skip) once it appears.
 * [allowed] says whether this package may be touched (not when the switch is off, the user has blocked this app, or a verification code is being filled in).
 */
internal class MainSplashSkip(private val service: ScreenAccessibility, private val allowed: (String) -> Boolean) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val changed = Channel<Unit>(Channel.CONFLATED)
    private var last: String? = null
    private var watch: Job? = null

    /** Switching to these packages does not count as opening an app: Mika itself, the system UI, the home screen. */
    private val ignored: Set<String> by lazy {
        val home = service.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
            .mapNotNull { it.activityInfo?.packageName }
        setOf(service.packageName, "com.android.systemui", "android") + home
    }

    private val scan = SplashScan(
        windows = { service.windowsOn(Display.DEFAULT_DISPLAY) },
        size = ::mainSize,
        clickNode = { n ->
            val target = generateSequence(n) { it.parent }.take(CLICK_PARENTS).firstOrNull { it.isClickable && it.isEnabled }
            target?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) == true || run {
                val r = Rect().also(n::getBoundsInScreen)
                tap(r.centerX(), r.centerY())
            }
        },
    )

    private val port = object : SplashAdSkipper.Port {
        override suspend fun skipScan(thorough: Boolean, ids: List<String>): SkipScan? = scan.scan(thorough, ids)
        override val memory = SplashButtons.of(service)
        override suspend fun clickSkip(key: Int) = scan.click(key)
        override suspend fun tap(x: Int, y: Int) { this@MainSplashSkip.tap(x, y) }
        override suspend fun settle(ms: Long) = delay(ms)
        override fun changes() = service.eventsFor(Display.DEFAULT_DISPLAY).filter { it.eventType and AndroidScreen.IGNORED_EVENTS == 0 }.map { }
    }

    init {
        scope.launch {
            for (u in changed) {
                val top = ScreenReader.topPackage(service.windowsOn(Display.DEFAULT_DISPLAY)) ?: continue
                if (top == last) continue
                last = top
                watch?.cancel()
                if (top in ignored || !allowed(top)) continue
                watch = SplashAdSkipper.watch(scope, port, top, WATCH_MS) { Log.i(TAG, "skipped splash ad in $top: ${it.label}") }
            }
        }
    }

    /** A window changed on the main screen (a new page opened, a different app); only a signal, the windows are read in the background. */
    fun onWindowState() { changed.trySend(Unit) }

    fun close() = scope.cancel()

    private suspend fun tap(x: Int, y: Int): Boolean =
        service.gesture(Display.DEFAULT_DISPLAY, Path().apply { moveTo(x.toFloat(), y.toFloat()) }, TAP_MS)

    private fun mainSize(): Pair<Int, Int> {
        val wm = service.getSystemService(WindowManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) wm.maximumWindowMetrics.bounds.let { return it.width() to it.height() }
        val m = android.util.DisplayMetrics()
        @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(m)
        return m.widthPixels to m.heightPixels
    }

    companion object {
        private const val TAG = "MikaSplash"
        /** How long to watch after switching to an app: cold-start ads usually show within three or four seconds, some only pop up after the home page appears, and on the main screen with a busy phone it takes six or seven seconds (watch for ten seconds, same as GKD). */
        const val WATCH_MS = 10_000L
        private const val TAP_MS = 50L
        private const val CLICK_PARENTS = 5
    }
}
