// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.miniapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The steps of deleting a mini app: first withdraw the schedules, and if that fails do not delete at all; if the capsule slot can't be removed, only record it and delete anyway. */
class MiniAppDeleteTest {
    @Test fun stepsRunInOrder() {
        val done = mutableListOf<String>()
        val err = MiniApps.deleteSteps({ done += "feeds" }, { done += "shortcut" }, { done += "capsule" }, { done += "store" })
        assertEquals(listOf("feeds", "shortcut", "capsule", "store"), done)
        assertNull(err)
    }

    @Test fun feedsThatCannotBeRemovedStopTheDelete() {
        // If the schedules can't be withdrawn but storage is deleted anyway, the schedules keep running against a mini app that "is gone": do not delete at all, throw
        val done = mutableListOf<String>()
        val thrown = runCatching {
            MiniApps.deleteSteps({ error("triggers file locked") }, { done += "shortcut" }, { done += "capsule" }, { done += "store" })
        }.exceptionOrNull()
        assertEquals("triggers file locked", thrown?.message)
        assertEquals(emptyList<String>(), done)
    }

    @Test fun capsuleFailureStillDeletes() {
        // The capsule slot already falls back to "is gone" when opened: failing to remove it does not block the deletion, it is handed back to be logged
        val done = mutableListOf<String>()
        val err = MiniApps.deleteSteps({ done += "feeds" }, { done += "shortcut" }, { error("prefs") }, { done += "store" })
        assertEquals(listOf("feeds", "shortcut", "store"), done)
        assertTrue(err is IllegalStateException)
    }
}
