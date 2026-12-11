// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.replay

import com.wangzan101.mika.core.miniapp.PageValues
import com.wangzan101.mika.core.tool.ToolIndex
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** Import failed: [kind] lets the UI choose the wording, [problems] are the individual problems found by [RouteShareLint]. */
class RouteImportException(val kind: Kind, val problems: List<String> = emptyList()) :
    IllegalArgumentException("${kind.name}${if (problems.isEmpty()) "" else ": " + problems.joinToString("; ")}") {
    enum class Kind {
        /** Not a shared route (not JSON, missing fields, wrong field types). */
        NotRoute,
        /** This version does not recognize the version of the share format. */
        Unsupported,
        /** Recognized, but does not pass [RouteShareLint]. */
        Invalid,
    }
}

/**
 * Export and import of routes (Settings > Saved routes): export as the JSON text of a [RouteShare]; import first parses and validates,
 * and after preview and confirmation turns it into a route on this phone. Just files/text passed around, no registry involved.
 */
object RouteImport {
    /** Name for people to read in the list and in shares: the title taken on import, otherwise the template text. */
    fun displayName(r: Route): String = r.title?.takeIf { it.isNotBlank() } ?: PageValues.plain(r.template)

    /** Export: your own usage record (success/miss counts, disabled, last used time) is not taken along. */
    fun export(route: Route): RouteShare = RouteShare.of(
        route.copy(successes = 0, consecutiveMisses = 0, missStep = null, consecutiveBlocked = 0, blockedStep = null, disabled = false, lastUsedMs = 0L),
        displayName(route),
    )

    /**
     * Parses text shared by someone else: take from the first `{` to the last `}` (text forwarded from chat apps often has words before and after),
     * then run [RouteShareLint]. Throws [RouteImportException] on failure.
     */
    fun parse(text: String, tools: ToolIndex): RouteShare {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) throw RouteImportException(RouteImportException.Kind.NotRoute)
        val body = text.substring(start, end + 1)
        val obj = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()
        if (obj == null || obj["route"] !is JsonObject) throw RouteImportException(RouteImportException.Kind.NotRoute)
        val schema = (obj["schema"] as? JsonPrimitive)?.intOrNull
        if (schema != null && schema != RouteShare.SCHEMA) throw RouteImportException(RouteImportException.Kind.Unsupported)
        val share = try {
            RouteShare.decode(body)
        } catch (e: IllegalArgumentException) {
            throw RouteImportException(RouteImportException.Kind.NotRoute)
        }
        val problems = RouteShareLint.check(share, tools)
        if (problems.isNotEmpty()) throw RouteImportException(RouteImportException.Kind.Invalid, problems)
        return share
    }

    /** On accept, saved as a route on this phone: a new ID, the name taken from the shared title, usage record starting from zero. */
    fun toLocal(share: RouteShare, id: String, nowMs: Long, title: String = share.title): Route = share.route.copy(
        id = id, title = title, successes = 0, consecutiveMisses = 0, missStep = null, consecutiveBlocked = 0, blockedStep = null, disabled = false, lastUsedMs = nowMs,
    )

    /** When overwriting, [route] uses the ID of the route in the confirmation dialog and keeps that route's usage record. */
    fun save(store: RouteStore, route: Route, overwrite: Boolean) {
        if (overwrite) store.update(route.id) { replacing(route, listOf(it)) }
        else store.put(route)
    }

    /** Finds routes that may be overwritten, by template. */
    fun duplicates(route: Route, existing: List<Route>): List<Route> = existing.filter { sameTemplate(it, route) }

    /**
     * Name for a saved copy: use [base] if it is not taken, otherwise `base (2)`, `base (3)`... the first free one;
     * when [base] already ends with ` (n)`, continue numbering from the original name instead of stacking into `X (2) (2)`.
     */
    fun copyName(base: String, taken: Collection<String>): String {
        if (base !in taken) return base
        val root = NUMBERED.matchEntire(base)?.groupValues?.get(1) ?: base
        return generateSequence(2) { it + 1 }.map { "$root ($it)" }.first { it !in taken }
    }

    private val NUMBERED = Regex("(.*) \\((\\d+)\\)")
}
