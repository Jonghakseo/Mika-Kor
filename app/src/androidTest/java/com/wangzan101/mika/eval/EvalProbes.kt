// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.eval

import android.hardware.display.DisplayManager
import android.util.DisplayMetrics
import android.view.Display
import androidx.test.platform.app.InstrumentationRegistry
import com.wangzan101.mika.cap.phone.a11y.AndroidScreen
import com.wangzan101.mika.cap.phone.a11y.DeviceSupport
import com.wangzan101.mika.core.eval.APP_CAPABILITIES
import com.wangzan101.mika.core.eval.AppCapabilities
import com.wangzan101.mika.core.eval.Checks
import com.wangzan101.mika.core.eval.PROBE_ALLOWLIST
import com.wangzan101.mika.core.screen.uistate.ActionResult
import com.wangzan101.mika.cap.phone.display.AgentDisplay
import com.wangzan101.mika.core.cap.web.WebUrlPolicy
import com.wangzan101.mika.cap.web.PageScript
import com.wangzan101.mika.cap.web.WebHost
import com.wangzan101.mika.cap.web.WebSites
import com.wangzan101.mika.cap.web.WebTab
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import java.io.File

/**
 * The evaluator's own read-only look at the device: allowlisted probes, preconditions, and opening apps on a virtual display after a task to find text.
 * [sh] runs a command as shell; [loggedIn] is a file of package names manually marked "signed in" (one package name per line).
 */
class EvalProbes(private val sh: (String) -> String, private val loggedIn: File) {

    /** Runs only commands in [PROBE_ALLOWLIST]; task files can't inject arbitrary commands. */
    fun run(name: String): String {
        val cmd = PROBE_ALLOWLIST[name] ?: error("probe not in allowlist: $name")
        return sh(cmd).trim()
    }

    /**
     * Apps on this phone that can handle a kind of thing (see [APP_CAPABILITIES]): looked up by standard Intent, the default handler first.
     * Commands are built only from the capability table; task files can't inject them. Capabilities without a standard Intent return empty.
     */
    fun appCandidates(capability: String): List<String> = APP_CAPABILITIES[capability].orEmpty()
        .flatMap { i -> AppCapabilities.commands(i).flatMap { cmd -> AppCapabilities.packagesIn(runCatching { sh(cmd) }.getOrDefault("")) } }
        .distinct()

    /**
     * `installed:<package name>`, `app:<capability>`, `signedIn:<package name or site>` (old forms `login:<package name>`, `site:<host name>`).
     * Sign-in state: a site counts only if the site registry says "the user signed in within Mika" (signed in under Settings "Website sign-ins"); an app counts only if manually marked ([loggedIn]);
     * the evaluator doesn't judge an app's sign-in state for the user (no probe is reliable for every app). Tasks that aren't signed in are skipped, with the reason "未登录" (not signed in).
     */
    fun requirementMet(req: String): Pair<Boolean, String> {
        val kind = req.substringBefore(':')
        val pkg = req.substringAfter(':', "")
        when (kind) {
            "site" -> return siteSignedIn(pkg)?.let { if (it) true to "" else false to "未登录:$pkg 没有在设置「网站登录」里登录过" }
                ?: (false to "前置条件写法不对:$req")
            "signedIn" -> return if (siteSignedIn(pkg) == true || appMarked(pkg)) true to ""
                else false to "未登录:$pkg(网站要在设置「网站登录」里登录过,App 要标记在 ${loggedIn.name} 里)"
            "app" -> return if (appCandidates(pkg).isNotEmpty()) true to "" else false to "这台手机上没有能处理「$pkg」的 App"
        }
        if (!PACKAGE.matches(pkg)) return false to "前置条件写法不对:$req"
        return when (kind) {
            "installed" ->
                if (sh("pm path $pkg").contains("package:")) true to "" else false to "没装 $pkg"
            "login" -> if (appMarked(pkg)) true to "" else false to "未登录:$pkg 没有标记为已登录(${loggedIn.name})"
            else -> false to "不认识的前置条件:$req"
        }
    }

    /** Apps manually marked as signed in (one package name per line). */
    private fun appMarked(pkg: String) = runCatching { loggedIn.readLines().map { it.trim() } }.getOrDefault(emptyList()).contains(pkg)

    /** The site has been signed in under Settings "Website sign-ins": only the same registrable domain counts (when the registrable domain can't be recognized, the host name must match exactly); null when the input isn't a site. */
    private fun siteSignedIn(site: String): Boolean? {
        val host = WebUrlPolicy.host("https://$site") ?: return null
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val want = WebUrlPolicy.registrable(host) ?: host
        return WebSites.registry(ctx).list().any { it.loggedInByUser && (WebUrlPolicy.registrable(it.host) ?: it.host) == want }
    }

    /** Cold-starts [pkg] (or opens the deep link with it) on a fresh virtual display and reads the screen until [text] appears or it times out. */
    suspend fun screenHas(pkg: String, text: String, deepLink: String?): Boolean {
        require(PACKAGE.matches(pkg)) { "bad package: $pkg" }
        val shell = DeviceSupport.shell()
        val metrics = DisplayMetrics().also {
            InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(DisplayManager::class.java)
                .getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(it)
        }
        val display = AgentDisplay(shell, metrics.widthPixels, metrics.heightPixels, metrics.densityDpi, InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(android.hardware.display.DisplayManager::class.java))
        try {
            val screen = AndroidScreen(DeviceSupport.service(), shell, DeviceSupport.ready(display))
            if (deepLink == null) {
                if (screen.openApp(pkg, cold = true) !is ActionResult.Ok) return false
            } else {
                // The link is passed to am only as data; it can't carry quotes to build another command
                require('\'' !in deepLink && '\n' !in deepLink) { "bad deep link" }
                sh("am start --display ${display.displayId} -a android.intent.action.VIEW -d '$deepLink' -p $pkg")
            }
            val end = System.currentTimeMillis() + SCREEN_WAIT_MS
            val opened = mutableSetOf<String>()
            while (true) {
                val shot = screen.snapshot()
                val names = shot.elements.map { it.name }
                if (Checks.screenShows(names, text)) return true
                // The list shows only the first part: tap in to see the full text, then go back to the list after reading; each item is tapped at most once; the overall time limit still applies
                val cut = Checks.truncatedAt(names, text).map { shot.elements[it] }.firstOrNull { it.name !in opened }
                if (cut != null && opened.size < MAX_OPENED && System.currentTimeMillis() <= end) {
                    opened += cut.name
                    if (screen.tapRef(cut.ref, shot.snapshotId) !is ActionResult.Ok) continue
                    if (insideShows(screen, text)) return true
                    // Go back only if the page really changed; pressing Back when the tap did nothing would exit the app
                    if (screen.snapshot().elements.map { it.name } != names) {
                        screen.back()
                        delay(800)
                    }
                    continue
                }
                if (System.currentTimeMillis() > end) return false
                delay(500)
            }
        } finally {
            display.release()
        }
    }

    /** The page opened by the tap shows the full [text] within [INSIDE_WAIT_MS]. */
    private suspend fun insideShows(screen: AndroidScreen, text: String): Boolean {
        val end = System.currentTimeMillis() + INSIDE_WAIT_MS
        while (System.currentTimeMillis() < end) {
            delay(500)
            if (Checks.screenShows(screen.snapshot().elements.map { it.name }, text)) return true
        }
        return false
    }

    /**
     * Opens [url] in a new background web tab, reads the whole page text (at most [WEB_PAGES] chunks) and looks for [text] (ignoring whitespace).
     * Uses the mika web profile, with the same sign-in state as the Agent.
     */
    suspend fun webHas(url: String, text: String): Boolean {
        require(WebUrlPolicy.checkNavigable(url) == null) { "bad url: $url" }
        val instr = InstrumentationRegistry.getInstrumentation()
        val ctx = instr.targetContext
        val metrics = DisplayMetrics().also {
            ctx.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(it)
        }
        lateinit var host: WebHost
        lateinit var tab: WebTab
        withContext(Dispatchers.Main) {
            host = WebHost(ctx, metrics.widthPixels, metrics.heightPixels, metrics.densityDpi)
            tab = WebTab(ctx, "probe", "eval", EvalSites.loaders(instr.context))
            host.attach(tab)
        }
        try {
            tab.load(url)
            val page = PageScript(tab)
            page.install()
            val want = text.replace(WS, "")
            var offset = 0
            repeat(WEB_PAGES) {
                val o = runCatching { Json.parseToJsonElement(page.readPage(30_000, offset)).jsonObject }.getOrNull() ?: return false
                val got = (o["text"] as? JsonPrimitive)?.content.orEmpty().replace(WS, "")
                if (want in got) return true
                offset = (o["nextOffset"] as? JsonPrimitive)?.intOrNull ?: return false
            }
            return false
        } finally {
            withContext(Dispatchers.Main + NonCancellable) {
                tab.destroy()
                host.close()
            }
        }
    }

    private companion object {
        const val WEB_PAGES = 5
        val PACKAGE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")
        val WS = Regex("\\s+")
        const val SCREEN_WAIT_MS = 10_000L
        /** At most how many truncated items in a list get opened. */
        private const val MAX_OPENED = 3
        private const val INSIDE_WAIT_MS = 5_000L
    }
}
