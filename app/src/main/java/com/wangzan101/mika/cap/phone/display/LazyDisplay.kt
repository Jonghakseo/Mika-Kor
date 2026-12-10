// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.display

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * A virtual display built only when needed: [get] builds it the first time the task opens an app or uses a system command or event tool, and it stays the same one afterwards; a pure chat task never builds one.
 * [width] and [height] are the size of the display to be built; before it exists, screen reading reports these as the size.
 * The generic type only lets unit tests swap in a fake; in the product it is [LazyAgentDisplay].
 */
class LazyDisplay<T : Any>(width: Int, height: Int, private val sizeOf: ((T) -> Pair<Int, Int>)? = null, private val create: suspend () -> T) {
    private val initialWidth = width
    private val initialHeight = height
    val width: Int get() = made?.let { sizeOf?.invoke(it)?.first } ?: initialWidth
    val height: Int get() = made?.let { sizeOf?.invoke(it)?.second } ?: initialHeight
    private val lock = Mutex()
    @Volatile private var made: T? = null

    /** The display already built; null if not built yet. Does not build it. */
    val current: T? get() = made

    /** Get the display, building it on the first call; a failed build throws, and the next call retries. */
    suspend fun get(): T = made ?: lock.withLock { made ?: create().also { made = it } }
}

typealias LazyAgentDisplay = LazyDisplay<AgentDisplay>
