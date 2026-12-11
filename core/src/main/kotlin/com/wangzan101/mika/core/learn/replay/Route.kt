// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.replay

import com.wangzan101.mika.core.screen.uistate.ScreenSnapshot
import com.wangzan101.mika.core.screen.uistate.UiElement
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import com.wangzan101.mika.core.tool.LegacyNames
import com.wangzan101.mika.core.tool.ToolIndex
import com.wangzan101.mika.core.tool.Verb

/**
 * How a route identifies an element: refs are only valid within one screen read, so they are replaced by role, name, resource ID, position (0-999) and ordinal among similar elements.
 * An empty [name] means do not identify by name; a form like `{1}` means the name comes from a slot of this time's own words.
 * [uniqueAtRecord]: at recording time, these features found only this one element on that screen.
 */
@Serializable
data class Selector(
    val role: String,
    val name: String,
    val resourceId: String?,
    val bounds: List<Int>,
    val ordinal: Int,
    val uniqueAtRecord: Boolean = false,
)

/** Anchors of one screen: foreground package name + up to [RouteAnchors.MAX] stable text snippets. */
@Serializable
data class Anchors(val packageName: String?, val texts: List<String>)

/** [argsJson] has refs removed; slots in typed text are written as `{1}`. */
@Serializable
data class RouteStep(val tool: String, val argsJson: String, val target: Selector?, val before: Anchors, val after: Anchors)

/** A way of doing something that once succeeded. [template] is the sentence with the slot values in the user's words replaced by `{n}`. */
@Serializable
data class Route(
    val id: String,
    val template: String,
    val slots: Int,
    val packages: List<String>,
    val appVersions: Map<String, String>,
    val steps: List<RouteStep>,
    val successes: Int = 0,
    val consecutiveMisses: Int = 0,
    val missStep: Int? = null,
    /** How many times in a row the same step could not be executed or judged for environmental reasons ([ReplayOutcome.Diverged.blocked]), and that step; too many also disables the route (a route that is stuck for good no longer runs for nothing every time). */
    val consecutiveBlocked: Int = 0,
    val blockedStep: Int? = null,
    val disabled: Boolean = false,
    val lastUsedMs: Long,
    /** Name for people to read: on import, taken from the shared title (with a number when saved as a copy); self-learned routes have none, and the UI shows the template text. Not part of the fingerprint. */
    val title: String? = null,
)

/** Size limits of a route: number of steps and bytes on disk. */
const val MAX_ROUTE_STEPS = 60
const val MAX_ROUTE_BYTES = 64 * 1024

/**
 * Routes recorded before a rename: old tool names in the steps are replaced with the tool that can be recorded in routes now (for verbs present on several screens, the replayable set is taken).
 * Current names are left alone; unrecognized ones are kept, and replay stops at them as "not a replayable action".
 */
fun Route.withCurrentToolNames(legacy: LegacyNames, tools: ToolIndex): Route {
    if (steps.all { tools[it.tool] != null }) return this
    return copy(steps = steps.map { st ->
        if (tools[st.tool] != null) st else legacy.resolve(st.tool) { tools[it]?.routable == true }?.let { st.copy(tool = it) } ?: st
    })
}

object RouteCodec {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    fun encode(r: Route): String = json.encodeToString(Route.serializer(), r)
    fun decode(s: String): Route = json.decodeFromString(Route.serializer(), s)
}

/** Takes selectors and anchors from a screen read. */
object RouteAnchors {
    const val MAX = 3
    private const val MAX_LEN = 12
    /** Numbers, times, amounts and the like may change every time; not used as anchors. */
    private val VOLATILE = Regex("[0-9０-９¥￥$€£%]")
    private val LIST_ROLES = setOf("list", "grid", "recycler", "scroll")

    fun stable(text: String): Boolean {
        val t = text.trim()
        return t.length in 1..MAX_LEN && !VOLATILE.containsMatchIn(t)
    }

    private fun container(e: UiElement) = e.scrollable || e.role.lowercase() in LIST_ROLES

    private fun inside(e: UiElement, c: UiElement) = e !== c && e.bounds.size == 4 && c.bounds.size == 4 &&
        e.bounds[0] >= c.bounds[0] && e.bounds[1] >= c.bounds[1] && e.bounds[2] <= c.bounds[2] && e.bounds[3] <= c.bounds[3]

    /**
     * Text usable as anchors, deduplicated in on-screen order, with those that have a resource ID first. Items in lists and scrollable areas are content (contacts, messages, products),
     * and text in input fields was written by the user; none of these count. Only the fixed frame of the page is taken (title bar, tabs, buttons).
     */
    fun texts(s: ScreenSnapshot): List<String> {
        val boxes = s.elements.filter(::container)
        return s.elements
            .filter { e -> !e.editable && !container(e) && boxes.none { inside(e, it) } && stable(e.name) }
            .sortedBy { it.resourceId == null }
            .map { it.name.trim() }.distinct()
    }

    fun before(s: ScreenSnapshot?, target: UiElement?): Anchors {
        if (s == null) return Anchors(null, emptyList())
        val self = target?.name?.trim()
        return Anchors(s.packageName, texts(s).filter { it != self }.take(MAX))
    }

    /** Text that newly appeared after the action (not on the screen before the action). */
    fun after(before: ScreenSnapshot?, after: ScreenSnapshot): Anchors {
        val old = before?.let(::texts)?.toSet().orEmpty()
        return Anchors(after.packageName, texts(after).filter { it !in old }.take(MAX))
    }

    /**
     * The name in a selector: for input fields only the hint is kept (empty if none), since that is UI and not text written by the user;
     * other elements' names must be stable like anchors (short, no digits), otherwise no name is stored and identification relies only on role, resource ID and ordinal.
     */
    fun storedName(e: UiElement): String = when {
        e.editable -> if (e.hint && stable(e.name)) e.name.trim() else ""
        stable(e.name) -> e.name.trim()
        else -> ""
    }

    fun selector(s: ScreenSnapshot, e: UiElement): Selector {
        val name = storedName(e)
        // Identify by the stored features: if no name was stored, compare only role and resource ID
        fun same(x: UiElement) = x.role == e.role && x.resourceId == e.resourceId && (name.isEmpty() || x.name.trim() == e.name.trim())
        val ordinal = s.elements.takeWhile { it !== e }.count(::same)
        return Selector(e.role, name, e.resourceId, e.bounds, ordinal, uniqueAtRecord = s.elements.count(::same) == 1)
    }

    /** The smallest element containing the point (0-999); among equally small ones, clickable ones first. */
    fun elementAt(s: ScreenSnapshot, x: Int, y: Int): UiElement? = s.elements
        .filter { it.bounds.size == 4 && x in it.bounds[0]..it.bounds[2] && y in it.bounds[1]..it.bounds[3] }
        .minWithOrNull(compareBy<UiElement> { (it.bounds[2] - it.bounds[0]).toLong() * (it.bounds[3] - it.bounds[1]) }.thenBy { !it.clickable })
}

/** An effective write: ok and the UI changed, or the input read-back matches; launching an app or opening a link counts once it succeeds (the port has already waited for the target to be in the foreground). */
fun effectiveWrite(verb: Verb?, result: JsonObject): Boolean {
    if (result["ok"] != JsonPrimitive(true)) return false
    return result["changed"] == JsonPrimitive(true) || result["verification"] == JsonPrimitive("match") ||
        (verb in OPENS && result["changed"] != JsonPrimitive(false))
}

/** Open app, open link: success means it reached the target. */
internal val OPENS = setOf(Verb.LaunchApp, Verb.OpenLink)
