// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.uistate

import kotlin.math.hypot
import kotlin.math.min

/**
 * One screen as shown to the model: the refs in [elements] are already model refs, [snapshotId] is this screen's prefix plus a sequence number ("p1", "w2"...);
 * [port] is the port's snapshot as is, [toPort] maps model ref -> port ref.
 */
data class ModelSnapshot(
    val snapshotId: String,
    val port: ScreenSnapshot,
    val elements: List<UiElement>,
    val toPort: Map<String, String>,
) {
    /** The snapshot with model refs; the irreversibility judgment and coordinate conversion both use it. */
    val screen: ScreenSnapshot by lazy {
        val refs = toPort.entries.associate { (model, original) -> original to model }
        port.copy(
            snapshotId = snapshotId,
            elements = elements,
            windows = port.windows.map { window -> window.copy(nodes = window.nodes.map { it.withRefs(refs) }) },
        )
    }
}

/** Why a ref could not be resolved; [wire] is written into the `cause` of the tool result. */
enum class StaleCause(val wire: String) {
    /** The snapshotId was not issued by this screen, or it is too old to be remembered. */
    SnapshotUnknown("snapshot_unknown"),
    /** The ref only appeared after the given screen: a new ref paired with an old snapshotId. */
    RefNotInSnapshot("ref_not_in_snapshot"),
    /** The ref is not in the latest screen: the element is gone, or the ref is wrong. */
    RefRetired("ref_retired"),
    /** The ref still exists, but the element has moved far since the screen the model saw. */
    ElementMoved("element_moved"),
}

sealed interface Resolved {
    /** [relocated]: the model gave the snapshotId of an older screen, and the ref still points to the same element in the latest screen. */
    data class Current(val portRef: String, val portSnapshotId: String, val relocated: Boolean) : Resolved
    data class Stale(val cause: StaleCause) : Resolved
}

/** Maximum center shift allowed for keeping an old ref: this fraction of the screen's short side (the same limit as the port's relocation). */
const val STABLE_REF_MAX_SHIFT = RELOCATE_MAX_SHIFT

/** How many screens back an old snapshotId can still be translated; anything older is treated as expired. */
private const val KEEP_CENTERS = 20

/**
 * Element refs that stay stable across screen reads. Port refs are only valid within one read; this keeps an unchanged element on the same model ref across two consecutive screens,
 * and translates it back to the port ref at action time; the port still handles expiry checks and relocation as before.
 *
 * The conditions for keeping an old ref are no looser than the port's relocation ([relocate]): the key (role + name + resource ID) is unique in both the old and new screens,
 * the foreground app has not changed, the previous named element in traversal order (the context) is the same or the page as a whole has not moved and the element is still in place,
 * and the center shift is at most [STABLE_REF_MAX_SHIFT] of the short side; elements in a list (inside a scrollable container) also need the page not to have scrolled and the element not to have moved.
 * Repeated same-named elements in a list (a row of "关注" (Follow)) always get a new ref: after a scroll the same position is already another row.
 * Elements with neither a name nor a resource ID cannot be recognized as the same one, and also get a new ref. Refs increase monotonically within a task; retired refs are never reused.
 *
 * snapshotId is [prefix] plus a sequence number: each screen has its own prefix, so the ID tells which screen it belongs to.
 */
class RefStabilizer(private val prefix: String = "s") {
    private var nextRef = 1
    private var count = 0
    var latest: ModelSnapshot? = null
        private set
    /** For each ref in the latest screen, the screen in which it first appeared; once a ref disappears from a screen it never comes back, so it exists continuously in [born, latest screen]. */
    private var born = mapOf<String, Int>()
    /** The center of each model ref in the last [KEEP_CENTERS] screens; limits the accumulated shift when an old snapshotId is translated. */
    private val centers = LinkedHashMap<Int, Map<String, Pair<Int, Int>>>()

    fun next(port: ScreenSnapshot): ModelSnapshot {
        val n = ++count
        val prev = latest?.takeIf { it.port.packageName == port.packageName }
        val shortSide = min(port.width, port.height)
        val before = prev?.let { locators(it.screen) }.orEmpty()
        val after = locators(port)
        val still by lazy { stationary(before, after, shortSide * SAME_SPOT_SHIFT) }
        val prevByKey = prev?.elements?.withIndex()?.groupBy { key(it.value) }.orEmpty()
        val newCount = port.elements.groupingBy(::key).eachCount()
        val toPort = LinkedHashMap<String, String>()
        val bornNow = HashMap<String, Int>()
        val elements = port.elements.mapIndexed { i, e ->
            val k = key(e)
            val old = prevByKey[k]?.singleOrNull()?.takeIf { (j, _) ->
                identifiable(e) && newCount[k] == 1 && relocate(before[j], before, after, shortSide) == Relocation.Found(i) &&
                    // List items get reused: only the same one if the page has not scrolled and it is still in place
                    (!(before[j].inList || after[i].inList) || (still && shift(before[j], after[i]) <= shortSide * SAME_SPOT_SHIFT))
            }?.value
            val ref = old?.ref ?: "@e${nextRef++}"
            bornNow[ref] = born[ref] ?: n
            toPort[ref] = e.ref
            e.copy(ref = ref)
        }
        born = bornNow
        centers[n] = elements.associate { it.ref to (it.centerX to it.centerY) }
        while (centers.size > KEEP_CENTERS) centers.remove(centers.keys.first())
        return ModelSnapshot("$prefix$n", port, elements, toPort).also { latest = it }
    }

    fun resolve(ref: String, snapshotId: String): Resolved {
        val cur = latest ?: return Resolved.Stale(StaleCause.SnapshotUnknown)
        val n = snapshotId.removePrefix(prefix).takeIf { snapshotId.startsWith(prefix) }?.toIntOrNull()
            ?: return Resolved.Stale(StaleCause.SnapshotUnknown)
        if (n < 1 || n > count) return Resolved.Stale(StaleCause.SnapshotUnknown)
        // For a screen that is too old, not even the set of refs it had was kept: report snapshot_unknown first, so an unknown/retired ref is not misreported as ref_retired.
        if (n != count && n !in centers) return Resolved.Stale(StaleCause.SnapshotUnknown)
        // The ref must really belong to that screen; a combination the model mixed up is not let through
        val from = born[ref] ?: return Resolved.Stale(StaleCause.RefRetired)
        if (from > n) return Resolved.Stale(StaleCause.RefNotInSnapshot)
        val portRef = cur.toPort[ref] ?: return Resolved.Stale(StaleCause.RefRetired)
        if (n != count) {
            // Even if it never moved far between screens, it may have moved far in total: count from the screen the model saw
            val then = centers[n]?.get(ref) ?: return Resolved.Stale(StaleCause.SnapshotUnknown)
            val now = centers[count]?.get(ref) ?: return Resolved.Stale(StaleCause.SnapshotUnknown)
            val limit = min(cur.port.width, cur.port.height) * STABLE_REF_MAX_SHIFT
            if (hypot((then.first - now.first).toDouble(), (then.second - now.second).toDouble()) > limit) return Resolved.Stale(StaleCause.ElementMoved)
        }
        return Resolved.Current(portRef, cur.port.snapshotId, relocated = n != count)
    }

    private fun identifiable(e: UiElement) = e.name.isNotBlank() || !e.resourceId.isNullOrBlank()

    private fun key(e: UiElement) = e.role + "\u0000" + e.name + "\u0000" + (e.resourceId ?: "")

    private fun shift(a: ElementLocator, b: ElementLocator) =
        hypot((a.centerX - b.centerX).toDouble(), (a.centerY - b.centerY).toDouble())

    /**
     * The same features as the port uses when reading the screen: the context is the previous named element in traversal order;
     * an element whose center falls inside another scrollable element's bounds counts as in a list (the port snapshot has no parent-child relations, so this is inferred from bounds).
     */
    private fun locators(s: ScreenSnapshot): List<ElementLocator> {
        val panes = s.elements.filter { it.scrollable && it.bounds.size == 4 }
        var last: String? = null
        return s.elements.map { e ->
            val x = normalize(e.centerX, s.width); val y = normalize(e.centerY, s.height)
            val inList = panes.any { p -> p !== e && x in p.bounds[0]..p.bounds[2] && y in p.bounds[1]..p.bounds[3] }
            ElementLocator(e.role, e.name, e.resourceId, e.centerX, e.centerY, last, e.hint, inList)
                .also { if (e.name.isNotBlank()) last = e.name }
        }
    }
}
