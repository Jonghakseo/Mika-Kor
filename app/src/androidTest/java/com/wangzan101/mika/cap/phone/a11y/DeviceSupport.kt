// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.a11y

import android.app.UiAutomation
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import com.wangzan101.mika.cap.phone.display.AgentDisplay
import com.wangzan101.mika.cap.phone.display.LazyAgentDisplay
import com.wangzan101.mika.shell.IMikaShell
import com.wangzan101.mika.cap.phone.shell.ShellBinding
import com.wangzan101.mika.cap.phone.PhoneServices
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import com.wangzan101.mika.a11y.MikaAccessibilityService

/** Shared by on-device tests: the shell connection, the accessibility service, AndroidScreen on a virtual display. Needs the built-in helper running (paired, Wireless debugging on) and Mika's accessibility service enabled. */
object DeviceSupport {
    const val SETTINGS = "com.android.settings"
    /**
     * The test APK's own package name, taken from what is actually installed: the copy installed side by side with `-PdevInstall` is com.wangzan101.mika.dev.test.
     * Everything in tests that points at the test package (component names, links, package names) comes from here; don't hard-code it, or with both test packages installed a test would target the wrong one.
     */
    val TEST_PACKAGE: String get() = InstrumentationRegistry.getInstrumentation().context.packageName
    private var connection: ShellBinding? = null
    private val phone get() = PhoneServices.of(InstrumentationRegistry.getInstrumentation().targetContext)

    /**
     * Shares the App's in-process shell connection and keeps holding it: if each side binds and unbinds on its own, whichever unbinds first ends the shell service,
     * and the binder held by the other side becomes invalid with it.
     */
    @Synchronized
    fun shell(): IMikaShell {
        val c = connection ?: phone.sharedShell.acquire().also {
            connection = it
            rebindAccessibility()
        }
        return awaitShell(c)
    }

    /** Wait for the connection to get a live helper; if it doesn't, fail with the current state and a hint to pair first. After the helper is killed, the watchdog takes a while to restart it, and a dead binder may still be held until the disconnect callback arrives. */
    fun awaitShell(c: ShellBinding, timeoutMs: Long = 30_000): IMikaShell = runBlocking {
        withTimeoutOrNull(timeoutMs) { c.shell.filterNotNull().first { it.asBinder().pingBinder() } }
    } ?: error(
        "Mika's phone helper is not running (status=${phone.shellControl.status.value}): " +
            "pair it once in Mika (设置手机操作) with Wireless debugging on, keep Wireless debugging on, then rerun",
    )

    /** When the service has dropped (e.g. an earlier test ended this process's binding), first prompt the system to rebind, then wait for it to connect. */
    fun service(): ScreenAccessibility {
        if (ScreenAccessibility.instance.value == null) rebindAccessibility()
        return runBlocking {
            withTimeoutOrNull(10_000) { ScreenAccessibility.instance.filterNotNull().first() }
        } ?: error("Mika accessibility service is not enabled")
    }

    class Agent(val display: AgentDisplay, val screen: AndroidScreen) {
        fun release() = display.release()
    }

    fun newAgent(): Agent {
        val shell = shell()
        val d = AgentDisplay(shell, 720, 1600, 320, InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(android.hardware.display.DisplayManager::class.java))
        return Agent(d, AndroidScreen(service(), shell, ready(d)))
    }

    /** An already-built display: the test builds the display itself first (and may put an app on it first), so screen reads need not wait for phone_launch_app. */
    fun ready(d: AgentDisplay): LazyAgentDisplay = LazyAgentDisplay(d.width, d.height) { d }.also { runBlocking { it.get() } }

    /**
     * When the test starts, the system force-stops this App, so the accessibility service is recorded as crashed and is no longer rebound automatically.
     * If it is enabled, take it off the enabled list and put it back, prompting the system to rebind it; if it is not enabled, leave it alone.
     */
    private fun rebindAccessibility() {
        if (ScreenAccessibility.instance.value != null) return
        val key = "enabled_accessibility_services"
        val pkg = InstrumentationRegistry.getInstrumentation().targetContext.packageName
        val full = "$pkg/${MikaAccessibilityService::class.java.name}"
        // A component name is written in two forms, "package/.Class" and the full class name; the App's own recovery (PermissionCommands.accessibilityService) writes the short form, so both must be recognized, otherwise the rebind is skipped
        val short = "$pkg/" + MikaAccessibilityService::class.java.name.removePrefix("$pkg.")
        val enabled = sh("settings get secure $key").trim().split(':')
        if (enabled.none { it == full || it == short }) return
        try {
            sh("settings put secure $key ${enabled.filter { it != full && it != short }.joinToString(":").ifEmpty { "\"\"" }}")
            Thread.sleep(500)
        } finally {
            sh("settings put secure $key ${enabled.joinToString(":")}")
        }
    }

    fun sh(cmd: String): String {
        // Don't suppress other accessibility services, otherwise Mika's service would be paused during the test
        val ua = InstrumentationRegistry.getInstrumentation()
            .getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val pfd = ua.executeShellCommand(cmd)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).bufferedReader().use { it.readText() }
    }

    /** Open a page from the test package on a virtual display (given by class; the class name matches the one registered in the manifest). */
    fun startTestActivity(displayId: Int, activity: Class<out android.app.Activity>) {
        sh("am start --display $displayId -n $TEST_PACKAGE/${activity.name}")
    }

    /**
     * Main-screen state: the system's topmost focused display, the focused window and focused Activity on display 0, and the topmost task on the main screen.
     * None of these should change, whatever the Agent does on the virtual display.
     */
    fun mainScreenState(shell: IMikaShell): String {
        val topDisplay = sh("dumpsys window").lines().map { it.trim() }
            .firstOrNull { it.startsWith("mTopFocusedDisplayId=") }
        checkNotNull(topDisplay) { "mTopFocusedDisplayId not found in dumpsys window" }
        val section = sh("dumpsys window displays").substringAfter("Display: mDisplayId=0", "")
            .substringBefore("Display: mDisplayId=").lines().map { it.trim() }
        val focus = section.firstOrNull { it.startsWith("mCurrentFocus=") }
        checkNotNull(focus) { "mCurrentFocus not found for display 0" }
        val focusedApp = section.firstOrNull { it.startsWith("mFocusedApp=") }
            ?.let { Regex("u0 (\\S+)").find(it)?.groupValues?.get(1) }
        return "$topDisplay $focus focusedApp=$focusedApp topTask=${shell.topTaskId(android.view.Display.DEFAULT_DISPLAY)}"
    }

    /**
     * Call once before each on-device test that uses the main screen or Settings: go back to the home screen and close the apps the tests open.
     * State left by an earlier test (an app stuck on a subpage, or still on the user's screen) would make later tests land elsewhere when opening it, or be refused as "the user is using it".
     */
    fun resetScreens(vararg packages: String = arrayOf(SETTINGS)) {
        sh("input keyevent KEYCODE_HOME")
        for (p in packages) sh("am force-stop $p")
        Thread.sleep(500)
    }

    /**
     * Taps at [x],[y] on [displayId] on the user's behalf. If the spot is covered by Mika's own window (floating capsule, hint bar), doesn't tap and returns false:
     * tapping by coordinates would hit Mika's button ("Stop" on the capsule would cancel the task), and a real person can see the capsule and wouldn't tap like that.
     */
    fun tapAsUser(displayId: Int, x: Int, y: Int): Boolean {
        if (coveredByMika(displayId, x, y)) return false
        sh("input -d $displayId tap $x $y")
        return true
    }

    /** Whether [x],[y] falls inside one of Mika's own windows. */
    fun coveredByMika(displayId: Int, x: Int, y: Int): Boolean {
        val mika = InstrumentationRegistry.getInstrumentation().targetContext.packageName
        return service().windowsOn(displayId).any { w ->
            w.root?.packageName?.toString() == mika && android.graphics.Rect().also(w::getBoundsInScreen).contains(x, y)
        }
    }

    /**
     * In [packageName]'s window on [displayId], the first row a user would tap: clickable, not a switch or input field, with visible text (the text is often on a child node,
     * while the clickable node is the row around it), and not covered by a Mika window. Returns its bounds on screen; null if there is none.
     * Accepting only nodes that carry their own text misses most list rows and leaves only input fields like the search box; a row wrapping an input field (the search bar on the Settings home page) doesn't count either:
     * tapping it enters search and brings up the keyboard, and back only hides the keyboard, leaving the page in search.
     */
    fun userTappable(displayId: Int, packageName: String): android.graphics.Rect? {
        val root = service().windowsOn(displayId).mapNotNull { it.root }.firstOrNull { it.packageName?.toString() == packageName } ?: return null
        fun label(n: android.view.accessibility.AccessibilityNodeInfo, depth: Int = 0): String? =
            n.text?.toString()?.takeIf { it.isNotBlank() }
                ?: n.contentDescription?.toString()?.takeIf { it.isNotBlank() }
                ?: if (depth < 4) (0 until n.childCount).firstNotNullOfOrNull { i -> n.getChild(i)?.let { label(it, depth + 1) } } else null
        fun hasField(n: android.view.accessibility.AccessibilityNodeInfo, depth: Int = 0): Boolean =
            n.isEditable || depth < 4 && (0 until n.childCount).any { i -> n.getChild(i)?.let { hasField(it, depth + 1) } == true }
        fun find(n: android.view.accessibility.AccessibilityNodeInfo): android.graphics.Rect? {
            if (n.isClickable && !n.isCheckable && n.isVisibleToUser && !hasField(n) && label(n) != null) {
                val r = android.graphics.Rect().also(n::getBoundsInScreen)
                if (!r.isEmpty && !coveredByMika(displayId, r.centerX(), r.centerY())) return r
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { c -> find(c)?.let { return it } }
            return null
        }
        return find(root)
    }

    /** Explanation when [userTappable] finds nothing: for each clickable node in [packageName]'s window, its text, flags, and whether Mika covers it. */
    fun describeClickables(displayId: Int, packageName: String): String {
        val root = service().windowsOn(displayId).mapNotNull { it.root }.firstOrNull { it.packageName?.toString() == packageName }
            ?: return "no $packageName window"
        val out = mutableListOf<String>()
        fun walk(n: android.view.accessibility.AccessibilityNodeInfo) {
            if (n.isClickable) {
                val r = android.graphics.Rect().also(n::getBoundsInScreen)
                out += "${n.className?.toString()?.substringAfterLast('.')}'${n.text ?: n.contentDescription ?: ""}'${r.toShortString()}" +
                    (if (n.isCheckable) " checkable" else "") + (if (n.isEditable) " editable" else "") +
                    (if (!n.isVisibleToUser) " hidden" else "") + (if (coveredByMika(displayId, r.centerX(), r.centerY())) " underMika" else "")
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let(::walk)
        }
        walk(root)
        return out.joinToString("; ").ifEmpty { "none" }
    }

    /**
     * Turns the screen off (to test behavior while locked). If the phone has a lock screen password, turning the screen off locks it and only a person can unlock it: skip this test when unattended,
     * otherwise every later test gets stuck on "waiting for unlock". Run with `-e allowLock true` when someone is nearby, ready to unlock.
     */
    fun sleepScreen() {
        val secure = InstrumentationRegistry.getInstrumentation().targetContext
            .getSystemService(android.app.KeyguardManager::class.java).isDeviceSecure
        org.junit.Assume.assumeTrue(
            "locking a phone with a screen lock needs a person to unlock it; rerun with -e allowLock true",
            !secure || InstrumentationRegistry.getArguments().getString("allowLock") == "true",
        )
        sh("input keyevent KEYCODE_SLEEP")
    }

    fun <T : Any> pollUntil(timeoutMs: Long, block: () -> T?): T? {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            block()?.let { return it }
            Thread.sleep(100)
        }
        return block()
    }
}
