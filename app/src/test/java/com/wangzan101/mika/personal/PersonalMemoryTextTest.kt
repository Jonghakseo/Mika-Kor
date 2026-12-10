// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.personal

import com.wangzan101.mika.core.learn.memory.MemoryContext
import com.wangzan101.mika.core.learn.memory.MemoryItem
import com.wangzan101.mika.core.learn.memory.MemoryKind
import com.wangzan101.mika.core.learn.memory.MemorySource
import com.wangzan101.mika.core.learn.memory.MemoryStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalMemoryTextTest {
    private fun item(i: Int, content: String, type: String = "user_said", status: MemoryStatus = MemoryStatus.active, pinned: Boolean = false) = MemoryItem(
        id = "m$i", kind = MemoryKind.fact, content = content, keywords = emptyList(),
        source = MemorySource(type, atMs = 0L), status = status, pinned = pinned, createdAt = 0L, updatedAt = i.toLong(),
    )

    // Pinned first, newest first; unapproved ones are left out; for an entry Mika concluded by itself, the mark goes at the very front
    @Test fun ordersItemsAndMarksInferredOnesUpFront() {
        val text = personalMemoryText(listOf(
            item(1, "用户喜欢喝茶"),
            item(2, "用户常在张江一带活动", type = MemoryContext.INFERRED),
            item(3, "置顶的事", pinned = true),
            item(4, "还没批准的做法", status = MemoryStatus.pending),
        ))
        assertEquals(listOf("置顶的事", PERSONAL_INFERRED_MARK + "用户常在张江一带活动", "用户喜欢喝茶"), text.lines())
    }

    // Filling up to the limit counts whole entries: each entry is either included complete (an inferred one with its mark) or not at all, never half an entry that loses "not said by the user"
    @Test fun neverCutsAnItemOrItsMarkAtTheLimit() {
        val body = "字".repeat(200)
        // After 32 entries of 200 characters each, an inferred one comes up next: the old approach cut the whole text at 6500 characters, leaving only the first 68 characters of this entry and cutting off the mark at the end
        val items = (1..32).map { item(100 - it, body) } + item(1, "归".repeat(200), type = MemoryContext.INFERRED) + (1..7).map { item(-it, body) }
        val text = personalMemoryText(items)
        assertTrue(text.length <= 6500)
        val lines = text.lines()
        assertTrue(lines.all { it == body || it == PERSONAL_INFERRED_MARK + "归".repeat(200) })
        assertFalse("归纳的那条装不下就整条不带", lines.any { it.startsWith("归") })
        // With a slightly higher limit the whole entry is included, mark first
        assertTrue(personalMemoryText(items, max = 7000).lines().any { it == PERSONAL_INFERRED_MARK + "归".repeat(200) })
    }
}
