// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnimationHoldTest {
    private class FakeSettings(vararg start: Pair<String, String?>) : GlobalSettingPort {
        val values = mutableMapOf(*start)
        var failWrites = false
        override fun read(key: String) = values[key]
        override fun write(key: String, value: String?): Boolean {
            if (failWrites) return false
            if (value == null) values.remove(key) else values[key] = value
            return true
        }
    }

    private val w = AnimationHold.KEYS[0]
    private val t = AnimationHold.KEYS[1]
    private val a = AnimationHold.KEYS[2]

    /** Before turning them off, record the original values (null for ones never set); on restore write them back one by one, delete the ones never set, and clear the record when done. */
    @Test fun holdSavesOriginalsAndRestoreWritesThemBack() {
        val s = FakeSettings(w to "1.0", t to "0.5")
        val store = MemoryMarker()
        val hold = AnimationHold(s, store)
        assertTrue(hold.hold())
        assertEquals(listOf("0", "0", "0"), AnimationHold.KEYS.map { s.values[it] })
        assertEquals(mapOf(w to "1.0", t to "0.5", a to null), store.load())
        assertTrue(hold.restore())
        assertEquals(mapOf(w to "1.0", t to "0.5"), s.values)
        assertNull(store.load())
    }

    /** A second task also turns them off: it does not overwrite the original values the first one recorded. */
    @Test fun secondHoldKeepsFirstOriginals() {
        val s = FakeSettings(w to "1", t to "1", a to "1")
        val store = MemoryMarker()
        AnimationHold(s, store).hold()
        AnimationHold(s, store).hold()
        assertEquals(mapOf(w to "1", t to "1", a to "1"), store.load())
    }

    /** The user already has them all off: record nothing, change nothing, and don't touch them on restore either. */
    @Test fun alreadyOffIsLeftAlone() {
        val s = FakeSettings(w to "0", t to "0.0", a to "0")
        val store = MemoryMarker()
        val hold = AnimationHold(s, store)
        assertTrue(hold.hold())
        assertNull(store.load())
        assertFalse(hold.holding)
        assertTrue(hold.restore())
    }

    /** Values that can't be written back stay in the record for another try later; ones the user changed during the task are left alone. */
    @Test fun failedRestoreStaysForLaterAndUserChangesWin() {
        val s = FakeSettings(w to "1", t to "1", a to "1")
        val store = MemoryMarker()
        val hold = AnimationHold(s, store)
        hold.hold()
        s.values[w] = "1.5"
        s.failWrites = true
        assertFalse(hold.restore())
        assertEquals(mapOf(t to "1", a to "1"), store.load())
        s.failWrites = false
        assertTrue(hold.restore())
        assertEquals(mapOf(w to "1.5", t to "1", a to "1"), s.values)
        assertNull(store.load())
    }
}
