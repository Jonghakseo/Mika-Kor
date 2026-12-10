// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Longest run time for scheduled tasks: no limit by default, only those choices are accepted, other values count as no limit. */
class FeatureFlagsTriggerRunTest {
    @Test fun defaultsToNoLimitAndKeepsOnlyKnownChoices() {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        val flags = FeatureFlags(prefs)
        assertNull(flags.triggerRunMinutes())
        flags.setTriggerRunMinutes(30)
        assertEquals(30, flags.triggerRunMinutes())
        flags.setTriggerRunMinutes(null)
        assertNull(flags.triggerRunMinutes())
        // Values not among the levels (edited by hand, or a level removed later) count as no limit
        flags.setTriggerRunMinutes(45)
        assertNull(flags.triggerRunMinutes())
        prefs.edit().putInt("trigger_run_limit_minutes", 7).commit()
        assertNull(flags.triggerRunMinutes())
    }
}
