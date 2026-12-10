// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.takeover

import android.view.Display
import android.view.accessibility.AccessibilityEvent

/** What the user did on the main screen at the moment of handing back: the number of actions and which page it stopped on (null if unavailable). [url] is the final address when a web takeover is handed back; null for an app takeover. */
data class HandoverActivity(val inputCount: Int, val stoppedAt: String?, val url: String? = null)

/**
 * During a takeover, counts the user's taps, inputs and scrolls on [packageName] on the main screen. One swipe sends many scroll events in a row,
 * so those less than [MERGE_MS] apart count as one; consecutive text changes in the same input field likewise. A burst counts for at most [BURST_CAP_MS],
 * and the part beyond that counts as another one, so long swiping or typing doesn't record just 1. Also records the short name of the Activity the package last switched to, used when no page title is available.
 * Events come from the coroutine of the accessibility callbacks and reads come from the hand-back coroutine, hence the lock.
 */
class HandoverActivityCounter(val packageName: String) {
    private var count = 0
    private var scrollBurst: Burst? = null
    private var typingBurst: Burst? = null
    private var typingSource: Any? = null
    private var activity: String? = null

    val inputCount: Int @Synchronized get() = count
    val lastActivity: String? @Synchronized get() = activity

    @Synchronized
    fun onEvent(displayId: Int, eventPackage: CharSequence?, eventType: Int, className: CharSequence?, timeMs: Long, source: Any? = null) {
        if (displayId != Display.DEFAULT_DISPLAY || eventPackage?.toString() != packageName) return
        when (eventType) {
            AccessibilityEvent.TYPE_VIEW_CLICKED -> count++
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                // A different input field means a new one
                if (typingSource != source) typingBurst = null
                typingSource = source
                typingBurst = advance(typingBurst, timeMs)
            }
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> scrollBurst = advance(scrollBurst, timeMs)
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ->
                className?.toString()?.substringAfterLast('.')?.takeIf { it.isNotEmpty() }?.let { activity = it }
        }
    }

    private class Burst(val startAt: Long, var lastAt: Long)

    private fun advance(burst: Burst?, timeMs: Long): Burst {
        if (burst != null && timeMs - burst.lastAt < MERGE_MS && timeMs - burst.startAt < BURST_CAP_MS) {
            burst.lastAt = timeMs
            return burst
        }
        count++
        return Burst(timeMs, timeMs)
    }

    companion object {
        const val MERGE_MS = 1_000L
        const val BURST_CAP_MS = 5_000L
    }
}

/**
 * "Where it stopped": the window title is often just the app name, so then the page (Activity) short name is used; only when both exist and differ are they joined;
 * when there is no title, the page short name is used.
 */
fun stoppedAt(title: String?, appLabel: String?, activity: String?): String? {
    val t = title?.takeIf { it.isNotBlank() }
    if (t == null || t == appLabel) return activity ?: t
    return t
}
