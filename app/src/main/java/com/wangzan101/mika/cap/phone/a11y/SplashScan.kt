// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.a11y

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.wangzan101.mika.core.screen.uistate.SkipNode
import com.wangzan101.mika.core.screen.uistate.SkipScan
import com.wangzan101.mika.core.screen.uistate.normalize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Targeted search for splash ads (see [com.wangzan101.mika.core.screen.uistate.ScreenPort.skipScan]).
 * Uses findAccessibilityNodeInfosByText / ByViewId to have the system search inside the app process and return only the matched controls, instead of pulling over the whole tree;
 * a splash page takes a few milliseconds per scan, and even a large page only a hundred or two milliseconds. The idea draws on GKD's fastQuery and Android-Touch-Helper; the code is our own.
 */
internal class SplashScan(
    /** Windows on this display; null when the display doesn't exist yet. */
    private val windows: () -> List<AccessibilityWindowInfo>?,
    /** Width and height of the display (pixels). */
    private val size: () -> Pair<Int, Int>,
    /** Clicks this control (or its clickable ancestor); failing that, taps its center with a gesture. */
    private val clickNode: suspend (AccessibilityNodeInfo) -> Boolean,
) {
    /** Mika's own screen (the one where the task opens apps). */
    constructor(screen: AndroidScreen) : this(
        { if (screen.hasDisplay) screen.windows() else null },
        { screen.screenWidth to screen.screenHeight },
        { screen.click(it) },
    )

    private val found = ConcurrentHashMap<Int, AccessibilityNodeInfo>()

    /** The window root nodes and package name of the top app; the package name is null when it can't be read. */
    private fun roots(all: List<AccessibilityWindowInfo>): Pair<String?, List<AccessibilityNodeInfo>> {
        val roots = ScreenReader.contentWindows(all).filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.mapNotNull { it.root }
        val pkg = roots.firstOrNull()?.packageName?.toString() ?: return null to emptyList()
        return pkg to roots.filter { it.packageName?.toString() == pkg }
    }

    /** [ids]: remembered button ids of this app (full names), checked first; when a visible one matches, this round no longer checks words and generic ids. */
    suspend fun scan(thorough: Boolean, ids: List<String> = emptyList()): SkipScan? = withContext(Dispatchers.IO) {
        val all = windows() ?: return@withContext null
        val (w, h) = size()
        val (pkg, mine) = roots(all)
        var visible = emptyList<AccessibilityNodeInfo>()
        if (pkg != null && ids.isNotEmpty()) {
            val known = LinkedHashSet<AccessibilityNodeInfo>()
            for (root in mine) ids.forEach { known += root.findAccessibilityNodeInfosByViewId(it).orEmpty() }
            visible = known.filter { it.isVisibleToUser }
        }
        if (visible.isEmpty()) {
            val hits = LinkedHashSet<AccessibilityNodeInfo>()
            if (pkg != null) for (root in mine) {
                TEXTS.forEach { hits += root.findAccessibilityNodeInfosByText(it).orEmpty() }
                if (thorough) {
                    MORE_TEXTS.forEach { hits += root.findAccessibilityNodeInfosByText(it).orEmpty() }
                    IDS.map { "$pkg:id/$it" }.filter { it !in ids }.forEach { hits += root.findAccessibilityNodeInfosByViewId(it).orEmpty() }
                }
            }
            visible = hits.filter { it.isVisibleToUser }
        }
        val rect = Rect()
        found.clear()
        val nodes = visible.mapIndexed { i, n ->
            n.getBoundsInScreen(rect)
            found[i] = n
            SkipNode(
                key = i,
                text = (n.text ?: n.contentDescription)?.toString().orEmpty(),
                id = n.viewIdResourceName,
                bounds = listOf(normalize(rect.left, w), normalize(rect.top, h), normalize(rect.right, w), normalize(rect.bottom, h)),
                centerX = rect.centerX(), centerY = rect.centerY(),
            )
        }
        SkipScan(pkg, nodes, w, h)
    }

    suspend fun click(key: Int): Boolean {
        val n = found[key] ?: return false
        return withContext(Dispatchers.IO) { n.refresh() && clickNode(n) }
    }

    /** Number of visible controls that have text or are clickable; stops counting at [cap]. */
    suspend fun content(cap: Int): Int? = withContext(Dispatchers.IO) {
        val (pkg, mine) = roots(windows() ?: return@withContext null)
        if (pkg == null) return@withContext 0
        var n = 0
        for (root in mine) {
            if (n >= cap) break
            n += root.breadthFirst(MAX_VISIT).filter {
                it.isVisibleToUser && (it.isClickable || !it.text.isNullOrBlank() || !it.contentDescription.isNullOrBlank())
            }.take(cap - n).count()
        }
        n
    }

    companion object {
        /**
         * The system matches text and descriptions by "contains, case-insensitive". Each word checked needs one answer from the app's main thread (busy right after launch, tens of milliseconds each),
         * so each round checks only the two most common ones, and the rest every few rounds.
         */
        // 한국향 포크: 매 차례 보는 두 낱말을 한국 앱에서 가장 흔한 것으로 바꿨다(원본은 「跳过」「skip」).
        // 위에 적힌 대로 낱말 하나마다 앱의 메인 스레드가 한 번씩 답해야 해서, 셋으로 늘리지 않고 중국어는 몇 차례에 한 번 보는 쪽으로 옮겼다
        val TEXTS = listOf("건너뛰기", "skip")
        val MORE_TEXTS = listOf("跳过", "跳過", "关闭广告", "광고 닫기", "스킵")
        /** Skip button ids of common ad SDKs and of apps themselves (skip buttons often have no text, only an id). */
        val IDS = listOf("tt_splash_skip_btn", "skip", "skip_view", "skip_btn", "btn_skip", "tv_skip", "splash_skip", "ksad_splash_skip_view")
        /** Splash page trees are small and done within a few dozen nodes; on large pages, stop when the count reaches the cap or this many nodes have been visited. */
        const val MAX_VISIT = 300
    }
}
