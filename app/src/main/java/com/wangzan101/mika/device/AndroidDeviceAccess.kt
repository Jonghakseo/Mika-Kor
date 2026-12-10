// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.device

import android.app.KeyguardManager
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.os.UserManager
import android.text.InputType
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.core.device.CredentialKind
import com.wangzan101.mika.core.device.CredentialProbe
import com.wangzan101.mika.core.device.DeviceAccess
import com.wangzan101.mika.core.device.DeviceAccessPort
import com.wangzan101.mika.core.device.DeviceCredential
import com.wangzan101.mika.core.device.DeviceState
import com.wangzan101.mika.core.device.shell.KeyInjection
import com.wangzan101.mika.settings.DeviceAccessSettings
import com.wangzan101.mika.settings.KeystoreKeyCipher
import com.wangzan101.mika.shell.IMikaShell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/** Single app-wide instance: shared by the settings screen and authenticated MCP, never going through the model, screen tools or run records. */
class AndroidDeviceAccess(context: Context, helper: () -> IMikaShell?) {
    val settings = DeviceAccessSettings(File(context.filesDir, "settings"), KeystoreKeyCipher("mika-device-access"))
    val access = DeviceAccess(AndroidDeviceAccessPort(context, helper), settings)
}

/**
 * Entering credentials on the lock screen (reading the credential page, targeted injection into SystemUI) needs trusted virtual displays and per-display accessibility windows, available from Android 13.
 * On older systems with a PIN or password screen lock, the lock screen can't be handled automatically; swipe unlock or no screen lock still dismisses as usual. The settings screen shows this truthfully based on this.
 */
object CredentialUnlock {
    fun supported(sdk: Int = Build.VERSION.SDK_INT): Boolean = sdk >= Build.VERSION_CODES.TIRAMISU
}

internal class AndroidDeviceAccessPort(context: Context, private val helper: () -> IMikaShell?) : DeviceAccessPort {
    /** The lock screen and the credential page are both on the main screen: "on" looks at the main screen, not at any display group. */
    private val mainScreen = MainScreen(context)
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private val user = context.getSystemService(UserManager::class.java)

    override suspend fun state() = withContext(Dispatchers.IO) {
        DeviceState(mainScreen.on, keyguard.isKeyguardLocked, keyguard.isDeviceLocked,
            keyguard.isDeviceSecure, helper() != null, user.isUserUnlocked)
    }

    override suspend fun wake(): Boolean = withContext(Dispatchers.IO) { runCatching { helper()?.wakeDevice() == true }.getOrDefault(false) }
    override suspend fun dismiss(): Boolean = withContext(Dispatchers.IO) { runCatching { helper()?.dismissDeviceKeyguard() == true }.getOrDefault(false) }

    /**
     * The lock screen panel can show the credential page directly through an accessibility action: the scroll-up/scroll-forward actions of the AOSP lock screen panel (`notification_panel`) are
     * showPrimaryBouncer, which brings up the password page directly, without the under-display fingerprint "fingerprint only" page and without touch injection (systems where a live wallpaper also receives touches
     * reject targeted touches). Search all readable SystemUI lock screen windows, not just the focused one: when the fingerprint-only page sits on top and takes focus,
     * the panel is still underneath. Credential keys are still delivered by the helper to SystemUI only.
     */
    override suspend fun revealCredentialFromLockscreen(afterWake: Boolean, authorized: () -> Boolean): Boolean =
        withContext(Dispatchers.IO) {
            if (!CredentialUnlock.supported()) return@withContext false
            val service = ScreenAccessibility.instance.value ?: return@withContext false
            val deadline = SystemClock.elapsedRealtime() + if (afterWake) PANEL_WAIT_MS else 0
            fun active() = mainScreen.on && keyguard.isKeyguardLocked && keyguard.isDeviceLocked && keyguard.isDeviceSecure
            var last = false
            while (!last) {
                if (!authorized() || !active()) return@withContext false
                // Right after waking the screen, first wait for the panel in the focused window (lock screen ready); once the deadline passes or the screen was already on, a panel outside the focused window is accepted too
                last = SystemClock.elapsedRealtime() >= deadline
                val panel = runCatching { lockscreenPanel(service, focusedOnly = !last) }.getOrNull()
                if (panel != null) {
                    val (node, action) = panel
                    return@withContext authorized() && active() &&
                        runCatching { node.performAction(action) }.getOrDefault(false)
                }
                if (!last) delay(minOf(PANEL_POLL_MS, (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0)))
            }
            false
        }

    /** The only visible, enabled lock screen panel with a scroll-up or scroll-forward action in the SystemUI lock screen windows, and the action to send. */
    private fun lockscreenPanel(service: ScreenAccessibility, focusedOnly: Boolean): Pair<AccessibilityNodeInfo, Int>? {
        val panels = keyguardRoots(service).roots.filter { !focusedOnly || it.focused }.flatMap { keyguardRoot ->
            keyguardRoot.root.findAccessibilityNodeInfosByViewId(NOTIFICATION_PANEL).orEmpty().filter { node ->
                node.packageName?.toString() == SYSTEM_UI && node.viewIdResourceName == NOTIFICATION_PANEL &&
                    (keyguardRoot.window == null || node.windowId == keyguardRoot.window.id) &&
                    node.isVisibleToUser && node.isEnabled
            }
        }
        val node = panels.singleOrNull() ?: return null
        val action = PANEL_ACTIONS.firstOrNull { id -> node.actionList.any { it.id == id } } ?: return null
        return node to action
    }

    /** A recognizable credential input area (password field or complete number pad) is already showing, of any type. Read-only, does not focus. */
    override suspend fun credentialShowing(): Boolean = withContext(Dispatchers.IO) {
        scanCredentialFields()?.targets?.isNotEmpty() == true
    }

    override suspend fun revealCredential(): Boolean = withContext(Dispatchers.IO) {
        runCatching { helper()?.revealDeviceCredential() == true }.getOrDefault(false)
    }

    /**
     * When the page after swiping up is still biometric-first with no credential field, tap the largest tappable non-digit target in SystemUI once (big buttons like "Unlock with password").
     * Only large targets count; small text links like "Cancel" and "Emergency call" are excluded; if nothing qualifies, nothing is tapped.
     * Tap with targeting first; if the system rejects it (no event landed), use an accessibility click on the same node instead, never tapping twice.
     */
    override suspend fun revealCredentialFallback(): Boolean = withContext(Dispatchers.IO) {
        if (!CredentialUnlock.supported()) return@withContext false
        if (!mainScreen.on || !keyguard.isKeyguardLocked || !keyguard.isDeviceLocked) return@withContext false
        val service = ScreenAccessibility.instance.value ?: return@withContext false
        for (keyguardRoot in keyguardRoots(service).roots) {
            val root = keyguardRoot.root
            val windowBounds = keyguardRoot.bounds
            val candidates = mutableListOf<KeyguardReveal.Candidate>()
            val nodes = mutableListOf<AccessibilityNodeInfo>()
            fun visit(n: AccessibilityNodeInfo, depth: Int) {
                if (depth > 40) return
                val sim = "sim" in n.viewIdResourceName.orEmpty().lowercase()
                if (n.isVisibleToUser && !sim && n.isEnabled && n.isClickable) {
                    val digit = KeyguardFields.digitKey(n.text?.toString(), n.contentDescription?.toString()) != null
                    val b = Rect().also(n::getBoundsInScreen)
                    candidates += KeyguardReveal.Candidate(
                        KeyguardReveal.Bounds(b.left, b.top, b.right, b.bottom), clickable = true, digit = digit)
                    nodes += n
                }
                for (i in 0 until n.childCount) n.getChild(i)?.let { visit(it, depth + 1) }
            }
            visit(root, 0)
            val index = KeyguardReveal.fallbackIndex(candidates,
                KeyguardReveal.Bounds(windowBounds.left, windowBounds.top, windowBounds.right, windowBounds.bottom),
                MIN_FALLBACK_AREA_FRACTION)
            if (index != null) {
                val (cx, cy) = KeyguardReveal.center(candidates[index].bounds)
                if (runCatching { helper()?.revealDeviceCredentialTap(cx, cy) == true }.getOrDefault(false)) return@withContext true
                // Targeted tap rejected (the lock screen syncs touches to the live wallpaper and the like, not a single event was delivered): use an accessibility click on the same target instead
                return@withContext mainScreen.on && keyguard.isKeyguardLocked && keyguard.isDeviceLocked &&
                    runCatching { nodes[index].performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
            }
        }
        false
    }

    /**
     * Only accept the single password field of the matching type in SystemUI on the main screen. SIM PIN/unrecognized pages are not attempted.
     * Without a password node, a complete, consistently laid out number pad can serve as the PIN input target; normal password and pattern pages do not fall back to it.
     * Credential keys must go only to SystemUI's window, relying on the targeted injection available from Android 13; older systems report unsupported before taking the slot, leaving no pause behind.
     * If the input field has no focus, ask it to take focus first, and tap it if that fails; a pure number pad does not tap the container and only accepts an already focused SystemUI window.
     * The same scan keeps diagnostics, without on-screen text.
     */
    override suspend fun probeCredential(kind: CredentialKind): CredentialProbe? = withContext(Dispatchers.IO) {
        val scan = scanCredentialFields() ?: return@withContext null
        val matching = scan.targets.filter { it.kind == kind }
        val ready = matching.singleOrNull()?.let { (field, window) ->
            if (field == null) window.focused else field.isFocused ||
                field.performAction(AccessibilityNodeInfo.ACTION_FOCUS) ||
                field.performAction(AccessibilityNodeInfo.ACTION_CLICK) || window.focused
        } ?: false
        val detected = scan.targets.singleOrNull()?.kind
        CredentialProbe(ready, detected, scan.diagnostics + KeyguardDiagnostics.probe(matching.size, detected, ready))
    }

    private data class CredentialTarget(val node: AccessibilityNodeInfo?, val window: KeyguardRoot, val kind: CredentialKind)

    /** One readable piece of SystemUI lock screen content. When falling back to the active window root, the window object may be unavailable, so bounds and focus come from the root node. */
    private class KeyguardRoot(val window: AccessibilityWindowInfo?, val root: AccessibilityNodeInfo) {
        val bounds: Rect = Rect().also { if (window != null) window.getBoundsInScreen(it) else root.getBoundsInScreen(it) }
        val focused: Boolean get() = window?.isFocused ?: false
    }

    private class KeyguardRootScan(val roots: List<KeyguardRoot>, val displayWindows: List<AccessibilityWindowInfo>,
        val diagnostic: String)

    /** See [KeyguardRoots]: when the main screen's window list has no SystemUI, try the legacy window list and then the active window's root node. */
    private fun keyguardRoots(service: ScreenAccessibility): KeyguardRootScan {
        val displayWindows = service.windowsOn(Display.DEFAULT_DISPLAY)
        val displayIds = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { service.windowsOnAllDisplays.let { all -> (0 until all.size()).map(all::keyAt) } }.getOrDefault(emptyList())
        } else listOf(Display.DEFAULT_DISPLAY)
        var legacyCount = 0
        var activePackage: CharSequence? = null
        fun rootsOf(windows: List<AccessibilityWindowInfo>) = windows.mapNotNull { w -> w.root?.let { KeyguardRoot(w, it) } }
        val pick = KeyguardRoots.pick(
            display = rootsOf(displayWindows),
            legacy = {
                @Suppress("DEPRECATION")
                val legacy = runCatching { service.windows.orEmpty() }.getOrDefault(emptyList())
                legacyCount = legacy.size
                rootsOf(legacy)
            },
            activeRoot = {
                runCatching { service.rootInActiveWindow }.getOrNull()?.let { root ->
                    activePackage = root.packageName
                    KeyguardRoot(runCatching { root.window }.getOrNull(), root)
                }
            },
            systemUi = { it.root.packageName?.toString() == SYSTEM_UI },
        )
        val diagnostic = KeyguardDiagnostics.source(pick.source.tag, displayIds, legacyCount, activePackage)
        if (pick.source != KeyguardRoots.Source.Display) Log.i(TAG, "keyguard: $diagnostic")
        return KeyguardRootScan(pick.roots, displayWindows, diagnostic)
    }
    private data class CredentialScan(val targets: List<CredentialTarget>, val diagnostics: List<String>)

    private fun scanCredentialFields(): CredentialScan? {
        if (!mainScreen.on || !keyguard.isKeyguardLocked || !keyguard.isDeviceLocked) return null
        if (!CredentialUnlock.supported()) {
            return CredentialScan(emptyList(), listOf("api_below_33"))
        }
        val service = ScreenAccessibility.instance.value
            ?: return CredentialScan(emptyList(), listOf("accessibility_unavailable")).also {
                Log.i(TAG, "keyguard: accessibility off")
            }
        val fields = mutableListOf<CredentialTarget>()
        val pinPads = mutableListOf<CredentialTarget>()
        val diagnostics = mutableListOf<String>()
        var passwordNodes = 0
        val scan = keyguardRoots(service)
        val windows = scan.displayWindows
        diagnostics += "display_windows=${windows.size}"
        windows.take(MAX_WINDOW_DIAGNOSTICS).forEachIndexed { index, window ->
            diagnostics += KeyguardDiagnostics.windowInfo(index, window.type, window.root?.packageName,
                window.isFocused, window.isActive)
        }
        val systemUi = scan.roots
        diagnostics += "systemui_windows=${systemUi.size}"
        diagnostics += scan.diagnostic
        for ((windowIndex, window) in systemUi.withIndex()) {
            val root = window.root
            val digits = mutableSetOf<Char>()
            val candidates = mutableListOf<AccessibilityNodeInfo>()
            val padKeys = mutableListOf<KeyguardPinPad.DigitKey>()
            fun visit(n: AccessibilityNodeInfo, depth: Int, sim: Boolean = false) {
                if (depth > 40) return
                val id = n.viewIdResourceName.orEmpty()
                val simChallenge = sim || "sim" in id.lowercase()
                if (n.isVisibleToUser && !simChallenge) {
                    if (n.isPassword) candidates += n
                    else KeyguardFields.digitKey(n.text?.toString(), n.contentDescription?.toString())?.let { digit ->
                        digits += digit
                        if (n.isEnabled && (n.isClickable || n.isFocusable)) {
                            val bounds = Rect().also(n::getBoundsInScreen)
                            padKeys += KeyguardPinPad.DigitKey(digit,
                                KeyguardPinPad.Bounds(bounds.left, bounds.top, bounds.right, bounds.bottom))
                        }
                    }
                }
                for (i in 0 until n.childCount) n.getChild(i)?.let { visit(it, depth + 1, simChallenge) }
            }
            visit(root, 0)
            passwordNodes += candidates.size
            val pad = KeyguardFields.isDigitPad(digits)
            val bounds = window.bounds
            val pinLayout = KeyguardPinPad.matches(padKeys,
                KeyguardPinPad.Bounds(bounds.left, bounds.top, bounds.right, bounds.bottom))
            diagnostics += KeyguardDiagnostics.window(windowIndex, window.focused, candidates.size,
                digits.size, padKeys.size, pinLayout)
            for (n in candidates) {
                val cls = n.inputType and InputType.TYPE_MASK_CLASS
                val numeric = cls == InputType.TYPE_CLASS_NUMBER
                val untyped = n.inputType == InputType.TYPE_NULL
                val kind = CredentialKind.entries.singleOrNull { kind ->
                    KeyguardFields.matches(kind, n.viewIdResourceName.orEmpty(), n.className?.toString().orEmpty(), n.isPassword,
                        n.isEditable, numeric = numeric, untyped = untyped, digitPad = pad)
                }
                if (diagnostics.count { it.startsWith("field[") } < MAX_FIELD_DIAGNOSTICS) {
                    diagnostics += KeyguardDiagnostics.field(n.viewIdResourceName, n.className, n.isEditable,
                        numeric, untyped, pad, n.isFocused, kind)
                }
                if (kind != null) fields += CredentialTarget(n, window, kind)
            }
            if (pinLayout) pinPads += CredentialTarget(null, window, CredentialKind.Pin)
        }
        // With password nodes, keep the original path and do not guess even if it can't be recognized; only without them is a pure-digit PIN page considered.
        val targets = if (passwordNodes == 0) pinPads else fields
        return CredentialScan(targets, diagnostics.take(MAX_DIAGNOSTICS))
    }

    override suspend fun enter(credential: DeviceCredential): Boolean {
        if (probeCredential(credential.kind)?.ready != true) return false
        return withContext(Dispatchers.IO) {
            val clear = residualClear(credential.kind)
            val bytes = ByteArray(credential.value.size) { credential.value[it].code.toByte() }
            try { runCatching { helper()?.enterDeviceCredential(credential.kind.ordinal, bytes, clear) == true }.getOrDefault(false) }
            finally { bytes.fill(0) }
        }
    }

    /** Keys were rejected by the system during the last input (the helper lacks INJECT_EVENTS, see [KeyInjection]); if the helper can't be asked, treat it as not rejected. */
    override suspend fun keysRefused(): Boolean = withContext(Dispatchers.IO) {
        runCatching { helper()?.keyInjectState() }.getOrNull() == KeyInjection.DENIED
    }

    /** When the credential field already has input, delete back by its length; an empty field (most common, also on biometric-first pages) is not cleared, so DEL on an empty field does not close the password page. */
    private fun residualClear(kind: CredentialKind): Int {
        val target = scanCredentialFields()?.targets?.singleOrNull { it.kind == kind } ?: return 0
        val node = target.node ?: return 0
        val length = runCatching { node.text?.length ?: 0 }.getOrDefault(0)
        return length.coerceIn(0, MAX_CLEAR)
    }

    private companion object {
        const val TAG = "MikaDeviceAccess"
        const val SYSTEM_UI = "com.android.systemui"
        const val NOTIFICATION_PANEL = "$SYSTEM_UI:id/notification_panel"
        /** The AOSP lock screen panel calls showPrimaryBouncer for both actions; prefer scroll up. */
        val PANEL_ACTIONS = listOf(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id,
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD.id)
        const val PANEL_WAIT_MS = 750L
        const val PANEL_POLL_MS = 100L
        const val MAX_WINDOW_DIAGNOSTICS = 6
        const val MAX_FIELD_DIAGNOSTICS = 8
        const val MAX_DIAGNOSTICS = 20
        const val MAX_CLEAR = 16
        const val MIN_FALLBACK_AREA_FRACTION = 0.08f
    }
}
