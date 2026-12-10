// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.browser

/**
 * Where the browser page's web view is attached. There is only one web tab (kept in the process), but the browser page may exist in several places at once: when the app's UI has more than one instance
 * (another one opened from a notification, the home screen or another app, covering the original), each instance may be sitting on the browser page, and each leaves a container for the web page.
 * A view can only be attached to one container at a time; attached to the wrong one (the covered one), the user sees just a blank area.
 *
 * Rule: attach to the place, among those with a container, that most recently came back to the foreground ([started]); on a tie, the later one. When that place goes away, move to the one among the rest that most recently came back to the foreground.
 * [close] tells the caller whether the last place went away: only when the last one goes (and not for a rotation) is the web page closed; another place leaving the browser page doesn't close a page someone else is viewing.
 *
 * [C] is the container holding the view, [A] is the UI this place lives in (the view's context switches to it when attached). Call only on the main thread.
 */
class PageHosts<C : Any, A : Any> {
    /** One browser page place. */
    class Host<C : Any, A : Any>(val activity: A) {
        /** The container this place currently leaves for the web page; null when no web page is open. */
        var container: C? = null
            internal set
        internal var startedAt = 0L
    }

    private val hosts = mutableListOf<Host<C, A>>()
    private var clock = 0L

    /** This place entered the browser page. */
    fun open(host: Host<C, A>) {
        if (host !in hosts) hosts += host
    }

    /** This place left the browser page (or its UI is gone); returns true when there is no other browser page left. */
    fun close(host: Host<C, A>): Boolean {
        hosts.remove(host)
        host.container = null
        return hosts.isEmpty()
    }

    /** This place came back to the foreground (became visible). */
    fun started(host: Host<C, A>) {
        host.startedAt = ++clock
    }

    /** This place's container appeared or went away. */
    fun setContainer(host: Host<C, A>, container: C?) {
        host.container = container
    }

    /** The place the view should attach to: among the places still on the browser page with a container, the one that most recently came back to the foreground; null when none. */
    fun target(): Host<C, A>? =
        hosts.withIndex().filter { it.value.container != null }
            .maxWithOrNull(compareBy<IndexedValue<Host<C, A>>>({ it.value.startedAt }, { it.index }))?.value
}
