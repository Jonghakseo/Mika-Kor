// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.device.shell

/**
 * Which channel the built-in phone helper starts through.
 * [Auto] prefers Shizuku when available, and otherwise falls back to the existing root / Wireless debugging paths;
 * [WirelessDebugging] ignores Shizuku and only takes the existing route;
 * [Shizuku] only takes Shizuku and never falls back to root or Wireless debugging.
 */
enum class ShellTransport {
    Auto,
    WirelessDebugging,
    Shizuku;

    companion object {
        fun parse(raw: String?): ShellTransport {
            val normalized = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return Auto
            return entries.firstOrNull { it.name.equals(normalized, ignoreCase = true) } ?: Auto
        }
    }
}

/** The Shizuku state seen on the platform: whether it is installed, whether its service is running, whether it has granted Mika permission. */
data class ShizukuPlatformState(
    val installed: Boolean = false,
    val running: Boolean = false,
    val permissionGranted: Boolean = false,
) {
    val ready: Boolean get() = installed && running && permissionGranted

    fun failure(): BuiltinShellFailure = when {
        !installed -> BuiltinShellFailure.ShizukuNotInstalled
        !running -> BuiltinShellFailure.ShizukuNotRunning
        !permissionGranted -> BuiltinShellFailure.ShizukuPermissionNeeded
        else -> BuiltinShellFailure.ShizukuBindFailed
    }

    companion object {
        val Unavailable = ShizukuPlatformState()
    }
}
