// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.web

import com.wangzan101.mika.core.agent.AttachedPage
import com.wangzan101.mika.core.capability.Capability
import com.wangzan101.mika.core.capability.CapabilityKey
import com.wangzan101.mika.core.capability.CapabilityStatus
import com.wangzan101.mika.core.capability.PromptEnv
import com.wangzan101.mika.core.screen.uistate.Surface
import com.wangzan101.mika.core.screen.observation.Look
import com.wangzan101.mika.core.net.UrlHost
import com.wangzan101.mika.core.prompt.Prompts
import com.wangzan101.mika.core.screen.uistate.ScreenPort
import com.wangzan101.mika.core.screen.uistate.ScreenSnapshot
import com.wangzan101.mika.core.screen.uistate.ActionResult
import com.wangzan101.mika.core.tool.AgentTool
import com.wangzan101.mika.core.tool.ArgError
import com.wangzan101.mika.core.tool.ToolContext
import com.wangzan101.mika.core.workspace.WorkspacePathCheck
import kotlinx.coroutines.CancellationException
import com.wangzan101.mika.core.screen.uistate.sessions
import com.wangzan101.mika.core.screen.uistate.DwellStop
import com.wangzan101.mika.core.screen.uistate.IdleScroll
import com.wangzan101.mika.core.screen.uistate.PlacePace

private const val EVIDENCE_PAGE_CHARS = 3000
private val HOST_RE = Regex("^[a-z0-9-]+(\\.[a-z0-9-]+)+$")

/**
 * Built-in browser: the web set of screen tools, plus opening pages, reading pages, page scripts, downloads and uploads; tools are offered only with a web port ([port]) attached.
 * [workspacePath] is the workspace path check for uploads (normalization and symlink resolution are done on the app side).
 * [pacing] is the page-by-page pace (see [PagePacing]): before an action that changes page, this page's dwell is made up; [sitePace] gives, by host name, what site knowledge says about browsing speed;
 * when [idle] is given, the page is gently scrolled a few times during the dwell (see [IdleScroll]).
 */
internal class WebCapability(
    val port: WebPort?,
    val workspacePath: ((String) -> WorkspacePathCheck)?,
    pacing: PagePacing = PagePacing.Off,
    sitePace: (String) -> PlacePace = { PlacePace.NORMAL },
    idle: IdleScroll? = null,
) : Capability {
    override val id = WEB

    val dwell = PageDwell(pacing, sitePace, idle)

    override val folds = true

    override fun status(): CapabilityStatus = if (port != null) CapabilityStatus.Available else CapabilityStatus.Unavailable("no browser")

    override fun tools(): List<AgentTool> = WebGroup.tools

    /** This message was asked from a browser page about that page (carrying the [AttachedPage] note): that page is already the current tab, so the web group is opened at the start. */
    override fun preload(task: String): Boolean = port != null && AttachedPage.has(task)

    /** The title, URL and selected text in the page note come from the web page; with them removed, what is left is what the user typed. */
    override fun userWords(text: String): String = AttachedPage.words(text)

    override val family = WEB_FAMILY

    override val surface = port?.let { p ->
        Surface(WEB_FAMILY, WebScreen(p, dwell), declaredTarget = ::declaredHost, targetNote = "the site host shown as currentSite (e.g. shop.example.com)",
            mode = { siteMode(p) })
    }

    /** Not given while the web group is folded. */
    override fun sections(env: PromptEnv): List<String> =
        if (env.isOpen(id) && WebGroup.tools.any { it.name in env.offered }) listOf(env.gate(Prompts.capability(WEB))) else emptyList()

    override fun onTaskStart(ctx: ToolContext) {
        ctx[KEY] = this
        dwell.onWait = { ctx.pacedWaitMs += it }
        dwell.onIdleScroll = { ctx.idleScrolls += it }
        dwell.afterIdle = { ctx.sessions[id]?.reprobe() }
    }

    /** The user has answered: the per-site page cap counts start over (the user agreed to keep looking). */
    override fun onUserAnswered(ctx: ToolContext) = dwell.userAnswered()

    /** Outward actions on the web: the one being done is not blocked by the page cap; once it succeeds, the page cap no longer applies to this site (batch contacting and applying go up to the site's own limit). */
    override fun onOutwardStart(ctx: ToolContext, site: String) = dwell.outwardStart(site)

    override fun onOutwardEnd(ctx: ToolContext, site: String, done: Boolean) = dwell.outwardEnd(site, done)

    /** Take another look: the UI state of the current page at this moment, plus the start of the full page text (the UI state has only the elements in the viewport). */
    override suspend fun freshLook(ctx: ToolContext, withImage: Boolean): Look? {
        val p = port ?: return null
        return ctx.sessions[id]?.freshLook(withImage) { pageStart(p)?.let { webRead(it, null) } }
    }

    /** On the web, the app declared for confirmation is the site host name (internationalized domains in ASCII form), consistent with packageName in web screen reads. */
    private fun declaredHost(app: String): String {
        val host = app.takeIf { it.isNotEmpty() && it.none { c -> c in "/:?#@\\ " } }?.let { UrlHost.of("https://$it") }
        if (host == null || !HOST_RE.matches(host))
            throw ArgError("app", "on the web surface, must be the site host shown as currentSite, e.g. shop.example.com")
        return host
    }

    /** The start of the full page text. */
    private suspend fun pageStart(p: WebPort): String? {
        val text = try { p.readPage(EVIDENCE_PAGE_CHARS, 0, scrollLazy = false).text } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
        return text?.takeIf { it.isNotBlank() }?.let { "网页正文(开头):\n$it" }
    }

    /** The version the current tab is using now (mobile / desktop); null if it can't be read. */
    private suspend fun siteMode(p: WebPort): String? = try { p.siteMode() } catch (e: CancellationException) { throw e } catch (e: Exception) { null }

    /**
     * Screen reads and actions of the web set of screen tools go through this: the back key is the page's back; the package name in screen reads is replaced with the site host name
     * (the confirmation gate checks against it whether "what was declared is the one in front of us"). On a screen read, the address is handed to [dwell] to recognize a new page;
     * before actions that may change page (tap, back, key press, scroll down, swipe), this page's dwell is made up first; typing, clearing and scrolling up do not wait.
     * Tapping by ref, back, key presses and scrolling down are not done by screen coordinates, so the page may be gently scrolled a few times during the dwell; there is no scrolling in the dwell for taps by coordinates and swipes (the coordinates would no longer match).
     * When this site's pages in this task reach the cap, these actions, except scrolling down, are not done and report page_limit.
     */
    private class WebScreen(private val port: WebPort, private val dwell: PageDwell) : ScreenPort by port {
        override suspend fun back(): ActionResult = paced(idle = true) { port.historyBack() }
        override suspend fun snapshot() = port.snapshot().withSite()
        override suspend fun peek() = port.peek().withSite()
        override suspend fun tapRef(ref: String, snapshotId: String): ActionResult = paced(idle = true) { port.tapRef(ref, snapshotId) }
        override suspend fun tapXY(x: Int, y: Int): ActionResult = paced(idle = false) { port.tapXY(x, y) }
        override suspend fun doubleTapRef(ref: String, snapshotId: String): ActionResult = paced(idle = true) { port.doubleTapRef(ref, snapshotId) }
        override suspend fun doubleTapXY(x: Int, y: Int): ActionResult = paced(idle = false) { port.doubleTapXY(x, y) }
        override suspend fun longPressRef(ref: String, snapshotId: String, holdMs: Long): ActionResult =
            paced(idle = true) { port.longPressRef(ref, snapshotId, holdMs) }
        override suspend fun longPressXY(x: Int, y: Int, holdMs: Long): ActionResult = paced(idle = false) { port.longPressXY(x, y, holdMs) }
        override suspend fun pressKey(keyCode: Int): ActionResult = paced(idle = true) { port.pressKey(keyCode) }
        override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult =
            paced(idle = false) { port.swipe(x1, y1, x2, y2, durationMs) }

        override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean): ActionResult {
            if (!down) return port.scroll(ref, snapshotId, false)
            // Scrolling down reads the rest of this page: it still scrolls at the page cap; if the user steers during the dwell, it does not scroll
            try { dwell.before(port = port, gate = false) } catch (e: DwellStop) { return ActionResult.Failed(e.code, e.detail) }
            val mark = dwell.scrollMark(port)
            return port.scroll(ref, snapshotId, true).also { dwell.afterScroll(port, mark) }
        }

        /** Make up the dwell first (at the page cap, or if the user steers during the dwell, do nothing and report page_limit or skipped_for_new_message), then do [action]. */
        private suspend fun paced(idle: Boolean, action: suspend () -> ActionResult): ActionResult {
            try {
                dwell.before(port = port.takeIf { idle })
            } catch (e: DwellStop) {
                return ActionResult.Failed(e.code, e.detail)
            }
            return action()
        }

        private fun ScreenSnapshot.withSite() = web?.let { w ->
            dwell.seen(w.url)
            copy(packageName = UrlHost.of(w.url) ?: packageName)
        } ?: this
    }

    companion object {
        val KEY = CapabilityKey<WebCapability>(WEB)
    }
}

/** This task's web port; null when there is no web. */
internal val ToolContext.web: WebPort? get() = this[WebCapability.KEY]?.port

/** This task's page-by-page dwell; null when there is no web capability. */
internal val ToolContext.dwell: PageDwell? get() = this[WebCapability.KEY]?.dwell

internal val ToolContext.workspacePath: ((String) -> WorkspacePathCheck)? get() = this[WebCapability.KEY]?.workspacePath
