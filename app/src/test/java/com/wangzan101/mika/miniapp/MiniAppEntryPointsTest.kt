// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.miniapp

import com.wangzan101.mika.capsule.ui.MiniAppSlotName
import com.wangzan101.mika.capsule.ui.miniAppSlotName
import com.wangzan101.mika.core.miniapp.AppOrigin
import com.wangzan101.mika.core.miniapp.MiniAppEntry
import com.wangzan101.mika.miniapp.ui.recent
import org.junit.Assert.assertEquals
import org.junit.Test

/** Mini apps at entry points: the order in the sidebar and list page; what the slot pinned on the capsule shortcuts settings page is called. */
class MiniAppEntryPointsTest {
    private fun entry(id: String, createdMs: Long, usedMs: Long) =
        MiniAppEntry(id, id, 1, createdMs, createdMs, usedMs, AppOrigin.Own)

    @Test fun recentlyUsedFirstThenNewest() {
        val apps = listOf(
            entry("old-unused", createdMs = 100, usedMs = 0),
            entry("used-early", createdMs = 50, usedMs = 300),
            entry("new-unused", createdMs = 200, usedMs = 0),
            entry("used-late", createdMs = 10, usedMs = 900),
        )
        // Used ones with the most recently used first; never-used ones after them, newest created first
        assertEquals(listOf("used-late", "used-early", "new-unused", "old-unused"), recent(apps).map { it.id })
        // Independent of the order passed in
        assertEquals(recent(apps).map { it.id }, recent(apps.reversed()).map { it.id })
        assertEquals(emptyList<MiniAppEntry>(), recent(emptyList()))
    }

    @Test fun pinnedSlotNameSaysWhenTheAppIsGone() {
        val names = mapOf("ledger-3f9a" to "账本")
        // The registry has not been read yet: fall back to "Mini app", do not treat it as deleted
        assertEquals(MiniAppSlotName.Loading, miniAppSlotName("ledger-3f9a", null))
        assertEquals(MiniAppSlotName.Named("账本"), miniAppSlotName("ledger-3f9a", names))
        // Read, but it is not there: say explicitly that it was deleted
        assertEquals(MiniAppSlotName.Deleted, miniAppSlotName("parcel-0b1c", names))
        assertEquals(MiniAppSlotName.Deleted, miniAppSlotName(null, names))
        assertEquals(MiniAppSlotName.Deleted, miniAppSlotName("ledger-3f9a", emptyMap()))
    }
}
