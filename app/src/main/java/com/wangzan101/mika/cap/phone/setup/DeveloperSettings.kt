// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.setup

import android.content.ContentResolver
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings

/**
 * The system switches the setup guide checks, and the Intents that jump to the matching settings pages.
 * "USB debugging" and "Wireless debugging" have no public jump entry: open Developer options and highlight that row the way stock Settings does; phones that don't recognize this argument stay at the top of Developer options.
 */
object DeveloperSettings {
    /** Stock global setting; not a public constant, read by name. */
    const val ADB_WIFI_ENABLED = "adb_wifi_enabled"
    /** Key of the "Wireless debugging" row in stock Developer options, used for highlighting. */
    private const val WIRELESS_DEBUGGING_KEY = "toggle_adb_wireless"
    /** Key of the "USB debugging" row in stock Developer options. */
    private const val USB_DEBUGGING_KEY = "enable_adb"
    private const val EXTRA_FRAGMENT_ARG_KEY = ":settings:fragment_args_key"
    private const val EXTRA_SHOW_FRAGMENT_ARGS = ":settings:show_fragment_args"

    val developerOptionsUri: Uri = Settings.Global.getUriFor(Settings.Global.DEVELOPMENT_SETTINGS_ENABLED)
    val wirelessDebuggingUri: Uri = Settings.Global.getUriFor(ADB_WIFI_ENABLED)
    val usbDebuggingUri: Uri = Settings.Global.getUriFor(Settings.Global.ADB_ENABLED)

    fun developerOptions(cr: ContentResolver): Boolean =
        Settings.Global.getInt(cr, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1

    /** When this setting was never written (never turned on), count it as off; on phones that report it wrong, the setup guide's "It's on, next" is the catch-all. */
    fun wirelessDebugging(cr: ContentResolver): Boolean = Settings.Global.getInt(cr, ADB_WIFI_ENABLED, 0) == 1

    /**
     * The system has no Wireless debugging setting. Stock Android (from Android 11) always writes this setting as 0 or 1 at boot to match the current state, so it can be read whether on or off;
     * if it is never there, the system doesn't ship Wireless debugging. An error while reading (the system doesn't allow it) gives no verdict and counts as present.
     */
    fun wirelessDebuggingMissing(cr: ContentResolver): Boolean =
        runCatching { Settings.Global.getString(cr, ADB_WIFI_ENABLED) == null }.getOrDefault(false)

    /**
     * The system can't open the "Developer options" page: no page handles the Intent that jumps there (some runtime environments don't ship Android's system Settings).
     * If it can't be queried (the system doesn't allow it), give no verdict and count it as present.
     */
    fun developerOptionsPageMissing(pm: PackageManager): Boolean =
        runCatching { pm.resolveActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS), 0) == null }.getOrDefault(false)

    /**
     * Write the Wireless debugging switch to on (requires the permission to modify system settings). Returns false when the write is rejected (throws or returns false);
     * after the write the system may flip it back right away (see [com.wangzan101.mika.core.device.shell.WirelessDebuggingAutoOn]), so the caller reads it again.
     */
    fun turnOnWirelessDebugging(cr: ContentResolver): Boolean = runCatching { writeWirelessDebuggingOn(cr) }.getOrDefault(false)

    /** Same as [turnOnWirelessDebugging], except that a rejected write throws, so the reason the system gives can be shown in the UI. */
    fun writeWirelessDebuggingOn(cr: ContentResolver): Boolean = Settings.Global.putInt(cr, ADB_WIFI_ENABLED, 1)

    /**
     * Write the Wireless debugging switch to off (requires the permission to modify system settings, the same path as turning it on).
     * Only turns off the switch without unpairing: the pairing key, port cache and the system's authorization record all remain,
     * so when it is turned on again the paired connection reconnects directly without pairing again. Returns false when the write is rejected.
     */
    fun turnOffWirelessDebugging(cr: ContentResolver): Boolean =
        runCatching { Settings.Global.putInt(cr, ADB_WIFI_ENABLED, 0) }.getOrDefault(false)

    fun usbDebugging(cr: ContentResolver): Boolean = Settings.Global.getInt(cr, Settings.Global.ADB_ENABLED, 0) == 1

    /** "About phone", where the build number is (on some phones it is in "Software information" under it). */
    fun aboutPhone(): List<Intent> = listOf(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS), Intent(Settings.ACTION_SETTINGS))

    fun developerOptionsPage(): List<Intent> = listOf(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS), Intent(Settings.ACTION_SETTINGS))

    fun usbDebuggingPage(): List<Intent> = highlighted(USB_DEBUGGING_KEY)

    fun wirelessDebuggingPage(): List<Intent> = highlighted(WIRELESS_DEBUGGING_KEY)

    private fun highlighted(key: String): List<Intent> {
        val highlight = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            .putExtra(EXTRA_FRAGMENT_ARG_KEY, key)
            .putExtra(EXTRA_SHOW_FRAGMENT_ARGS, Bundle().apply { putString(EXTRA_FRAGMENT_ARG_KEY, key) })
        return listOf(highlight) + developerOptionsPage()
    }

    fun wifiPage(): List<Intent> = listOf(Intent(Settings.ACTION_WIFI_SETTINGS), Intent(Settings.ACTION_SETTINGS))
}
