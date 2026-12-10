// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.miniapp

import java.time.ZoneId

/** A move in the manifest patch: column [from] of table [table] is renamed to [to]. The migration renames columns by this, not by guessing. */
data class Rename(val table: String, val from: String, val to: String)

/** One step of a migration. */
sealed interface SchemaStep {
    data class AddTable(val name: String, val decl: TableDecl) : SchemaStep

    /** ALTER TABLE … ADD COLUMN; existing rows are filled with the constant default. */
    data class AddColumn(val table: String, val column: String, val decl: ColumnDecl) : SchemaStep

    /** Create new table -> copy data -> drop old table -> rename. [renames] is old column name -> new column name, [dropped] are old columns no longer kept. */
    data class Rebuild(val table: String, val decl: TableDecl, val renames: Map<String, String>, val dropped: List<String>) : SchemaStep

    data class DropTable(val name: String) : SchemaStep
}

/**
 * A change that would lose data and has to be asked about first. [what] looks like `entries.note`, `entries`, `entries.amount type money→text`,
 * `entries.category values -零食`; [rowsWithValue] is the number of rows affected.
 */
data class Destructive(val what: String, val rowsWithValue: Int)

data class SchemaPlan(val steps: List<SchemaStep>, val destructive: List<Destructive>)

/**
 * Table structure differences between the old and new manifest (design doc §11.3). Adding tables and columns migrates automatically; dropping columns or tables, changing types and removing enum values are recorded as [Destructive];
 * required to optional, adding enum values and changing defaults need no change in the database. The system SQLite has no DROP COLUMN or RENAME COLUMN, so renaming, dropping columns and changing types always rebuild the table.
 */
object SchemaDiff {
    private val INTERNAL_COLUMNS = listOf("_id", "_created", "_updated", "_source")

    /**
     * Works out the steps from [old] to [new] and the data that would be lost (row counts are queried live from [db]). Throws IllegalArgumentException when [renames] points at a table or column that doesn't exist.
     * When the database still holds tables or columns not in the manifest (which happens after rolling back to a subset structure), adding back a table or column with the same name becomes a rebuild, and the old data comes back with it.
     */
    fun plan(old: MiniAppManifest, new: MiniAppManifest, renames: List<Rename>, db: SqlDb): SchemaPlan {
        val byTable = renames.filter { it.from != it.to }.groupBy { it.table }
        byTable.forEach { (table, list) -> checkRenames(old, new, table, list) }
        val steps = mutableListOf<SchemaStep>()
        val destructive = mutableListOf<Destructive>()
        new.tables.forEach { (name, decl) ->
            val physical = columnTypes(db, name)
            val oldDecl = old.tables[name]
            if (oldDecl == null) {
                steps += if (physical.isEmpty()) SchemaStep.AddTable(name, decl) else SchemaStep.Rebuild(name, decl, emptyMap(), emptyList())
                return@forEach
            }
            val tableRenames = byTable[name].orEmpty().associate { it.from to it.to }
            val renamedFrom = tableRenames.entries.associate { (from, to) -> to to from }
            val sources = mutableSetOf<String>()
            val added = mutableListOf<String>()
            var typeChanged = false
            decl.columns.forEach { (col, d) ->
                val source = renamedFrom[col] ?: col.takeIf { it in oldDecl.columns && it !in tableRenames }
                if (source == null) {
                    added += col
                    return@forEach
                }
                sources += source
                val was = oldDecl.columns.getValue(source)
                when {
                    was.type != d.type -> {
                        typeChanged = true
                        destructive += Destructive("$name.$col type ${was.type}→${d.type}", countNotNull(db, name, source))
                    }
                    d.type == ColType.enum -> {
                        val removed = was.values.filter { it !in d.values }
                        if (removed.isNotEmpty()) {
                            destructive += Destructive("$name.$col values " + removed.joinToString(" ") { "-$it" }, countIn(db, name, source, removed))
                        }
                    }
                }
            }
            // An old column counts as dropped if no column of the new table takes it over: including when another column is renamed onto its name and overwrites its original values.
            // A hidden column left in the database after a rollback whose name is taken by a rename is lost the same way
            val dropped = oldDecl.columns.keys.filter { it !in sources } +
                physical.keys.filter { it !in oldDecl.columns && it in renamedFrom }
            dropped.forEach { destructive += Destructive("$name.$it", countNotNull(db, name, it)) }
            val leftover = added.any { it in physical }
            if (tableRenames.isNotEmpty() || dropped.isNotEmpty() || typeChanged || leftover) {
                steps += SchemaStep.Rebuild(name, decl, tableRenames, dropped)
            } else {
                added.forEach { steps += SchemaStep.AddColumn(name, it, decl.columns.getValue(it)) }
            }
        }
        old.tables.keys.filter { it !in new.tables }.forEach { name ->
            steps += SchemaStep.DropTable(name)
            destructive += Destructive(name, count(db, "SELECT count(*) FROM ${SchemaSql.quote(name)}"))
        }
        return SchemaPlan(steps, destructive)
    }

    /**
     * Runs all steps of [plan] in one transaction and adds 1 to schema_version in _mika_meta; if any step throws, everything is rolled back,
     * leaving no half-done `<table>__new`. [db] must already have been through [SchemaSql.init]. Local times in defaults are interpreted in [zone].
     */
    fun apply(db: SqlDb, plan: SchemaPlan, zone: ZoneId = ZoneId.systemDefault()) {
        if (plan.steps.isEmpty()) return
        db.tx {
            plan.steps.forEach { step ->
                when (step) {
                    is SchemaStep.AddTable -> db.exec(SchemaSql.createTable(step.name, step.decl))
                    is SchemaStep.AddColumn -> {
                        val t = SchemaSql.quote(step.table)
                        val c = SchemaSql.quote(step.column)
                        db.exec("ALTER TABLE $t ADD COLUMN $c ${SchemaSql.sqlType(step.decl.type)}")
                        backfill(step.decl, zone)?.let { db.exec("UPDATE $t SET $c = ?", listOf(it)) }
                    }
                    is SchemaStep.Rebuild -> rebuild(db, step, zone)
                    is SchemaStep.DropTable -> {
                        BatchNumbers.recordTableDrop(db, step.name)
                        db.exec("DROP TABLE ${SchemaSql.quote(step.name)}")
                    }
                }
            }
            db.exec("UPDATE _mika_meta SET value = CAST(CAST(value AS INTEGER) + 1 AS TEXT) WHERE key = 'schema_version'")
        }
    }

    /**
     * Create `<table>__new` -> copy over with the new types (internal columns as is) -> drop the old table -> rename; the AUTOINCREMENT sequence is carried over too, so deleted _id values are never reused.
     * Columns that are in the database but not in the new manifest and not used up by a drop or rename (left after rolling back to a subset structure, design doc §11.4) are carried along after the declared columns with their original storage type.
     */
    private fun rebuild(db: SqlDb, step: SchemaStep.Rebuild, zone: ZoneId) {
        val table = step.table
        val tmp = "${table}__new"
        val physical = columnTypes(db, table)
        val renamedFrom = step.renames.entries.associate { (from, to) -> to to from }
        val exprs = INTERNAL_COLUMNS.map(SchemaSql::quote).toMutableList()
        val args = mutableListOf<Any?>()
        val sources = mutableSetOf<String>()
        step.decl.columns.forEach { (col, d) ->
            val source = renamedFrom[col] ?: col.takeIf { it in physical && it !in step.renames }
            source?.let(sources::add)
            val type = SchemaSql.sqlType(d.type)
            exprs += when {
                source == null -> "?".also { args += backfill(d, zone) }
                // If the storage type hasn't changed, copy as is, so CAST doesn't cut off old data (such as decimals in an integer column)
                physical[source].equals(type, ignoreCase = true) -> SchemaSql.quote(source)
                else -> "CAST(${SchemaSql.quote(source)} AS $type)"
            }
        }
        val kept = physical.keys.filter {
            it !in INTERNAL_COLUMNS && it !in sources && it !in step.dropped && it !in step.decl.columns
        }
        exprs += kept.map(SchemaSql::quote)
        val targets = INTERNAL_COLUMNS + step.decl.columns.keys + kept
        db.exec(SchemaSql.createTable(tmp, step.decl))
        kept.forEach { db.exec("ALTER TABLE ${SchemaSql.quote(tmp)} ADD COLUMN ${SchemaSql.quote(it)} ${physical.getValue(it)}") }
        db.exec(
            "INSERT INTO ${SchemaSql.quote(tmp)} (${targets.joinToString(", ", transform = SchemaSql::quote)}) " +
                "SELECT ${exprs.joinToString(", ")} FROM ${SchemaSql.quote(table)}",
            args,
        )
        val seq = db.query("SELECT seq FROM sqlite_sequence WHERE name = ?", listOf(table)).rows.firstOrNull()?.single()
        db.exec("DROP TABLE ${SchemaSql.quote(table)}")
        db.exec("ALTER TABLE ${SchemaSql.quote(tmp)} RENAME TO ${SchemaSql.quote(table)}")
        if (seq != null) {
            db.exec("DELETE FROM sqlite_sequence WHERE name = ?", listOf(table))
            db.exec("INSERT INTO sqlite_sequence (name, seq) VALUES (?, ?)", listOf(table, seq))
        }
    }

    /**
     * The value a newly added column gets for existing rows: a constant default is converted by [Values.defaultOf] (throws if invalid, and the migration rolls back as a whole);
     * a default that varies with the write time (time's "now" and "today", date's "today", see [Values.defaultDependsOnNow]) means the moment (or day) of writing,
     * which old rows don't know, so it is left empty rather than made up.
     */
    private fun backfill(d: ColumnDecl, zone: ZoneId): Any? {
        if (d.default == null || Values.defaultDependsOnNow(d, zone)) return null
        // A default that gets here has nothing to do with "now", so nowMs is not used
        return Values.defaultOf(d, nowMs = 0L, zone = zone)
    }

    private fun checkRenames(old: MiniAppManifest, new: MiniAppManifest, table: String, list: List<Rename>) {
        val before = requireNotNull(old.tables[table]) { "rename: no table \"$table\" in the old manifest" }
        val after = requireNotNull(new.tables[table]) { "rename: no table \"$table\" in the new manifest" }
        list.forEach { r ->
            require(r.from in before.columns) { "rename $table.${r.from}: no such column in the old manifest" }
            require(r.to in after.columns) { "rename $table.${r.to}: no such column in the new manifest" }
        }
        require(list.map { it.from }.toSet().size == list.size) { "rename $table: a column is renamed twice" }
        require(list.map { it.to }.toSet().size == list.size) { "rename $table: two columns renamed to the same name" }
    }

    /** Existing column names of this table in the database -> declared SQL type; empty when the table doesn't exist. */
    private fun columnTypes(db: SqlDb, table: String): Map<String, String> =
        db.query("PRAGMA table_info(${SchemaSql.quote(table)})").let { r ->
            val name = r.columns.indexOf("name")
            val type = r.columns.indexOf("type")
            r.rows.associate { it[name] as String to it[type] as String }
        }

    private fun countNotNull(db: SqlDb, table: String, col: String) =
        count(db, "SELECT count(*) FROM ${SchemaSql.quote(table)} WHERE ${SchemaSql.quote(col)} IS NOT NULL")

    private fun countIn(db: SqlDb, table: String, col: String, values: List<String>) = count(
        db,
        "SELECT count(*) FROM ${SchemaSql.quote(table)} WHERE ${SchemaSql.quote(col)} IN (${values.joinToString(", ") { "?" }})",
        values,
    )

    private fun count(db: SqlDb, sql: String, args: List<Any?> = emptyList()): Int =
        (db.query(sql, args).rows.single().single() as Long).toInt()
}
