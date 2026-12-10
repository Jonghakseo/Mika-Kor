// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.calls

import org.junit.Assert.assertEquals
import org.junit.Test

class CallNotificationIdsTest {
    /** A notification with the same ID posted later replaces the earlier one: the notifications that coexist during a call each use their own ID. */
    @Test fun standbyAndOwnerAskUseTheirOwnIds() {
        val ids = mapOf(
            "CallStandbyService" to CallStandbyService.NOTIFICATION_ID,
            "OwnerAskNotifier" to OwnerAskNotifier.NOTIFICATION_ID,
        )
        assertEquals(ids.toString(), ids.size, ids.values.toSet().size)
    }
}
