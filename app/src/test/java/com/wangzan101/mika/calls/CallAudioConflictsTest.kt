// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.calls

import com.wangzan101.mika.calls.CallAudioConflicts.Vendor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallAudioConflictsTest {
    private fun record(report: CallAudioReport? = null, failed: Boolean = false) = CallRecord(
        "id", "10086", CallDirection.OUTGOING, 0L, 1L, "通话已结束", emptyList(), audioReport = report, audioFailed = failed,
    )
    private fun report(speech: Long = 0L, received: Long = 0L, pipe: Long = 0L, device: Long? = null) =
        CallAudioReport(speech, 0L, CallAudioReport.Turn.NONE, received, pipe, device)

    @Test
    fun xiaomiFamilyIsRecognisedByManufacturerOrBrand() {
        assertEquals(Vendor.XIAOMI, CallAudioConflicts.vendor("Xiaomi", "Xiaomi"))
        assertEquals(Vendor.XIAOMI, CallAudioConflicts.vendor("Xiaomi", "Redmi"))
        assertEquals(Vendor.XIAOMI, CallAudioConflicts.vendor("unknown", "POCO"))
        assertEquals(Vendor.GENERIC, CallAudioConflicts.vendor("HONOR", "HONOR"))
        assertEquals(Vendor.GENERIC, CallAudioConflicts.vendor(null, null))
    }

    @Test
    fun oneWayCallsAreFlaggedWhicheverDirectionIsMissing() {
        // The audio bridge broke midway
        assertTrue(CallAudioConflicts.oneWay(record(failed = true)))
        // Mika spoke but never once heard the other party speak
        assertTrue(CallAudioConflicts.oneWay(record(report(speech = 0L, received = 4_000L, pipe = 4_000L, device = 4_000L))))
        // Mika's voice was written out, but the call received not a single byte
        assertTrue(CallAudioConflicts.oneWay(record(report(speech = 2L, received = 4_000L, pipe = 4_000L, device = 0L))))
    }

    @Test
    fun twoWayCallsAndCallsWithoutAudioAreNotFlagged() {
        assertFalse(CallAudioConflicts.oneWay(record(report(speech = 3L, received = 4_000L, pipe = 4_000L, device = 4_000L))))
        assertFalse(CallAudioConflicts.oneWay(record()))
        assertFalse(CallAudioConflicts.oneWay(record(report(speech = 1L, device = null))))
    }
}
