// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionDenialTest {
    private val single = PermissionDenial("p", "k", "android.permission.CAMERA")
    private val pair = PermissionDenial("p", "k", "a", "b")

    /** Never denied (first time, or the last result was not recorded as a denial): even with rationale false the system dialog shows as usual, no trip to settings. */
    @Test fun neverDeniedIsNotBlockedEvenWithoutRationale() {
        assertFalse(single.isBlocked(denied = false) { false })
    }

    /** Denied, and the system no longer wants an explanation: the system will not show the dialog again, only the App info page is left. */
    @Test fun deniedWithoutRationaleIsBlocked() {
        assertTrue(single.isBlocked(denied = true) { false })
    }

    /** Denied, but the system still wants an explanation (denied once): it can still ask, not counted as blocked. */
    @Test fun deniedWithRationaleCanStillAsk() {
        assertFalse(single.isBlocked(denied = true) { true })
    }

    /** If any one permission in a group can still be asked, the system dialog still shows. */
    @Test fun anyPermissionThatCanStillBeAskedUnblocks() {
        assertFalse(pair.isBlocked(denied = true) { it == "b" })
        assertTrue(pair.isBlocked(denied = true) { false })
    }
}
