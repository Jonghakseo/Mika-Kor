// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.replay

import com.wangzan101.mika.core.miniapp.PageValues

/** Learned ways of doing things. */
interface RouteStore {
    fun all(): List<Route>
    fun put(r: Route)
    fun remove(id: String)
    fun clear()
    fun count(): Int

    /** Reads the route [id], rewrites it, writes it back; nothing changes when [change] returns null. Implementations used concurrently must lock the whole operation, so no other change can slip in between the read and the write. */
    fun update(id: String, change: (Route) -> Route?) {
        all().firstOrNull { it.id == id }?.let(change)?.let(::put)
    }

    /** When a route with the same template already exists (compared on the plain text, page-value markers do not count as different, see [sameTemplate]), the new route replaces the old one (see [replacing]). Implementations used concurrently must lock the whole operation. */
    fun putReplacing(r: Route) {
        val old = all().filter { sameTemplate(it, r) }
        put(replacing(r, old))
        old.filter { it.id != r.id }.forEach { remove(it.id) }
    }
}

/** Restores a disabled route: clears the miss count so it can be followed again next time. */
fun Route.restored(): Route = copy(disabled = false, consecutiveMisses = 0, missStep = null, consecutiveBlocked = 0, blockedStep = null)

/** The "a route was just disabled" entry in the run record (the name of a [com.wangzan101.mika.core.run.record.RunEvent.State]; the detail is the route ID). */
const val ROUTE_DISABLED_STATE = "route_disabled"

/** Same template: compared on the plain text (mini app page values carry a pair of invisible markers, see [PageValues]). */
fun sameTemplate(a: Route, b: Route): Boolean = PageValues.plain(a.template) == PageValues.plain(b.template)

/** Same route: every step has the same tool, arguments and target (anchors differ slightly on every screen read and do not count). */
fun samePath(a: Route, b: Route): Boolean =
    a.steps.size == b.steps.size && a.steps.zip(b.steps).all { (x, y) -> x.tool == y.tool && x.argsJson == y.argsJson && x.target == y.target }

/**
 * What the new route carries over when replacing an old route with the same template: the success count takes the maximum; if the path is unchanged, the miss count and disabled state are kept
 * (where the same route failed to match before should not be wiped by a new recording); if the path changed it is a new way of doing it, and the miss count starts from zero. If the new route has no name, the old one is kept.
 */
fun replacing(r: Route, old: List<Route>): Route {
    val successes = maxOf(r.successes, old.maxOfOrNull { it.successes } ?: 0)
    // If the new route has no name (the title taken on import), the old one is kept
    val title = r.title ?: old.firstNotNullOfOrNull { it.title }
    val same = old.firstOrNull { samePath(it, r) } ?: return r.copy(successes = successes, title = title)
    return r.copy(successes = successes, consecutiveMisses = same.consecutiveMisses, missStep = same.missStep,
        consecutiveBlocked = same.consecutiveBlocked, blockedStep = same.blockedStep, disabled = same.disabled, title = title)
}
