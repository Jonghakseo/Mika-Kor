// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.miniapp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.ZoneId

/** The result of one action. */
sealed interface ActionResult {
    /** Written: [batch] is the undo number, [rows] are the affected _ids; [note] is an attached note: for an undo it says what was skipped, for a script action it is the message the script gave. */
    data class Wrote(val batch: Long, val op: String, val rows: List<Long>, val note: String? = null) : ActionResult

    /** Result of a query or aggregate; [total] is the row count without truncation. */
    data class Rows(val columns: List<String>, val rows: List<List<JsonElement>>, val total: Int) : ActionResult

    /** Not executed, database untouched; [code] is for programs to tell apart, [message] is one English sentence. */
    data class Rejected(val code: String, val message: String) : ActionResult

    /** ask_mika, ai and script are not executed by the engine; they are handed back as is to the caller to handle (database untouched). */
    data class Deferred(val action: String, val decl: ActionDecl, val params: JsonObject) : ActionResult
}

/**
 * One line of the change log ([ActionEngine.recent]): the [op] that [action] (an undo is `undo:<batch>`) did on [table] in batch [batch],
 * [source] is the write source, [summary] looks like `entries +1`.
 */
data class LogLine(val batch: Long, val atMs: Long, val source: String, val action: String, val op: String, val table: String, val summary: String)

/**
 * Runs an action declared in a mini app manifest (design doc §7.1, §7.3). This is the only entry point for writes: parameters are validated per column,
 * the internal columns _created, _updated, _source are filled here; each write is one batch, in the same transaction as its change log entries in _mika_log.
 * Undo works per batch and only restores fields "not changed again since". After each committed write or undo, [onWrite] is called (to bump the data version).
 */
class ActionEngine(
    private val db: SqlDb,
    private val manifest: MiniAppManifest,
    private val clock: () -> Long,
    private val zone: ZoneId,
    private val onWrite: () -> Unit = {},
) {
    /** Runs one action. A write action is its own batch; queries are not logged; ask_mika, ai and script return [ActionResult.Deferred]. */
    fun run(action: String, params: JsonObject, source: String): ActionResult {
        val decl = manifest.actions[action] ?: return noAction(action)
        return try {
            when (decl.kind) {
                ActionKind.insert, ActionKind.update, ActionKind.delete -> write(listOf(action to params), source)
                ActionKind.query -> query(decl, params)
                ActionKind.aggregate -> aggregate(decl, params)
                ActionKind.ask_mika, ActionKind.ai, ActionKind.script -> ActionResult.Deferred(action, decl, params)
            }
        } catch (e: Reject) {
            e.result
        }
    }

    /** Combines several write actions into one batch (for scripts and data sources writing several rows at once); if any one fails, nothing is written. */
    fun runBatch(writes: List<Pair<String, JsonObject>>, source: String): ActionResult {
        if (writes.isEmpty()) return ActionResult.Rejected("bad_params", "no writes")
        writes.forEach { (name, _) ->
            val decl = manifest.actions[name] ?: return noAction(name)
            if (decl.kind !in WRITE_KINDS) return ActionResult.Rejected("not_write", "\"$name\" is not a write action")
        }
        return try {
            write(writes, source)
        } catch (e: Reject) {
            e.result
        }
    }

    /**
     * Undoes batch [batch]: in reverse seq order, inserted rows are deleted, deleted rows put back, changed ones changed back. A changed field is only changed back while its current value is still the one that batch wrote;
     * fields changed again later, tables and columns removed by later versions, and rows already gone (or already back) are skipped and written into the note. The undo itself is a new batch.
     */
    fun undo(batch: Long, source: String): ActionResult {
        val now = clock()
        val result = try {
            db.tx {
                val mark = "undone:$batch"
                if (db.query("SELECT 1 FROM _mika_meta WHERE key = ?", listOf(mark)).rows.isNotEmpty()) {
                    reject("already_undone", "batch $batch was already undone")
                }
                val entries = db.query(
                    "SELECT tbl, row, op, old, new FROM _mika_log WHERE batch = ? ORDER BY seq DESC", listOf(batch),
                ).rows.map { LogEntry(it[0] as String, it[1] as Long, it[2] as String, parse(it[3]), parse(it[4])) }
                if (entries.isEmpty()) reject("no_batch", "no batch $batch in the change log (it keeps 30 days)")

                val dropped = entries.map { it.table }.distinct().filterTo(mutableSetOf()) {
                    BatchNumbers.lastTableDrop(db, it) >= batch
                }
                // Older versions did not record table drops. If the same ID was really inserted later, the original row can no longer be undone.
                // The insert written when undoing a delete puts the same row back, so earlier operations on that row can still be undone.
                val reused = db.query(
                    "SELECT DISTINCT tbl, row FROM _mika_log WHERE batch > ? AND op = 'insert' AND action NOT LIKE 'undo:%'",
                    listOf(batch),
                ).rows.mapTo(mutableSetOf()) { it[0] as String to it[1] as Long }
                val log = Log(nextBatch(), now, "undo:$batch", source)
                val skips = Skips(multiRow = entries.distinctBy { it.table to it.row }.size > 1)
                val rows = entries.mapNotNull { entry ->
                    when {
                        entry.table in dropped -> null.also { skips.tables += entry.table }
                        (entry.table to entry.row) in reused -> null.also { skips.goneRows += "${entry.table}#${entry.row}" }
                        else -> undoEntry(entry, log, skips, now)
                    }
                }.distinct()
                if (rows.isEmpty()) reject("nothing_to_undo", "nothing left to undo in batch $batch: ${skips.note()}")
                db.exec("INSERT INTO _mika_meta (key, value) VALUES (?, ?)", listOf(mark, log.batch.toString()))
                prune(now, log.batch)
                ActionResult.Wrote(log.batch, "undo", rows, skips.note())
            }
        } catch (e: Reject) {
            return e.result
        }
        onWrite()
        return result
    }

    /** The latest batch that inserted row [row] of [table] (putting back a deleted row on undo is also recorded as an insert); null if not in the change log. */
    fun insertBatch(table: String, row: Long): Long? = db.query(
        "SELECT batch FROM _mika_log WHERE tbl = ? AND row = ? AND op = 'insert' ORDER BY batch DESC LIMIT 1", listOf(table, row),
    ).rows.firstOrNull()?.single() as Long?

    /**
     * The latest [limit] lines of the change log (for the "Change log" on the management page), newest first. The same kind of operation by the same action on the same table within a batch is merged into one line,
     * and [LogLine.summary] is written as "table +rows" (insert), "table ~rows" (change), "table -rows" (delete).
     */
    fun recent(limit: Int): List<LogLine> = db.query(
        "SELECT batch, max(at), min(source), coalesce(action, ''), op, tbl, count(DISTINCT row) FROM _mika_log " +
            "GROUP BY batch, action, tbl, op ORDER BY batch DESC, min(seq) LIMIT ?",
        listOf(limit.coerceAtLeast(0)),
    ).rows.map { r ->
        val op = r[4] as String
        val table = r[5] as String
        LogLine(r[0] as Long, r[1] as Long, r[2] as String, r[3] as String, op, table, "$table ${OP_SIGNS[op] ?: "?"}${r[6]}")
    }

    /** Batches already undone (still in the change log); the management page uses this to stop offering "Undo". */
    fun undone(): Set<Long> = db.query("SELECT substr(key, 8) FROM _mika_meta WHERE key LIKE 'undone:%'")
        .rows.mapNotNull { (it.single() as String).toLongOrNull() }.toSet()

    /** Row count of each table (for the card and the export confirmation). */
    fun counts(): Map<String, Int> = manifest.tables.keys.associateWith { t ->
        (db.query("SELECT count(*) FROM ${SchemaSql.quote(t)}").rows.single().single() as Long).toInt()
    }

    // ---- Writes ----

    private fun write(writes: List<Pair<String, JsonObject>>, source: String): ActionResult {
        val now = clock()
        val result = db.tx {
            val log = Log(nextBatch(), now, null, source)
            val rows = writes.mapIndexed { i, (name, params) ->
                try {
                    writeOne(log, name, manifest.actions.getValue(name), params, now)
                } catch (e: Reject) {
                    // With several items in a batch, say which one it was
                    if (writes.size == 1) throw e
                    throw Reject(e.result.copy(message = "#${i + 1} $name: ${e.result.message}"))
                }
            }
            prune(now, log.batch)
            val ops = writes.map { manifest.actions.getValue(it.first).kind.name }.distinct()
            ActionResult.Wrote(log.batch, ops.singleOrNull() ?: "mixed", rows.distinct())
        }
        onWrite()
        return result
    }

    /** Runs one write action and returns the _id of the affected row. */
    private fun writeOne(log: Log, name: String, decl: ActionDecl, params: JsonObject, now: Long): Long {
        val (table, t) = table(decl)
        val accepted = when (decl.kind) {
            ActionKind.delete -> emptySet()
            else -> (decl.params ?: t.columns.keys.toList()).toSet()
        }
        checkParams(params, accepted, idAllowed = decl.kind != ActionKind.insert)
        val q = SchemaSql.quote(table)
        return when (decl.kind) {
            ActionKind.insert -> {
                val values = t.columns.mapValues { (col, cd) ->
                    val v = if (col in params) convert(col, cd, params.getValue(col), now) else defaultOf(col, cd, now)
                    if (v == null && cd.required) reject("bad_params", "$col is required")
                    v
                }
                val cols = listOf("_created", "_updated", "_source") + values.keys
                db.exec(
                    "INSERT INTO $q (${cols.joinToString(", ", transform = SchemaSql::quote)}) VALUES (${cols.joinToString(", ") { "?" }})",
                    listOf<Any?>(now, now, log.source) + values.values,
                )
                val id = db.query("SELECT last_insert_rowid()").rows.single().single() as Long
                log.add(name, table, id, "insert", null, readRow(table, id))
                id
            }
            ActionKind.update -> {
                val id = rowId(params)
                val fields = params.filterKeys { it != "_id" }
                if (fields.isEmpty()) reject("bad_params", "nothing to update")
                val values = fields.mapValues { (col, v) ->
                    val cd = t.columns[col] ?: reject("bad_manifest", "no column \"$col\"")
                    convert(col, cd, v, now).also { if (it == null && cd.required) reject("bad_params", "$col is required") }
                }
                val before = readRow(table, id) ?: noRow(table, id)
                db.exec(
                    "UPDATE $q SET ${values.keys.joinToString("") { "${SchemaSql.quote(it)} = ?, " }}_updated = ? WHERE _id = ?",
                    values.values.toList() + now + id,
                )
                val after = readRow(table, id)!!
                log.add(name, table, id, "update", before.only(values.keys), after.only(values.keys))
                id
            }
            ActionKind.delete -> {
                val id = rowId(params)
                val before = readRow(table, id) ?: noRow(table, id)
                db.exec("DELETE FROM $q WHERE _id = ?", listOf(id))
                log.add(name, table, id, "delete", before, null)
                id
            }
            else -> error("not a write: ${decl.kind}")
        }
    }

    /** Every parameter name must be in [accepted]; internal columns are filled by the engine and not accepted (_id is only used to point at the row for change and delete). */
    private fun checkParams(params: JsonObject, accepted: Set<String>, idAllowed: Boolean) {
        params.keys.forEach { k ->
            when {
                k == "_id" && idAllowed -> Unit
                k in INTERNAL_COLUMNS -> reject("bad_params", "parameter \"$k\" is filled in automatically")
                k !in accepted -> reject("bad_params", "unknown parameter \"$k\"")
            }
        }
    }

    private fun rowId(params: JsonObject): Long {
        val v = params["_id"] ?: reject("bad_params", "_id is required")
        return (v as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()
            ?: reject("bad_params", "_id: expected an integer row id")
    }

    private fun convert(name: String, cd: ColumnDecl, v: JsonElement, now: Long): Any? =
        Values.toDb(name, cd, v, now, zone).getOrElse { reject("bad_params", it.message ?: "$name: bad value") }

    private fun defaultOf(col: String, cd: ColumnDecl, now: Long): Any? = try {
        Values.defaultOf(cd, now, zone)
    } catch (e: IllegalArgumentException) {
        reject("bad_manifest", "$col: bad default (${e.message})")
    }

    // ---- Queries ----

    private fun query(decl: ActionDecl, params: JsonObject): ActionResult {
        val (table, t) = table(decl)
        val (where, args) = filters(decl, t, params)
        val cols = listOf("_id") + t.columns.keys + "_source"
        // Ties on the sort column are broken by _id, so the result is stable
        val order = decl.orderBy?.let { orderBy(it, t) + ", _id" } ?: "_id"
        val r = db.query(
            "SELECT ${cols.joinToString(", ", transform = SchemaSql::quote)} FROM ${SchemaSql.quote(table)}$where ORDER BY $order",
            args, maxRows = decl.limit ?: DEFAULT_LIMIT,
        )
        val decls = cols.map { columnDecl(t, it)!! }
        return ActionResult.Rows(cols, r.rows.map { row -> row.mapIndexed { i, v -> Values.fromDb(decls[i], v) } }, r.total)
    }

    /** Aggregate: output column names are the group columns, count, sum_<column>, avg_<column>, min_<column>, max_<column>; money columns are given in yuan. */
    private fun aggregate(decl: ActionDecl, params: JsonObject): ActionResult {
        val (table, t) = table(decl)
        val (where, args) = filters(decl, t, params)
        // Output columns: name, SQL expression, and how to turn the database value into JSON
        val outputs = buildList<Triple<String, String, (Any?) -> JsonElement>> {
            decl.groupBy.forEach { c -> val cd = known(t, c); add(Triple(c, SchemaSql.quote(c)) { v -> Values.fromDb(cd, v) }) }
            if (decl.count) add(Triple("count", "count(*)", ::number))
            decl.sum.forEach { c -> val cd = known(t, c); add(Triple("sum_$c", "sum(${SchemaSql.quote(c)})") { v -> if (cd.type == ColType.money) yuan(v) else number(v) }) }
            decl.avg.forEach { c -> val cd = known(t, c); add(Triple("avg_$c", "avg(${SchemaSql.quote(c)})") { v -> if (cd.type == ColType.money) yuan(v) else number(v) }) }
            decl.min.forEach { c -> val cd = known(t, c); add(Triple("min_$c", "min(${SchemaSql.quote(c)})") { v -> Values.fromDb(cd, v) }) }
            decl.max.forEach { c -> val cd = known(t, c); add(Triple("max_$c", "max(${SchemaSql.quote(c)})") { v -> Values.fromDb(cd, v) }) }
        }
        if (outputs.isEmpty()) reject("bad_manifest", "aggregate has nothing to compute")
        val groups = decl.groupBy.joinToString(", ", transform = SchemaSql::quote)
        // orderBy can only be a column of the table; if it is not a group column, sort by the group columns
        val order = decl.orderBy?.takeIf { it.trim().split(WS)[0] in decl.groupBy }?.let { orderBy(it, t) } ?: groups
        val sql = "SELECT ${outputs.joinToString(", ") { "${it.second} AS ${SchemaSql.quote(it.first)}" }} FROM ${SchemaSql.quote(table)}$where" +
            (if (groups.isNotEmpty()) " GROUP BY $groups" else "") + (if (order.isNotEmpty()) " ORDER BY $order" else "")
        val r = db.query(sql, args, maxRows = decl.limit ?: DEFAULT_LIMIT)
        return ActionResult.Rows(outputs.map { it.first }, r.rows.map { row -> row.mapIndexed { i, v -> outputs[i].third(v) } }, r.total)
    }

    /**
     * Builds the WHERE from the parameters given: parameter names are the keys of filters, values are converted by the type of the matching column; JSON null counts as not given.
     * When a bound on a time column is only a date, the comparison keeps its meaning and covers the whole day: < is before that day, <= up to the end of that day, > after that day, >= from 0:00 that day.
     */
    private fun filters(decl: ActionDecl, t: TableDecl, params: JsonObject): Pair<String, List<Any?>> {
        params.keys.firstOrNull { it !in decl.filters }?.let { reject("bad_params", "unknown parameter \"$it\"") }
        val now = clock()
        val clauses = mutableListOf<String>()
        val args = mutableListOf<Any?>()
        decl.filters.forEach { (param, expr) ->
            val v = params[param]?.takeIf { it !is JsonNull } ?: return@forEach
            val parts = expr.trim().split(WS)
            val op = parts.getOrNull(1)?.takeIf { parts.size == 2 && it in FILTER_OPS } ?: reject("bad_manifest", "filter \"$param\": bad expression \"$expr\"")
            val cd = known(t, parts[0])
            // The bound on a time column is only a date: compare against the whole day. <= extends to the end of that day, otherwise "up to 12-31" misses the 31st; > is after that day, not including it
            val day = Values.dayOnly(v, now, zone)?.takeIf { cd.type == ColType.time && op in RANGE_OPS }
            args += if (op == "like") {
                (v as? JsonPrimitive)?.content ?: reject("bad_params", "$param: expected a string")
            } else if (day != null) {
                val start = day.atStartOfDay(zone).toInstant().toEpochMilli()
                val end = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                when (op) { "<" -> start; "<=" -> end - 1; ">" -> end - 1; else -> start }
            } else {
                Values.toDb(param, cd, v, now, zone).getOrElse { reject("bad_params", it.message ?: "$param: bad value") }
            }
            clauses += "${SchemaSql.quote(parts[0])} ${op.uppercase()} ?"
        }
        return (if (clauses.isEmpty()) "" else " WHERE " + clauses.joinToString(" AND ")) to args
    }

    /** "<column>" or "<column> asc|desc" -> an SQL ORDER BY fragment. */
    private fun orderBy(expr: String, t: TableDecl): String {
        val parts = expr.trim().split(WS)
        val dir = parts.getOrNull(1)?.lowercase()
        if (parts.size > 2 || (dir != null && dir != "asc" && dir != "desc")) reject("bad_manifest", "bad orderBy \"$expr\"")
        known(t, parts[0])
        return SchemaSql.quote(parts[0]) + if (dir == "desc") " DESC" else ""
    }

    // ---- Undo ----

    /** Undoes one entry and returns the _id of the restored row; null when the whole entry is skipped. */
    private fun undoEntry(e: LogEntry, log: Log, skips: Skips, now: Long): Long? {
        val physical = physicalColumns(e.table)
        if (physical.isEmpty()) return null.also { skips.tables += e.table }
        val q = SchemaSql.quote(e.table)
        val rowName = "${e.table}#${e.row}"
        val current = readRow(e.table, e.row)
        when (e.op) {
            "insert" -> {
                if (current == null) return null.also { skips.goneRows += rowName }
                // Changed again after the insert (design doc §7.3): the row is deleted anyway, and the result says the changed fields went with it; internal columns (_updated etc.) do not count
                e.new.orEmpty().forEach { (field, written) ->
                    if (field !in INTERNAL_COLUMNS && field in physical && current[field] != written) skips.removedEdits += skips.field(rowName, field)
                }
                db.exec("DELETE FROM $q WHERE _id = ?", listOf(e.row))
                log.add(null, e.table, e.row, "delete", current, null)
            }
            "delete" -> {
                if (current != null) return null.also { skips.backRows += rowName }
                val old = e.old ?: return null
                val (kept, removed) = old.keys.partition { it in physical }
                removed.forEach { skips.columns += skips.field(rowName, it) }
                db.exec(
                    "INSERT INTO $q (${kept.joinToString(", ", transform = SchemaSql::quote)}) VALUES (${kept.joinToString(", ") { "?" }})",
                    kept.map { toDbValue(old.getValue(it)) },
                )
                log.add(null, e.table, e.row, "insert", null, readRow(e.table, e.row))
            }
            "update" -> {
                if (current == null) return null.also { skips.goneRows += rowName }
                val old = e.old ?: return null
                val restore = mutableMapOf<String, JsonElement>()
                e.new.orEmpty().forEach { (field, written) ->
                    when {
                        field !in physical -> skips.columns += skips.field(rowName, field)
                        current[field] != written -> skips.laterEdits += skips.field(rowName, field)
                        else -> restore[field] = old[field] ?: JsonNull
                    }
                }
                if (restore.isEmpty()) return null
                db.exec(
                    "UPDATE $q SET ${restore.keys.joinToString("") { "${SchemaSql.quote(it)} = ?, " }}_updated = ? WHERE _id = ?",
                    restore.values.map(::toDbValue) + now + e.row,
                )
                log.add(null, e.table, e.row, "update", current.only(restore.keys), readRow(e.table, e.row)!!.only(restore.keys))
            }
            else -> return null
        }
        return e.row
    }

    /** Things skipped during undo, recorded by kind and finally joined into one note. */
    private class Skips(private val multiRow: Boolean) {
        val laterEdits = mutableListOf<String>()

        /** When undoing an insert, the row was changed again afterwards: the row is deleted and these changes go with it. */
        val removedEdits = mutableListOf<String>()
        val columns = mutableListOf<String>()
        val tables = mutableListOf<String>()
        val goneRows = mutableListOf<String>()
        val backRows = mutableListOf<String>()

        /** When a batch touched only one row, write just the field name; with several rows, include which row. */
        fun field(row: String, field: String) = if (multiRow) "$row.$field" else field

        fun note(): String? = listOf(
            "skipped later edits" to laterEdits,
            UNDO_REMOVED_EDITS to removedEdits,
            "skipped removed columns" to columns,
            "skipped removed tables" to tables,
            "skipped rows no longer there" to goneRows,
            "skipped rows already back" to backRows,
        ).filter { it.second.isNotEmpty() }
            .joinToString("; ") { (what, items) -> "$what: ${items.distinct().joinToString(", ")}" }
            .ifEmpty { null }
    }

    private data class LogEntry(val table: String, val row: Long, val op: String, val old: JsonObject?, val new: JsonObject?)

    // ---- Change log ----

    /** The change log of one write batch; when [undoOf] is not null this batch is an undo, and its action name is recorded as [undoOf]. */
    private inner class Log(val batch: Long, val at: Long, private val undoOf: String?, val source: String) {
        private var seq = 0L

        fun add(action: String?, table: String, row: Long, op: String, old: JsonObject?, new: JsonObject?) {
            db.exec(
                "INSERT INTO _mika_log (batch, seq, at, action, source, tbl, row, op, old, new) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                listOf(batch, ++seq, at, action ?: undoOf, source, table, row, op, old?.let(::encode), new?.let(::encode)),
            )
        }
    }

    /**
     * The new batch number is the larger of "the largest in the log" and batch_high in _mika_meta (the largest number issued), plus one, and batch_high is written back in the same transaction.
     * The log gets cleared and the database gets swapped back to a snapshot (design doc §11.4), so looking only at the log would issue an undo number already told to the user again. A new batch cannot have been undone already, so leftover marks are deleted.
     */
    private fun nextBatch(): Long {
        val b = BatchNumbers.high(db) + 1
        BatchNumbers.record(db, b)
        db.exec("DELETE FROM _mika_meta WHERE key = ?", listOf("undone:$b"))
        return b
    }

    /**
     * Keep only the last 30 days, at most 5,000 entries; delete whole batches, so no half batch that cannot be fully undone is left (the current batch is not deleted).
     * Undo marks for batches no longer in the log are deleted along with them.
     */
    private fun prune(now: Long, current: Long) {
        db.exec("DELETE FROM _mika_log WHERE at < ? AND batch < ?", listOf(now - LOG_KEEP_MS, current))
        val cutoff = db.query(
            "SELECT batch FROM _mika_log ORDER BY batch DESC, seq DESC LIMIT 1 OFFSET ?", listOf(LOG_KEEP_ENTRIES),
        ).rows.firstOrNull()?.single()
        if (cutoff != null) db.exec("DELETE FROM _mika_log WHERE batch <= ? AND batch < ?", listOf(cutoff, current))
        db.exec(
            "DELETE FROM _mika_meta WHERE key LIKE 'undone:%' AND CAST(substr(key, 8) AS INTEGER) NOT IN (SELECT DISTINCT batch FROM _mika_log)",
        )
    }

    // ---- Helpers ----

    private fun table(decl: ActionDecl): Pair<String, TableDecl> {
        val name = decl.table ?: reject("bad_manifest", "action has no table")
        return name to (manifest.tables[name] ?: reject("bad_manifest", "no table \"$name\""))
    }

    private fun columnDecl(t: TableDecl, col: String): ColumnDecl? = t.columns[col] ?: INTERNAL_DECLS[col]
    private fun known(t: TableDecl, col: String): ColumnDecl = columnDecl(t, col) ?: reject("bad_manifest", "no column \"$col\"")

    /** Columns actually in the database (including hidden columns left over from migrations); empty if the table is gone. */
    private fun physicalColumns(table: String): Set<String> = db.query("PRAGMA table_info(${SchemaSql.quote(table)})").let { r ->
        val i = r.columns.indexOf("name")
        r.rows.map { it[i] as String }.toSet()
    }

    /** All columns of a row, values put into JSON as stored in the database (fen, milliseconds); null if the row is gone. */
    private fun readRow(table: String, id: Long): JsonObject? {
        val r = db.query("SELECT * FROM ${SchemaSql.quote(table)} WHERE _id = ?", listOf(id))
        val row = r.rows.singleOrNull() ?: return null
        return JsonObject(r.columns.zip(row).associate { (c, v) -> c to toJson(v) })
    }

    private fun JsonObject.only(keys: Set<String>) = JsonObject(filterKeys { it in keys })

    private fun noAction(name: String) = ActionResult.Rejected("no_action", "no action \"$name\"")
    private fun noRow(table: String, id: Long): Nothing = reject("no_row", "no row $id in $table")

    /** A validation failure jumps straight out from deep inside; thrown inside a transaction, it rolls back the whole batch. */
    private class Reject(val result: ActionResult.Rejected) : Exception(result.message, null, false, false)

    private companion object {
        val WRITE_KINDS = setOf(ActionKind.insert, ActionKind.update, ActionKind.delete)
        val INTERNAL_COLUMNS = setOf("_id", "_created", "_updated", "_source")

        /** Internal columns are converted by these types when filtering, sorting and grouping. */
        val INTERNAL_DECLS = mapOf(
            "_id" to ColumnDecl(ColType.ref),
            "_created" to ColumnDecl(ColType.time),
            "_updated" to ColumnDecl(ColType.time),
            "_source" to ColumnDecl(ColType.text),
        )
        val FILTER_OPS = setOf("=", "!=", "<", "<=", ">", ">=", "like")
        private val RANGE_OPS = setOf("<", "<=", ">", ">=")
        val OP_SIGNS = mapOf("insert" to "+", "update" to "~", "delete" to "-")
        val WS = Regex("\\s+")
        const val DEFAULT_LIMIT = 200
        const val LOG_KEEP_MS = 30L * 24 * 3600 * 1000
        const val LOG_KEEP_ENTRIES = 5_000

        fun reject(code: String, message: String): Nothing = throw Reject(ActionResult.Rejected(code, message))

        fun encode(o: JsonObject): String = Json.encodeToString(JsonObject.serializer(), o)
        fun parse(v: Any?): JsonObject? = (v as? String)?.let { Json.parseToJsonElement(it).jsonObject }

        /** Database value -> log JSON; only Long, Double, String or null (user tables have no BLOB columns). */
        fun toJson(v: Any?): JsonElement = when (v) {
            null -> JsonNull
            is Long -> JsonPrimitive(v)
            is Number -> JsonPrimitive(v.toDouble())
            is String -> JsonPrimitive(v)
            else -> JsonPrimitive(v.toString())
        }

        /** Log JSON -> database value: strings as is, integers as Long, other numbers as Double. */
        fun toDbValue(e: JsonElement): Any? = when {
            e is JsonNull -> null
            e is JsonPrimitive && e.isString -> e.content
            e is JsonPrimitive -> e.content.toLongOrNull() ?: e.content.toDouble()
            else -> e.toString()
        }

        fun number(v: Any?): JsonElement = when (v) {
            null -> JsonNull
            is Long -> JsonPrimitive(v)
            is Number -> JsonPrimitive(v.toDouble())
            else -> JsonPrimitive(v.toString())
        }

        /** Fen -> yuan, two decimal places (avg can produce fractional fen). */
        fun yuan(v: Any?): JsonElement = when (v) {
            is Number -> JsonPrimitive(BigDecimal(v.toString()).movePointLeft(2).setScale(2, RoundingMode.HALF_UP).toDouble())
            else -> number(v)
        }
    }
}

/** High-water mark of undo numbers (batch numbers): stored as batch_high in _mika_meta, so numbers already issued are not issued again after swapping back to a snapshot. */
internal object BatchNumbers {
    private const val KEY = "batch_high"
    const val TABLE_DROP_PREFIX = "dropped-table:"

    /** Records the range of batches issued before a table drop. On snapshot restore, this record is restored together with that version's tables and change log. */
    fun recordTableDrop(db: SqlDb, table: String) {
        db.exec(
            "INSERT OR REPLACE INTO _mika_meta (key, value) VALUES (?, ?)",
            listOf(TABLE_DROP_PREFIX + table, high(db).toString()),
        )
    }

    fun lastTableDrop(db: SqlDb, table: String): Long = db.query(
        "SELECT CAST(value AS INTEGER) FROM _mika_meta WHERE key = ?", listOf(TABLE_DROP_PREFIX + table),
    ).rows.firstOrNull()?.single() as Long? ?: 0L

    /** The largest batch number issued: the larger of the largest in the log and batch_high; 0 if neither exists. */
    fun high(db: SqlDb): Long = db.query(
        "SELECT max(coalesce((SELECT max(batch) FROM _mika_log), 0), " +
            "coalesce((SELECT CAST(value AS INTEGER) FROM _mika_meta WHERE key = ?), 0))",
        listOf(KEY),
    ).rows.single().single() as Long

    fun record(db: SqlDb, batch: Long) {
        db.exec("INSERT OR REPLACE INTO _mika_meta (key, value) VALUES (?, ?)", listOf(KEY, batch.toString()))
    }
}

/** Start of this category in an undo note: when undoing an insert, that row was changed later, so the row was deleted and the changes went with it (not "only partly undone"). */
const val UNDO_REMOVED_EDITS = "removed later edits"
