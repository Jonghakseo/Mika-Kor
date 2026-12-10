// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.calls

import android.content.Context
import android.os.Build
import com.wangzan101.mika.R
import com.wangzan101.mika.core.device.DeviceProfile
import com.wangzan101.mika.core.device.VendorFamily

/**
 * Built-in phone features such as call recording and AI call assistants grab the call audio first (Android generally lets only one party record a call at a time),
 * so Mika gets audio in only one direction: it can't hear the other party, or the other party can't hear Mika. Mika can't tell that someone else is holding the call audio,
 * so it asks the user to turn them off on the settings screen, in call records that look one-way, and in the phone status; when the brand is recognized, the exact settings are named.
 */
internal object CallAudioConflicts {
    enum class Vendor { GENERIC, XIAOMI }

    fun vendor(manufacturer: String? = Build.MANUFACTURER, brand: String? = Build.BRAND): Vendor =
        if (DeviceProfile.family(manufacturer, brand) == VendorFamily.Xiaomi) Vendor.XIAOMI else Vendor.GENERIC

    /** This call looks like it only worked in one direction: the call audio broke off midway, Mika spoke but never once heard the other party, or Mika's voice was not taken by the call. */
    fun oneWay(record: CallRecord): Boolean {
        if (record.audioFailed) return true
        val r = record.audioReport ?: return false
        return (r.receivedAudioBytes > 0L && r.speechStarts == 0L) || (r.pipeWrittenBytes > 0L && r.deviceAcceptedBytes == 0L)
    }

    fun hint(context: Context, vendor: Vendor = vendor()): String {
        val generic = context.getString(R.string.calls_audio_conflict_hint)
        return when (vendor) {
            Vendor.XIAOMI -> generic + "\n" + context.getString(R.string.calls_audio_conflict_hint_xiaomi)
            Vendor.GENERIC -> generic
        }
    }
}
