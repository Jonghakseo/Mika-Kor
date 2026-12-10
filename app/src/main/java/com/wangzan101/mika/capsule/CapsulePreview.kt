// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.capsule

import android.graphics.Bitmap
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flow

/** Maximum frames per second for the small view on the card. */
const val PREVIEW_FPS = 5

/**
 * Frames to push to the card's small view: at most one per [intervalMs], keeping only the latest of those arriving in between; one identical to the last pushed ([same]) is not pushed.
 * Collected only while the card is expanded and cancelled when it collapses; nothing is pushed when not collected.
 */
fun <T : Any> Flow<T>.previewFrames(intervalMs: Long = 1_000L / PREVIEW_FPS, same: (T, T) -> Boolean = { a, b -> a === b }): Flow<T> = flow {
    var last: T? = null
    conflate().collect { f ->
        val prev = last
        if (prev != null && (prev === f || same(prev, f))) return@collect
        last = f
        emit(f)
        delay(intervalMs)
    }
}

/**
 * A new frame identical to the last one (the same bitmap, or same size with all pixels equal) is not pushed: the web page view gives a new copy every time.
 * On the virtual display side old frames get recycled, so check [Bitmap.isRecycled] first and never compare pixels of a recycled bitmap.
 */
fun sameFrame(a: Bitmap, b: Bitmap): Boolean =
    a === b || !a.isRecycled && !b.isRecycled && a.width == b.width && a.height == b.height && a.sameAs(b)
