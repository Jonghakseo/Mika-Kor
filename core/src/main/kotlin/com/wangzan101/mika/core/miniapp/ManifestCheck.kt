// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.miniapp

import kotlinx.serialization.json.JsonPrimitive
import java.util.regex.PatternSyntaxException

/**
 * Checks the manifest item by item: each returned entry is one English sentence starting with the path of the error (such as `actions.add.table: no table "entry"`),
 * read directly by the model building the mini app and by the import screen. An empty list means it passed.
 */
object ManifestCheck {
    /** Naming rule shared by table names, column names, action names and data source ids. */
    private val NAME = Regex("^[a-z][a-z0-9_]{0,39}$")
    private val HH_MM = Regex("^([01][0-9]|2[0-3]):[0-5][0-9]$")
    private val FILTER_OPS = setOf("=", "!=", "<", "<=", ">", ">=", "like")
    private const val FILTER_FORM = "expected \"<column> <op>\" with op one of = != < <= > >= like"

    /** Columns the runtime adds to every table automatically; actions may reference them. */
    private val INTERNAL_COLUMNS = setOf("_id", "_created", "_updated", "_source")
    private val WRITE_KINDS = setOf(ActionKind.insert, ActionKind.update, ActionKind.delete)
    private val TABLE_KINDS = WRITE_KINDS + setOf(ActionKind.query, ActionKind.aggregate)

    /** These action kinds must first declare the matching capability in uses. */
    internal val KIND_USES = mapOf(ActionKind.ai to "ai", ActionKind.ask_mika to "task", ActionKind.script to "script")
    private const val MIN_EVERY_MINUTES = 15
    private const val MAX_LIMIT = 1000

    /** [files] are the file paths in this version's package (relative to the version directory), used to check that ui and scripts exist. */
    fun issues(m: MiniAppManifest, files: Set<String>): List<String> = buildList {
        if (m.schema != 1) add("schema: unsupported ${m.schema}")
        if (m.name.isBlank()) add("name: empty")
        if (m.lib != 1) add("lib: unsupported ${m.lib}")
        m.uses.filter { it !in KNOWN_USES }.forEach { add("uses: unknown \"$it\"") }
        if (m.ui !in files) add("ui: missing ${m.ui}")
        m.tables.forEach { (name, table) -> checkTable(m, name, table) }
        m.actions.forEach { (name, action) -> checkAction(m, name, action, files) }
        val seen = mutableSetOf<String>()
        m.feeds.forEach { feed ->
            checkFeed(m, feed)
            if (!seen.add(feed.id)) add("feeds.${feed.id}.id: duplicate")
        }
    }

    private fun MutableList<String>.checkTable(m: MiniAppManifest, name: String, table: TableDecl) {
        val at = "tables.$name"
        if (!NAME.matches(name)) add("$at: bad name")
        if (table.columns.isEmpty()) add("$at.columns: no columns")
        table.columns.forEach { (col, decl) ->
            val c = "$at.columns.$col"
            if (!NAME.matches(col)) add("$c: bad name")
            if (decl.type == ColType.ref) when {
                decl.ref == null -> add("$c.ref: required for ref")
                decl.ref !in m.tables -> add("$c.ref: no table \"${decl.ref}\"")
            }
            if (decl.type == ColType.enum) {
                if (decl.values.isEmpty()) add("$c.values: enum needs values")
                else if (decl.default != null && (decl.default as? JsonPrimitive)?.takeIf { it.isString }?.content !in decl.values) {
                    add("$c.default: not one of values")
                }
            }
        }
    }

    private fun MutableList<String>.checkAction(m: MiniAppManifest, name: String, a: ActionDecl, files: Set<String>) {
        val at = "actions.$name"
        if (!NAME.matches(name)) add("$at: bad name")
        KIND_USES[a.kind]?.let { use -> if (use !in m.uses) add("$at.kind: needs uses \"$use\"") }
        if (a.kind in TABLE_KINDS) {
            val table = a.table?.let { m.tables[it] }
            when {
                a.table == null -> add("$at.table: required for ${a.kind}")
                table == null -> add("$at.table: no table \"${a.table}\"")
                else -> checkColumns(at, a, table.columns.keys + INTERNAL_COLUMNS)
            }
        }
        // The params of an insert leave out a column that is required and has no default: the engine rejects it as required if not given and as an unknown parameter if given, so this action can never write
        if (a.kind == ActionKind.insert && a.params != null) {
            a.table?.let { m.tables[it] }?.columns.orEmpty().filter { (col, d) -> d.required && d.default == null && col !in a.params }
                .keys.forEach { add("$at.params: required column \"$it\" has no default and is not a param") }
        }
        if (a.limit != null && a.limit !in 1..MAX_LIMIT) add("$at.limit: must be 1..$MAX_LIMIT")
        if (a.kind == ActionKind.ask_mika && a.goal.isNullOrBlank()) add("$at.goal: required for ask_mika")
        if (a.kind == ActionKind.ai && a.prompt.isNullOrBlank()) add("$at.prompt: required for ai")
        // Templates may only reference this call's parameters (design doc §7.1): every referenced one must be listed in params
        listOfNotNull(a.goal?.takeIf { a.kind == ActionKind.ask_mika }?.let { "goal" to it }, a.prompt?.takeIf { a.kind == ActionKind.ai }?.let { "prompt" to it })
            .forEach { (field, template) ->
                templateParams(template).filter { it !in a.params.orEmpty() }
                    .forEach { add("$at.$field: placeholder {{$it}} is not a declared param of $name") }
            }
        a.then?.let { writeActionIssue(m, it) }?.let { add("$at.then: $it") }
        if (a.kind == ActionKind.script) when {
            a.file == null -> add("$at.file: required for script")
            a.file !in files -> add("$at.file: missing ${a.file}")
        }
        a.writes.filter { writeActionIssue(m, it) != null }.forEach { add("$at.writes: \"$it\" is not a write action") }
    }

    /** Every column referenced in an action must be in the table (internal columns included); the values of filters are "column operator". */
    private fun MutableList<String>.checkColumns(at: String, a: ActionDecl, known: Set<String>) {
        fun refs(field: String, cols: List<String>) = cols.filter { it !in known }.forEach { add("$at.$field: no column \"$it\"") }
        refs("params", a.params.orEmpty())
        a.filters.forEach { (param, expr) ->
            val parts = expr.trim().split(Regex("\\s+"))
            when {
                parts.size != 2 || parts[1] !in FILTER_OPS -> add("$at.filters.$param: $FILTER_FORM")
                parts[0] !in known -> add("$at.filters.$param: no column \"${parts[0]}\"")
            }
        }
        a.orderBy?.let { order ->
            val parts = order.trim().split(Regex("\\s+"))
            when {
                parts.size !in 1..2 || (parts.size == 2 && parts[1] !in setOf("asc", "desc")) -> add("$at.orderBy: expected \"<column> [asc|desc]\"")
                parts[0] !in known -> add("$at.orderBy: no column \"${parts[0]}\"")
            }
        }
        refs("groupBy", a.groupBy)
        refs("sum", a.sum)
        refs("avg", a.avg)
        refs("min", a.min)
        refs("max", a.max)
    }

    /** When [name] is not a write action, gives the reason; null if it is. */
    private fun writeActionIssue(m: MiniAppManifest, name: String): String? {
        val target = m.actions[name] ?: return "no action \"$name\""
        return if (target.kind in WRITE_KINDS) null else "not a write action"
    }

    private fun MutableList<String>.checkFeed(m: MiniAppManifest, f: FeedDecl) {
        val at = "feeds.${f.id}"
        if (!NAME.matches(f.id)) add("$at.id: bad name")
        val on = f.on
        val kinds = listOfNotNull(on.schedule?.let { "schedule" }, on.webCheck?.let { "webCheck" }, on.notification?.let { "notification" })
        if (kinds.size != 1) add("$at.on: needs exactly one of schedule, webCheck, notification")
        on.schedule?.let { s ->
            val p = "$at.on.schedule"
            if (s.everyMinutes == null && s.dailyAt.isEmpty()) add("$p: needs everyMinutes or dailyAt")
            if (s.everyMinutes != null && s.everyMinutes < MIN_EVERY_MINUTES) add("$p.everyMinutes: must be at least $MIN_EVERY_MINUTES")
            s.dailyAt.filter { !HH_MM.matches(it) }.forEach { add("$p.dailyAt: \"$it\" is not HH:mm") }
            s.weekdays.filter { it !in 1..7 }.forEach { add("$p.weekdays: $it is not 1..7") }
        }
        on.webCheck?.let { w ->
            if (w.everyMinutes < MIN_EVERY_MINUTES) add("$at.on.webCheck.everyMinutes: must be at least $MIN_EVERY_MINUTES")
        }
        on.notification?.let { n ->
            try { Regex(n.match) } catch (_: PatternSyntaxException) { add("$at.on.notification.match: bad regex") }
        }
        // Scheduled and web-condition sources are fetched by an unattended Run, which has to be told what to do
        kinds.filter { it != "notification" }.forEach { if (f.goal.isNullOrBlank()) add("$at.goal: required for $it") }
        val issue = writeActionIssue(m, f.then)
        if (issue != null) add("$at.then: $issue")
        else m.actions.getValue(f.then).let { then ->
            then.table?.let { m.tables[it] }?.let { table ->
                f.fill.keys.forEach { k -> fillIssue(f.then, then, table, k)?.let { add("$at.fill: $it") } }
            }
            on.notification?.let { n -> requiredParamIssues(m, f, then, n).forEach { add("$at.fill: $it") } }
        }
        if (f.ai && "ai" !in m.uses) add("$at.ai: needs uses \"ai\"")
    }

    /**
     * When notification data source [f] is hit, parameters have only three sources, matching [Feeds.matchNotice] and [Feeds.fillExtracted]: written in fill;
     * captured by a regex named group and a column the then action accepts; filled in by the light model when ai is on, and a column the action accepts. If a required parameter of the then action ([Feeds.requiredParams]:
     * columns of insert that are required with no default, `_id` for update and delete) has none of these sources, no hit can ever be written and nothing leaves a trace, so point it out on save.
     * Scheduled and web-condition sources are carried out by Mika, which supplies the parameters itself; they do not go through here.
     */
    private fun requiredParamIssues(m: MiniAppManifest, f: FeedDecl, then: ActionDecl, n: NotificationOn): List<String> {
        val accepted = Feeds.acceptedColumns(then, m).toSet()
        val groups = Feeds.groupNames(n.match).toSet()
        // When the action itself does not accept a required insert column, no parameter from anywhere can be written; actions.*.params already reported it, so do not repeat it here
        return Feeds.requiredParams(then, m)
            .filter { p -> p !in f.fill && (if (p in accepted) p !in groups && !f.ai else then.kind != ActionKind.insert) }
            .map { p ->
                // The row that update or delete points at can only be fixed in fill: do not lead toward inventing an _id; to record each notification, use an insert
                if (p == "_id") "${then.kind} action \"${f.then}\" needs \"_id\" in fill: a notification can only " +
                    "${then.kind} one fixed row; to record each notification, use an insert action"
                else "required param \"$p\" of ${f.then} has no source: put it in fill, " +
                    "capture it with a named group (?<$p>…) in match, or set \"ai\": true"
            }
    }

    /**
     * Whether the fill key [key] would be rejected when passed to write action [then] (named [name]), consistent with the action engine's rules for accepting parameters:
     * _id is only accepted by change and delete; other internal columns are filled by the engine; the rest must be columns the action accepts (for insert and update it is params, the whole table's columns if not set; delete accepts no columns). null means it is fine.
     */
    private fun fillIssue(name: String, then: ActionDecl, table: TableDecl, key: String): String? = when {
        key == "_id" && then.kind != ActionKind.insert -> null
        key in INTERNAL_COLUMNS -> "\"$key\" is filled in automatically"
        key !in table.columns -> "no column \"$key\""
        then.kind == ActionKind.delete || key !in (then.params ?: table.columns.keys) -> "\"$key\" is not a param of $name"
        else -> null
    }
}
