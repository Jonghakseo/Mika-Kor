// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.a11y

import android.view.accessibility.AccessibilityNodeInfo

// Traversal of the accessibility node tree: each call site passes its own limit. The sequences are lazy and stop once something is found, without fetching extra parents or children.

/** Ancestors going up (excluding self), nearest first, at most [max]; stops at the root. */
internal fun AccessibilityNodeInfo.ancestors(max: Int): Sequence<AccessibilityNodeInfo> =
    generateSequence(parent) { it.parent }.take(max)

/** Self, then up to [maxUp] levels of ancestors. */
internal fun AccessibilityNodeInfo.selfAndAncestors(maxUp: Int): Sequence<AccessibilityNodeInfo> =
    generateSequence(this) { it.parent }.take(maxUp + 1)

/** Self and the nodes below, level by level (breadth-first), visiting at most [max]. */
internal fun AccessibilityNodeInfo.breadthFirst(max: Int): Sequence<AccessibilityNodeInfo> = sequence {
    val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(this@breadthFirst) }
    var visited = 0
    while (queue.isNotEmpty() && visited++ < max) {
        val n = queue.removeFirst()
        yield(n)
        for (i in 0 until n.childCount) n.getChild(i)?.let(queue::add)
    }
}
