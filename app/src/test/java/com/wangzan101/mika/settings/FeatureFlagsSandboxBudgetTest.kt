// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings

import org.junit.Assert.assertEquals
import org.junit.Test

/** Total sandbox command time per task: 30 minutes by default, only those levels are accepted, other values count as the default. */
class FeatureFlagsSandboxBudgetTest {
    @Test fun defaultsToThirtyMinutesAndKeepsOnlyKnownTiers() {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        val flags = FeatureFlags(prefs)
        assertEquals(30, flags.sandboxBudgetMinutes())
        flags.setSandboxBudgetMinutes(120)
        assertEquals(120, flags.sandboxBudgetMinutes())
        flags.setSandboxBudgetMinutes(30)
        assertEquals(30, flags.sandboxBudgetMinutes())
        // Values not among the levels (edited by hand, or a level removed later) count as the default
        flags.setSandboxBudgetMinutes(45)
        assertEquals(30, flags.sandboxBudgetMinutes())
        prefs.edit().putInt("sandbox_budget_limit_minutes", 7).commit()
        assertEquals(30, flags.sandboxBudgetMinutes())
    }
}
