// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.setup

import android.os.Build
import androidx.annotation.StringRes
import com.wangzan101.mika.R
import com.wangzan101.mika.core.device.DeviceProfile
import com.wangzan101.mika.core.device.VendorFamily

/**
 * A "where to change it" line attached when granting permissions or changing system settings over the debugging connection fails. Many systems have an extra security switch in "Developer options";
 * while it is off (or on), the shell identity can't grant permissions or write settings, or granted permissions are revoked after a reboot.
 * Name that switch by vendor family ([DeviceProfile.family]); unrecognized ones get a generic hint.
 * To add a brand: add a line for that family in [hintFor], and add the text to strings_recovery.xml for each language.
 */
object ShellGrantHints {
    @StringRes
    fun hintFor(manufacturer: String? = Build.MANUFACTURER, brand: String? = Build.BRAND): Int =
        when (DeviceProfile.family(manufacturer, brand)) {
            // ColorOS / OxygenOS / realme UI: "Disable permission monitoring" in Developer options
            VendorFamily.Oplus -> R.string.rec_hint_oplus
            // MIUI / HyperOS: "USB debugging (Security settings)" in Developer options
            VendorFamily.Xiaomi -> R.string.rec_hint_xiaomi
            else -> R.string.rec_hint_generic
        }
}
