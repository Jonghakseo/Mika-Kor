// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.replay

import com.wangzan101.mika.core.miniapp.PageValues
import com.wangzan101.mika.core.tool.ToolIndex
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.security.MessageDigest

/**
 * A shared route: the local route as is ([route]), plus a name and description for people to read.
 * The route format itself carries no personal data (see [RouteAnchors]: input fields store only hints, variable parts of the user's words are parameterized as slots,
 * anchors exclude numbers and amounts); before sharing, the UI shows the whole content to the user to confirm; on import it first goes through [RouteShareLint],
 * so whatever can be rejected at import time (unknown or non-replayable tools, mismatched fingerprint, over the limits) does not wait until run time.
 */
@Serializable
data class RouteShare(
    /** Version of the share format; import only accepts versions it knows. */
    val schema: Int = SCHEMA,
    val route: Route,
    val title: String,
    val summary: String = "",
    /** Path fingerprint computed by [RouteFingerprint]: the publishing side uses it to find duplicates (if someone already shared it, no need to upload again), the importing side checks that the content was not altered. */
    val fingerprint: String,
) {
    init {
        require(schema == SCHEMA) { "unsupported route share schema: $schema" }
    }

    fun encode(): String = json.encodeToString(serializer(), this)

    companion object {
        const val SCHEMA = 1
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        /** What is shared out of the app is the plain text: the page-value markers in the template (see [PageValues]) are removed. */
        fun of(route: Route, title: String, summary: String = ""): RouteShare {
            val shared = route.copy(template = PageValues.plain(route.template))
            return RouteShare(route = shared, title = title, summary = summary, fingerprint = RouteFingerprint.of(shared))
        }

        fun decode(s: String): RouteShare = json.decodeFromString(serializer(), s)
    }
}

/**
 * Path fingerprint: a hash of [samePath] semantics: each step's tool, arguments and target, plus the template, slot count and apps involved.
 * Anchors are not part of the fingerprint (they differ slightly on every screen read and do not count as different; the same trade-off as [samePath]), so the same route
 * recorded on different devices and systems has the same fingerprint, and the publishing side deduplicates by it. The encoding is hard-coded field by field and does not depend on a data class's toString,
 * so it stays stable across versions.
 */
object RouteFingerprint {
    fun of(r: Route): String {
        val d = MessageDigest.getInstance("SHA-256")
        fun line(vararg parts: String) {
            d.update(parts.joinToString("\u0000").toByteArray())
            d.update(LINE)
        }
        line(*r.packages.sorted().toTypedArray())
        // The template is computed on the plain text (page-value markers do not count as different, see PageValues)
        line(PageValues.plain(r.template), r.slots.toString())
        r.steps.forEach { s -> line(s.tool, s.argsJson, s.target?.encoded().orEmpty()) }
        return d.digest().joinToString("") { "%02x".format(it) }
    }

    private fun Selector.encoded(): String =
        listOf(role, name, resourceId.orEmpty(), bounds.joinToString(","), ordinal.toString(), uniqueAtRecord.toString())
            .joinToString("\u0000")

    private val LINE = byteArrayOf(0x0a)
}

/**
 * Import validation: hard structural constraints are rejected here; soft ones (anchors not matching after a UI redesign) are handled by the runtime mismatch fallback
 * and by version evolution ("update when someone gets it to work"), not blocked here. An empty problem list means it can be accepted.
 */
object RouteShareLint {
    fun check(share: RouteShare, tools: ToolIndex): List<String> {
        val problems = mutableListOf<String>()
        val r = share.route
        if (share.title.isBlank()) problems += "title is blank"
        if (r.template.isBlank()) problems += "template is blank"
        if (r.slots < 0) problems += "negative slot count"
        if (r.disabled) problems += "route is disabled"
        if (r.steps.size > MAX_ROUTE_STEPS) problems += "too many steps: ${r.steps.size} > $MAX_ROUTE_STEPS"
        if (share.encode().toByteArray(Charsets.UTF_8).size > MAX_ROUTE_BYTES) problems += "share exceeds $MAX_ROUTE_BYTES bytes"
        if (RouteFingerprint.of(r) != share.fingerprint) problems += "fingerprint does not match content"
        r.steps.forEachIndexed { i, s ->
            val info = tools[s.tool]
            when {
                info == null -> problems += "step ${i + 1}: unknown tool ${s.tool}"
                !info.routable -> problems += "step ${i + 1}: ${s.tool} is not a replayable action"
            }
            if (jsonObject(s.argsJson) == null) problems += "step ${i + 1}: args are not a JSON object"
        }
        return problems
    }

    /**
     * The apps the route will actually touch (package names recorded in anchors): when reviewing "is this really the declared task",
     * the apps written in the declaration must cover them, and a step that reaches an app outside the declaration should be blocked. Package names of both screens, before and after each action, count (the same as
     * the part of [Route.packages] that takes anchor package names when recording a route): when a tap jumps into another app, that app only appears in that step's after (after the last step there is no next step's before).
     */
    fun touchedPackages(share: RouteShare): Set<String> =
        share.route.steps.flatMap { listOfNotNull(it.before.packageName, it.after.packageName) }.toSet()

    private val json = Json { ignoreUnknownKeys = true }

    private fun jsonObject(s: String): JsonObject? = try {
        Json.parseToJsonElement(s.ifBlank { "{}" }) as? JsonObject
    } catch (e: SerializationException) {
        null
    }
}
