// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.miniapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The ID of the home screen shortcut: always the same for the same mini app (adding it again updates that one, deleting can disable it by ID), and different mini apps do not collide. */
class MiniAppShortcutsTest {
    @Test fun shortcutIdIsStable() {
        assertEquals("miniapp:ledger-3f9a", MiniAppShortcuts.shortcutId("ledger-3f9a"))
        assertEquals(MiniAppShortcuts.shortcutId("ledger-3f9a"), MiniAppShortcuts.shortcutId("ledger-3f9a"))
        assertNotEquals(MiniAppShortcuts.shortcutId("ledger-3f9a"), MiniAppShortcuts.shortcutId("ledger-3f9b"))
    }

    @Test fun eachMiniAppIsItsOwnRecentsDocument() {
        // The system finds the "existing document task" by the intent's data (documentLaunchMode=intoExisting), not by identifier:
        // when data is empty for all, opening a second mini app gets merged into the first one's task and still shows the first. Each mini app's data must differ and be the same every time
        assertEquals("mika-miniapp://app/ledger-3f9a", MiniAppActivity.documentData("ledger-3f9a"))
        assertEquals(MiniAppActivity.documentData("ledger-3f9a"), MiniAppActivity.documentData("ledger-3f9a"))
        assertNotEquals(MiniAppActivity.documentData("ledger-3f9a"), MiniAppActivity.documentData("price-9c12"))
    }

    @Test fun fallbackIconUsesTheFirstLetter() {
        // Without icon.png, draw the first character of the name; an empty name uses "小"
        assertEquals("记", MiniAppShortcuts.letter("记账本"))
        assertEquals("L", MiniAppShortcuts.letter(" ledger"))
        assertEquals("小", MiniAppShortcuts.letter("  "))
        // Characters of two chars such as emoji are not split
        assertEquals("📒", MiniAppShortcuts.letter("📒 账本"))
    }

    @Test fun iconDecodeRejectsAbsurdSizesAndSamplesDown() {
        // Do not decode when the size can't be read or the side length is absurd (even a small PNG can declare tens of thousands of pixels)
        assertNull(MiniAppShortcuts.sampleSize(0, 0))
        assertNull(MiniAppShortcuts.sampleSize(-1, 192))
        assertNull(MiniAppShortcuts.sampleSize(MiniAppShortcuts.MAX_ICON_SIDE + 1, 192))
        assertNull(MiniAppShortcuts.sampleSize(192, 50_000))
        // Normal sizes and ones smaller than the target are decoded as is
        assertEquals(1, MiniAppShortcuts.sampleSize(192, 192))
        assertEquals(1, MiniAppShortcuts.sampleSize(64, 64))
        assertEquals(1, MiniAppShortcuts.sampleSize(383, 383))
        // Large ones are scaled down to the smallest step where both sides are not below 192
        assertEquals(2, MiniAppShortcuts.sampleSize(384, 384))
        assertEquals(2, MiniAppShortcuts.sampleSize(512, 512))
        assertEquals(16, MiniAppShortcuts.sampleSize(4096, 4096))
        // Long and thin: the short side needs no scaling, but the pixel count must be brought within the limit
        val s = MiniAppShortcuts.sampleSize(4096, 300)!!
        assertTrue((4096L / s) * (300 / s) <= MiniAppShortcuts.MAX_DECODED_PIXELS)
        // Any size within bounds decodes to no more than the limit
        for (w in listOf(1, 191, 192, 1000, 2049, 4096)) for (h in listOf(1, 192, 777, 4096)) {
            val k = MiniAppShortcuts.sampleSize(w, h)!!
            assertTrue("$w x $h / $k", (w / k).toLong() * (h / k) <= MiniAppShortcuts.MAX_DECODED_PIXELS)
        }
    }
}
