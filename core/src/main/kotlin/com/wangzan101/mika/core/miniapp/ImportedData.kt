// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.miniapp

import java.io.File

/** Why an imported data.db cannot be used: the UI gives a localized wording from it; English details only go to the log. */
enum class DataProblem {
    /** Not an SQLite database that can be opened. */
    Unreadable,

    /** The database is damaged (quick_check fails). */
    Damaged,

    /** A table in the manifest is not in the database. */
    MissingTable,

    /** The one with that name is a view or virtual table. */
    NotPlainTable,

    /** Missing columns or wrong column types. */
    ColumnMismatch,

    /** Some row's `_id` is not an integer in 1..[ImportedData.MAX_ID] (other columns not matching only nulls the value or skips that row, see [DataCheck.Usable]). */
    WrongValue,

    /** _id has duplicates. */
    RepeatedId,

    /** Checked as usable, but copying failed (only happens during install). */
    CopyFailed,
}

/** Whether the data.db in an import package can be used. */
sealed interface DataCheck {
    /**
     * Usable; [rows] is the number of rows to copy into each table in the manifest. [nulled] is the number of values that do not fit their column (nulled, not copied),
     * [skipped] is the number of rows whose required column value does not fit, so the whole row is not copied; Mika changing the structure itself (removing an enum option, changing text to date, etc.) leaves such old values behind.
     */
    data class Usable(val rows: Map<String, Int>, val nulled: Int = 0, val skipped: Int = 0) : DataCheck {
        val total: Int get() = rows.values.sum()
    }

    /** Not usable; [problem] is for the UI, [detail] is an English detail that only goes to the log. */
    data class Unusable(val problem: DataProblem, val detail: String) : DataCheck
}

/** Thrown when [ImportedData.copy] refuses, with the reason. */
class ImportedDataException(val problem: DataProblem, detail: String) : IllegalArgumentException(detail)

/**
 * The data.db carried in an import package (design doc §12.2 step 3). This is a file someone else gave us; although export already changed the source to import and deleted the change log,
 * the import side trusts none of it: first [check] whether it is an intact SQLite database and whether every table and every column in the manifest is there, then run every value through the same conversion
 * used for writes ([Values.fromStored]). If an `_id` is not an integer in 1..[MAX_ID] or is duplicated, the whole file is not used (ref columns and later IDs depend on it);
 * other values that do not fit (enum not among the options, bool not 0/1, broken date or JSON, file path out of bounds, wrong storage type) are nulled,
 * and a row whose required column value does not fit is skipped; both are counted for people to see. Mika changing the structure itself leaves such old values in the database, and that must not throw away the whole data.
 * Out-of-bounds file paths are nulled too: the value does not go into the new database, so nothing will ever resolve it, which is as safe as rejecting the whole file.
 * When usable, [copy] copies only the converted rows, per the manifest, into a newly created database, with the source always written as import. The source database's table structure, triggers, views,
 * extra tables and columns and internal tables are not brought over; the new database's structure is always built from the manifest alone.
 */
object ImportedData {
    /** Time limit for each check query: a 5 MB database needs nowhere near this long; going over most likely means a tampered database. */
    private const val TIMEOUT_MS = 2_000L

    /**
     * Upper bound of `_id`: the page gets JS numbers, which are inexact above 2^53 - 1; it is also far from the Long limit,
     * so after copying in, AUTOINCREMENT can keep counting up (hitting the limit gives SQLITE_FULL, after which no row can be recorded at all).
     */
    const val MAX_ID = (1L shl 53) - 1

    /** The internal columns every user table has and their storage types (see [SchemaSql]). */
    private val INTERNAL = linkedMapOf("_id" to "INTEGER", "_created" to "INTEGER", "_updated" to "INTEGER", "_source" to "TEXT")

    /** The result of the check, with the converted rows when usable (with the columns of [select]). */
    private class Read(val check: DataCheck, val rows: Map<String, SqlRows> = emptyMap())

    /**
     * Checks whether [file] can be imported per manifest [m]. [file] must be a temporary copy that may be freely modified: it is opened read-write (a WAL database cannot be opened read-only).
     * Cannot open, damaged, missing tables or columns, or a bad `_id` are all [DataCheck.Unusable]; other values that do not fit only count toward the nulled and skipped numbers of [DataCheck.Usable].
     */
    fun check(file: File, m: MiniAppManifest, opener: SqlOpener): DataCheck = read(file, m, opener).check

    /**
     * Copies the rows of every table of manifest [m] from [source] (checked with [check] first, and checked again here) into [target]: [target] is a database just built from the same manifest,
     * with all tables empty. `_id` (ref columns depend on it) and the created and updated times are kept, the source is always import; only columns declared in the manifest are copied, with converted values (those that do not fit are nulled, rows whose required column does not fit are not copied).
     * The copy happens in one transaction; an error on any row rolls back everything. Returns the number of rows copied; throws [ImportedDataException] when unusable.
     */
    fun copy(source: File, target: SqlDb, m: MiniAppManifest, opener: SqlOpener): Int {
        val read = read(source, m, opener)
        (read.check as? DataCheck.Unusable)?.let { throw ImportedDataException(it.problem, it.detail) }
        return target.tx {
            read.rows.entries.sumOf { (t, r) ->
                val left = target.query("SELECT count(*) FROM ${SchemaSql.quote(t)}").rows.single().single() as Long
                if (left != 0L) throw ImportedDataException(DataProblem.CopyFailed, "table $t of the new mini app is not empty")
                val cols = r.columns + "_source"
                val insert = "INSERT INTO ${SchemaSql.quote(t)} (${cols.joinToString(", ") { SchemaSql.quote(it) }}) " +
                    "VALUES (${r.columns.joinToString(", ") { "?" }}, 'import')"
                r.rows.forEach { target.exec(insert, it) }
                r.rows.size
            }
        }
    }

    private fun read(file: File, m: MiniAppManifest, opener: SqlOpener): Read = try {
        opener.open(file, false).use { inspect(it, m) }
    } catch (e: ImportedDataException) {
        Read(DataCheck.Unusable(e.problem, e.message.orEmpty()))
    } catch (e: Exception) {
        Read(DataCheck.Unusable(DataProblem.Unreadable, "not a readable SQLite database: ${e.message ?: e.javaClass.simpleName}"))
    }

    /** Columns of this table to copy per the manifest: the internal columns except source, plus the declared columns. */
    private fun select(table: String, decl: TableDecl): String {
        val cols = INTERNAL.keys.filter { it != "_source" } + decl.columns.keys
        return "SELECT ${cols.joinToString(", ") { SchemaSql.quote(it) }} FROM ${SchemaSql.quote(table)} ORDER BY _id"
    }

    private fun inspect(db: SqlDb, m: MiniAppManifest): Read {
        fun bad(p: DataProblem, detail: String) = Read(DataCheck.Unusable(p, detail))
        val ok = db.query("PRAGMA quick_check", timeoutMs = TIMEOUT_MS).rows.firstOrNull()?.firstOrNull()
        if (ok != "ok") return bad(DataProblem.Damaged, "the database is damaged")
        val master = db.query("SELECT name, type, sql FROM sqlite_master", timeoutMs = TIMEOUT_MS).rows
            .associate { (it[0] as? String) to (it[1] as? String to it[2] as? String) }
        val counts = LinkedHashMap<String, Int>()
        val rows = LinkedHashMap<String, SqlRows>()
        val tally = Tally()
        for ((table, decl) in m.tables) {
            val (type, sql) = master[table] ?: return bad(DataProblem.MissingTable, "table $table is missing")
            // Reading views and virtual tables runs things someone else wrote (recursive queries, extension modules); only plain tables are accepted
            if (type != "table" || sql.orEmpty().trimStart().startsWith("CREATE VIRTUAL", ignoreCase = true)) {
                return bad(DataProblem.NotPlainTable, "$table is not a plain table")
            }
            val q = SchemaSql.quote(table)
            val physical = db.query("PRAGMA table_info($q)", timeoutMs = TIMEOUT_MS).let { r ->
                val name = r.columns.indexOf("name")
                val ty = r.columns.indexOf("type")
                r.rows.associate { it[name] as String to (it[ty] as? String).orEmpty() }
            }
            val wanted = INTERNAL + decl.columns.mapValues { SchemaSql.sqlType(it.value.type) }
            wanted.forEach { (col, ty) ->
                if (!physical[col].equals(ty, ignoreCase = true)) return bad(DataProblem.ColumnMismatch, "$table.$col is missing or is not $ty")
            }
            val n = db.query("SELECT count(*), count(DISTINCT _id) FROM $q", timeoutMs = TIMEOUT_MS).rows.single()
            if (n[0] != n[1]) return bad(DataProblem.RepeatedId, "$table has repeated _id values")
            val r = db.query(select(table, decl), timeoutMs = TIMEOUT_MS)
            val kept = r.rows.mapNotNull { clean(table, decl, r.columns, it, tally) }
            rows[table] = r.copy(rows = kept)
            counts[table] = kept.size
        }
        return Read(DataCheck.Usable(counts, tally.nulled, tally.skipped), rows)
    }

    /** Count of nulled values and skipped rows. */
    private class Tally {
        var nulled = 0
        var skipped = 0
    }

    /**
     * Runs every value of a row again through the same conversion used for writes ([Values.fromStored]) and returns the values to write into the new database, or null when the whole row is skipped.
     * If `_id` is not an integer in 1..[MAX_ID], the whole file is not used (throws); internal timestamps that are not integers are nulled; declared columns that do not fit are nulled,
     * and if a required column does not fit the row is skipped (other columns of this row already nulled are then not counted).
     */
    private fun clean(table: String, decl: TableDecl, columns: List<String>, row: List<Any?>, tally: Tally): List<Any?>? {
        var nulled = 0
        var skip = false
        val out = columns.mapIndexed { i, col ->
            val v = row[i]
            when (col) {
                "_id" -> (v as? Long)?.takeIf { it in 1..MAX_ID }
                    ?: throw ImportedDataException(DataProblem.WrongValue, "$table._id $v is not an integer in 1..$MAX_ID")
                "_created", "_updated" -> if (v == null || v is Long) v else null.also { nulled++ }
                else -> {
                    val d = decl.columns.getValue(col)
                    Values.fromStored(col, d, v).getOrElse {
                        if (d.required) skip = true else nulled++
                        null
                    }
                }
            }
        }
        if (skip) {
            tally.skipped++
            return null
        }
        tally.nulled += nulled
        return out
    }
}
