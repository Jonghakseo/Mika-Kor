// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.setup

import android.content.Context
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.cap.phone.a11y.breadthFirst
import com.wangzan101.mika.cap.phone.a11y.SystemPickers
import com.wangzan101.mika.core.device.shell.BuiltinShellControl
import com.wangzan101.mika.core.device.shell.PairingDiscovery
import com.wangzan101.mika.core.device.shell.PairingScreen
import com.wangzan101.mika.core.device.shell.PhoneSetupFlow
import com.wangzan101.mika.core.device.shell.PairingScreenReading
import com.wangzan101.mika.settings.MikaPause
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart

/**
 * During pairing, use Mika's accessibility service to read the pairing code from the system pairing window and pair directly, so the user doesn't have to enter it in the notification.
 * Runs only while [PairingCoordinator] is open and only looks at the system Settings window; the code read is not logged.
 * Does nothing when accessibility is off; pairing still goes through the notification.
 */
internal object PairingCodeReader {
    /** Window content often refreshes in several passes; wait for it to settle before reading. */
    private const val SETTLE_MS = 300L
    private const val MAX_NODES = 400
    private const val TAG = "MikaPairing"

    suspend fun run(context: Context, control: BuiltinShellControl, coordinator: PairingCoordinator) {
        val settings = SystemPickers.settingsPackage(context.packageManager) ?: run {
            Log.w(TAG, "no system settings app found; not reading the code")
            return
        }
        val tried = mutableSetOf<String>()
        var last: String? = null
        ScreenAccessibility.instance.collectLatest { service ->
            if (service == null) {
                Log.i(TAG, "accessibility not running; the code goes through the notification")
                return@collectLatest
            }
            Log.i(TAG, "reading the pairing window of $settings")
            merge(
                service.eventsFor(Display.DEFAULT_DISPLAY).filter { it.packageName?.toString() == settings }.map { },
                // When no port was read from the window, read again once the port is found, without waiting for a new accessibility event.
                control.pairingDiscovery.filterIsInstance<PairingDiscovery.Found>().map { },
            )
                .onStart { emit(Unit) }
                .conflate()
                .collect {
                    delay(SETTLE_MS)
                    val portFound = control.pairingDiscovery.value is PairingDiscovery.Found
                    val status = PhoneSetupFlow.effectiveStatus(control.status.value, coordinator.repairing.value)
                    val readings = readings(service, settings)
                    // Log a line only when what was seen differs from last time; the code itself is not logged, only whether there is one
                    val seen = "${readings.size} window(s), code ${readings.any { it.code != null }}, port ${readings.firstNotNullOfOrNull { it.port }}, port found $portFound, status $status"
                    if (seen != last) {
                        Log.i(TAG, "saw $seen")
                        last = seen
                    }
                    val paused = MikaPause.get(context).paused()
                    val attempt = readings.firstNotNullOfOrNull {
                        PairingScreen.attempt(it, portFound, status, tried, paused = paused)
                    } ?: return@collect
                    Log.i(TAG, "read a code from the screen; pairing")
                    tried += attempt.code
                    coordinator.pair(attempt.code, attempt.port)
                }
        }
    }

    /** Read each system Settings window separately: the pairing code and the port must be in the same window (the page below the pairing window also has an "IP:port"). */
    private fun readings(service: ScreenAccessibility, settings: String): List<PairingScreenReading> =
        service.windowsOn(Display.DEFAULT_DISPLAY).mapNotNull { w ->
            val root = runCatching { w.root }.getOrNull() ?: return@mapNotNull null
            if (root.packageName?.toString() != settings) return@mapNotNull null
            PairingScreen.read(texts(root))
        }

    private fun texts(root: AccessibilityNodeInfo): List<String> =
        root.breadthFirst(MAX_NODES).mapNotNull { n -> n.text?.toString()?.takeIf { it.isNotBlank() } }.toList()
}
