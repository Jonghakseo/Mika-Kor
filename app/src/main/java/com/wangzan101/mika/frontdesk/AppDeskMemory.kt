// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.frontdesk

import com.wangzan101.mika.core.learn.memory.MemoryIndex
import com.wangzan101.mika.core.learn.memory.MemoryItem
import com.wangzan101.mika.core.model.takeWhole
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull

/** At most this many characters in total of relevant memories go into the front desk context. */
const val DESK_MEMORY_MAX_CHARS = 1_500

/** At most this many relevant memories are taken per message. */
private const val DESK_MEMORY_ITEMS = 5

/** How long one memory lookup may wait at most; when reading the memory file hangs, only this part is missing and the front desk talks as usual. */
const val DESK_MEMORY_TIMEOUT_MS = 3_000L

/**
 * Relevant memories for each of the user's own words at the front desk: when the memory master switch ([enabled]) is on, search by this message, one per line, total length within [DESK_MEMORY_MAX_CHARS];
 * null when the switch is off, nothing was found, or nothing was read within [timeoutMs]. Only reads local memory, no network.
 */
class AppDeskMemory(
    private val enabled: () -> Boolean,
    private val items: () -> List<MemoryItem>,
    private val timeoutMs: Long = DESK_MEMORY_TIMEOUT_MS,
) {
    suspend fun recall(text: String): String? {
        if (!enabled()) return null
        return withTimeoutOrNull(timeoutMs) {
            runInterruptible(Dispatchers.IO) { render(MemoryIndex(items()).search(text, DESK_MEMORY_ITEMS).map { it.first }) }
        }
    }

    private fun render(found: List<MemoryItem>): String? {
        val out = StringBuilder()
        for (item in found) {
            val line = "- " + item.content
            val next = if (out.isEmpty()) line else "\n$line"
            if (out.length + next.length > DESK_MEMORY_MAX_CHARS) {
                // When the first one is already too long, it is truncated and put in; others that don't fit are left out.
                if (out.isEmpty()) out.append(line.takeWhole(DESK_MEMORY_MAX_CHARS))
                break
            }
            out.append(next)
        }
        return out.toString().ifBlank { null }
    }
}
