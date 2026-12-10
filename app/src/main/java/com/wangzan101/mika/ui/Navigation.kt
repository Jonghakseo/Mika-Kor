// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import com.wangzan101.mika.ui.theme.MikaMotion
import com.wangzan101.mika.ui.theme.MikaTheme

/** Pages in the app. The conversation is the root page; all others are entered from it (or from settings), and going back returns to the page they were entered from. */
enum class Route { Chat, Personal, Settings, Memory, Plans, Browser, Files, Run, Source, PhoneSetup, Models, Usage, SpeechModel, VoiceModel, ImageModel, Welcome, ModelSetup, About, License, UpdateMirrors, Screens, Teach, Calls, Report, Playback, Persona, VoiceCatalog, RealtimeVoice, VoiceServices, CallMode, CallThink, VoiceCall, VideoModel, VoicePacks, MiniApps }

/**
 * Page stack: the bottom is always the chat screen. [push] enters a page, [back] returns to the previous one (returns false when already on the chat screen, leaving it to the system to exit).
 * The back key and on-page back buttons go through the same [back], so the two always agree.
 */
@Stable
class NavStack(initial: List<Route> = listOf(Route.Chat), fromDrawer: Boolean = false) {
    var stack: List<Route> by mutableStateOf(normalize(initial))
        private set

    /** This chain of pages was entered from the sidebar: when going back to the chat screen, return to the open sidebar. */
    private var fromDrawer = fromDrawer && stack.size > 1

    /** A page just entered from the sidebar has gone back to the chat screen, so the sidebar should reopen; call [drawerReopened] after opening it. */
    var reopenDrawer: Boolean by mutableStateOf(false)
        private set

    /** Incremented each time an external jump or a system share returns to the chat screen, so an expanded sidebar is closed along with it. */
    var resetSerial: Int by mutableStateOf(0)
        private set

    val current: Route get() = stack.last()
    val canGoBack: Boolean get() = stack.size > 1

    /** Enter a page; when already on that page, do not push it again. */
    fun push(route: Route) {
        if (route == Route.Chat) return reset()
        if (current != route) stack = stack + route
    }

    /** Enter a page from the sidebar: when going all the way back to the chat screen afterwards, the sidebar is open. */
    fun pushFromDrawer(route: Route) {
        fromDrawer = true
        push(route)
    }

    fun back(): Boolean {
        if (!canGoBack) return false
        stack = stack.dropLast(1)
        if (!canGoBack && fromDrawer) {
            fromDrawer = false
            reopenDrawer = true
        }
        return true
    }

    /** Bring [route] to the top: if it is already on the stack, go back to it (closing the pages above); if not, push it. */
    fun bringToTop(route: Route) {
        if (route == Route.Chat) return reset()
        val at = stack.indexOf(route)
        stack = if (at < 0) stack + route else stack.take(at + 1)
    }

    /** [route] leaves the page stack: if on top, this is going back one page; if buried below, it is pulled out; if not on the stack, nothing happens. */
    fun leave(route: Route) {
        if (route == Route.Chat || route !in stack) return
        if (current == route) back() else stack = stack - route
    }

    fun drawerReopened() {
        reopenDrawer = false
    }

    /** Keep only two layers, the chat screen and [route] (used for each onboarding step). */
    fun show(route: Route) {
        fromDrawer = false
        stack = normalize(listOf(route))
    }

    /** Return to the chat screen (when opening a conversation). */
    fun reset() {
        fromDrawer = false
        reopenDrawer = false
        stack = listOf(Route.Chat)
        resetSerial++
    }

    companion object {
        private const val DRAWER_MARK = "fromDrawer"

        private fun normalize(list: List<Route>): List<Route> =
            listOf(Route.Chat) + list.filter { it != Route.Chat }

        val Saver: Saver<NavStack, ArrayList<String>> = Saver(
            save = { ArrayList(it.stack.map(Route::name) + listOfNotNull(DRAWER_MARK.takeIf { _ -> it.fromDrawer })) },
            restore = { names ->
                NavStack(names.mapNotNull { n -> Route.entries.firstOrNull { it.name == n } }, fromDrawer = DRAWER_MARK in names)
            },
        )
    }
}

@Composable
fun rememberNavStack(first: Route = Route.Chat): NavStack =
    rememberSaveable(saver = NavStack.Saver) { NavStack(listOf(first)) }

/**
 * UI state of each page across page changes (scroll position, input fields, expanded subpages...). The rules follow the back stack:
 * while a page is still on the stack (shallower than the current page) it is kept, and going back restores it as is; once it leaves the stack (going back to a shallower page, or another page replacing it at the same level) it is dropped,
 * and the next time it is entered from its entry point it is a fresh page. Pages for which [keep] is true are always kept (root pages such as the chat screen and the Personal Assistant that you switch back and forth between).
 *
 * The caller remembers it outside the page transition: when the page frame changes form (pinned sidebar / drawer) [NavSlide] recomposes, and the state must not be lost with it.
 */
@Stable
class PageStates internal constructor(
    internal val holder: SaveableStateHolder,
    private val depths: HashMap<String, Int>,
    private val keep: (String) -> Boolean,
) {
    /** Enter the page [key] (at level [depth]): other pages at the same level or deeper have left the stack, so throw away the state they kept. */
    internal fun enter(key: String, depth: Int) {
        for (gone in stalePages(depths, key, depth, keep)) {
            depths -= gone
            holder.removeState(gone)
        }
        depths[key] = depth
    }

    internal companion object {
        /** Pages to drop when entering [key]/[depth]: no shallower than it, not itself, and not a permanently kept page. */
        fun stalePages(known: Map<String, Int>, key: String, depth: Int, keep: (String) -> Boolean): List<String> =
            known.filter { (k, d) -> k != key && d >= depth && !keep(k) }.keys.toList()

        val DepthsSaver: Saver<HashMap<String, Int>, ArrayList<String>> = Saver(
            save = { m -> ArrayList(m.map { (k, d) -> "$d:$k" }) },
            restore = { list -> HashMap(list.associate { it.substringAfter(':') to it.substringBefore(':').toInt() }) },
        )
    }
}

@Composable
fun rememberPageStates(keep: (String) -> Boolean = { false }): PageStates {
    val holder = rememberSaveableStateHolder()
    val depths = rememberSaveable(saver = PageStates.DepthsSaver) { HashMap() }
    return remember(holder, depths) { PageStates(holder, depths, keep) }
}

/**
 * Slide-in push transition between pages: when [depth] gets deeper the new page slides in from the right and the old page shifts slightly left (parallax); when it gets shallower, the reverse.
 * A replacement at the same level is treated as a push; when animations are turned off in the system ([MikaTheme.reduceMotion]) the page is replaced directly.
 * Content must use the value of [targetState] (the old page is still there during the animation), not read the live navigation state.
 *
 * When [states] is given, each page's UI state is stored there under [pageKey] (rules in [PageStates]); the same [pageKey] counts as the same page:
 * a change in the page's data alone does not replay the page transition, and two pages with the same name are never in the composition tree at once.
 */
@Composable
fun <T> NavSlide(
    targetState: T,
    depth: (T) -> Int,
    modifier: Modifier = Modifier,
    states: PageStates? = null,
    pageKey: (T) -> String = { it.toString() },
    content: @Composable AnimatedContentScope.(T) -> Unit,
) {
    val reduce = MikaTheme.reduceMotion
    if (states != null) {
        val key = pageKey(targetState)
        val level = depth(targetState)
        SideEffect { states.enter(key, level) }
    }
    AnimatedContent(
        targetState = targetState,
        modifier = modifier,
        transitionSpec = {
            if (reduce) {
                fadeIn(snap()) togetherWith fadeOut(snap())
            } else {
                val slide = tween<IntOffset>(MikaMotion.PAGE_MS, easing = MikaMotion.Decelerate)
                val forward = depth(targetState) >= depth(initialState)
                val spec = if (forward) {
                    (slideInHorizontally(slide) { it } + fadeIn(tween(140, easing = MikaMotion.Decelerate))) togetherWith
                        (slideOutHorizontally(slide) { -it / MikaMotion.NAV_PARALLAX } + fadeOut(tween(200, easing = MikaMotion.Decelerate)))
                } else {
                    (slideInHorizontally(slide) { -it / MikaMotion.NAV_PARALLAX } + fadeIn(tween(180, easing = MikaMotion.Decelerate))) togetherWith
                        (slideOutHorizontally(slide) { it } + fadeOut(tween(MikaMotion.PAGE_MS, easing = MikaMotion.Decelerate)))
                }
                spec.apply { targetContentZIndex = if (forward) 1f else -1f }
            }
        },
        label = "nav-slide",
        contentKey = { if (states != null) pageKey(it) else it },
    ) { page ->
        if (states != null) states.holder.SaveableStateProvider(pageKey(page)) { content(page) }
        else content(page)
    }
}
