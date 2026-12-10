// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.device

import android.os.Build
import com.wangzan101.mika.core.device.DeviceProfile
import com.wangzan101.mika.core.device.VendorFamily
import java.util.concurrent.TimeUnit

/** This phone's [DeviceProfile]: reads Build fields and system properties and hands them to core to decide; read only once per process. */
object DeviceProfiles {
    private const val PROPERTY_TIMEOUT_MS = 500L

    /** Only looks at manufacturer and brand, no system properties, so it can be used on the main thread too. */
    val family: VendorFamily by lazy { DeviceProfile.family(Build.MANUFACTURER, Build.BRAND, Build.PRODUCT) }

    /** The full profile with system skin and version; the first call starts a getprop process, so fetch it on a background thread. */
    val current: DeviceProfile by lazy {
        DeviceProfile.resolve(Build.MANUFACTURER, Build.BRAND, Build.PRODUCT, Build.DISPLAY, Build.VERSION.INCREMENTAL, ::readProperty)
    }

    private fun readProperty(name: String): String? = runCatching {
        val process = ProcessBuilder("/system/bin/getprop", name).start()
        try {
            if (!process.waitFor(PROPERTY_TIMEOUT_MS, TimeUnit.MILLISECONDS) || process.exitValue() != 0) return@runCatching null
            process.inputStream.bufferedReader().use { it.readLine() }
        } finally {
            process.destroy()
        }
    }.getOrNull()
}
