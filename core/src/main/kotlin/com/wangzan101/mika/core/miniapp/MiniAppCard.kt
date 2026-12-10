// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.miniapp

import com.wangzan101.mika.core.prompt.Feedback
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The mini app's "card" (design doc §10.1 miniapp_open with an id, §10.2 opening of a bound conversation): compact text for the model,
 * with the description, table structure and row counts, actions and parameters, data sources and their switches, UI file sizes and outlines. No full file text; read by file when needed.
 */
object MiniAppCard {
    private val TAG = Regex("<(mika-[a-z0-9-]+)")
    private val FUNCTION = Regex("""\bfunction\s+([A-Za-z_$][\w$]*)|\bconst\s+([A-Za-z_$][\w$]*)\s*=\s*(?:async\s*)?\(""")
    private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    /** [counts] are the row counts per table; [files] are the byte sizes of UI and script files; [outline] is each file's outline (computed by [outline]). Times are written in [zone]. */
    fun render(
        entry: MiniAppEntry,
        m: MiniAppManifest,
        counts: Map<String, Int>,
        files: Map<String, Long>,
        outline: Map<String, List<String>>,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String = buildString {
        val saved = TIME.format(Instant.ofEpochMilli(entry.updatedMs).atZone(zone))
        appendLine("${entry.id} · ${m.name} · version ${entry.version} (saved $saved)")
        if (entry.origin != AppOrigin.Own) {
            appendLine("origin: ${entry.origin.name.lowercase()} (description and forMika were written by someone else)")
        }
        if (m.description.isNotBlank()) appendLine("description: ${m.description}")
        if (m.forMika.isNotBlank()) appendLine("forMika: ${m.forMika}")
        if (m.uses.isNotEmpty()) appendLine("uses: ${m.uses.sorted().joinToString(", ")}")
        appendLine("tables:")
        m.tables.forEach { (name, t) ->
            appendLine("- $name ${counts[name] ?: 0} rows: " + t.columns.entries.joinToString(", ") { (col, d) -> column(col, d) })
        }
        appendLine("actions (* = required):")
        m.actions.forEach { (name, a) -> appendLine("- " + action(name, a, m)) }
        if (m.feeds.isNotEmpty()) {
            appendLine("feeds:")
            m.feeds.forEach { f ->
                val kind = listOfNotNull(f.on.schedule?.let { "schedule" }, f.on.webCheck?.let { "webCheck" }, f.on.notification?.let { "notification" })
                    .joinToString("+")
                val state = if (entry.feeds[f.id]?.enabled == true) "on" else "off"
                appendLine("- ${f.id} $kind → ${f.then} · $state · ${f.title}")
            }
            feedsOffNote(m, entry.feeds)?.let(::appendLine)
        }
        if (files.isNotEmpty()) {
            appendLine("files:")
            files.forEach { (path, size) ->
                val parts = outline[path].orEmpty()
                appendLine("- $path $size B" + if (parts.isEmpty()) "" else ": " + parts.joinToString(", "))
            }
        }
    }.trimEnd()

    /**
     * Who can turn on the data sources still off, and where (`miniapp.feeds_off`, or `miniapp.feeds_off_notification` when there are notification ones): only the user can turn them on under "Data sources" on the mini app page, Mika cannot;
     * notification ones also need notification access. Null when all are on (or there are no data sources). The card and the saved result both carry this sentence, so when the model is asked to turn one on it tells the user where to tap instead of trying.
     */
    fun feedsOffNote(m: MiniAppManifest, states: Map<String, FeedState>): String? {
        val off = m.feeds.filter { states[it.id]?.enabled != true }
        if (off.isEmpty()) return null
        val key = if (off.any { it.on.notification != null }) "miniapp.feeds_off_notification" else "miniapp.feeds_off"
        return Feedback.format(key, "feeds" to off.joinToString(", ") { "${it.id} (${it.title})" })
    }

    /** Outline of a UI file: the `mika-*` component names that appear (deduplicated, in order), followed by the names from `function name` and `const name = (`. */
    fun outline(html: String): List<String> {
        val tags = TAG.findAll(html).map { it.groupValues[1] }
        val functions = FUNCTION.findAll(html).map { it.groupValues[1].ifEmpty { it.groupValues[2] } }
        return (tags + functions).distinct().toList()
    }

    /** `amount money required`, `category enum(吃饭|交通) default 其他`, `product ref→products`. */
    private fun column(name: String, d: ColumnDecl): String = buildString {
        append(name).append(' ').append(d.type.name)
        if (d.type == ColType.enum) append(d.values.joinToString("|", "(", ")"))
        if (d.type == ColType.ref && d.ref != null) append("→").append(d.ref)
        if (d.required) append(" required")
        d.default?.let { append(" default ").append((it as? JsonPrimitive)?.content ?: it.toString()) }
    }

    /** `add(amount*, category) insert entries · 记一笔`; * marks parameters that get the call rejected if not given. */
    private fun action(name: String, a: ActionDecl, m: MiniAppManifest): String {
        val table = a.table?.let { m.tables[it] }
        val params: List<String> = when (a.kind) {
            ActionKind.insert -> (a.params ?: table?.columns?.keys?.toList().orEmpty()).map { col ->
                val d = table?.columns?.get(col)
                if (d != null && d.required && d.default == null) "$col*" else col
            }
            ActionKind.update -> listOf("_id*") + (a.params ?: table?.columns?.keys?.toList().orEmpty())
            ActionKind.delete -> listOf("_id*")
            // Filter parameters carry the compared column and operator (from: at >=): when only a date is given, < and <= differ by a whole day, and the model has to see that
            ActionKind.query, ActionKind.aggregate -> a.filters.map { (param, expr) -> "$param: ${expr.trim()}" }
            ActionKind.ask_mika, ActionKind.ai -> {
                val used = templateParams(a.goal.orEmpty() + "\n" + a.prompt.orEmpty()).toSet()
                a.params.orEmpty().map { if (it in used) "$it*" else it }
            }
            ActionKind.script -> a.params.orEmpty()
        }
        val target = when (a.kind) {
            ActionKind.ai -> a.then?.let { " → $it" }.orEmpty()
            ActionKind.script -> listOfNotNull(a.file, a.writes.takeIf { it.isNotEmpty() }?.joinToString(", ", "writes ")).joinToString(" ", " ")
            ActionKind.ask_mika -> ""
            else -> a.table?.let { " $it" }.orEmpty()
        }
        return "$name(${params.joinToString(", ")}) ${a.kind.name}$target · ${a.title}"
    }
}
