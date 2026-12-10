// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.miniapp

import java.io.Closeable
import java.io.File

/**
 * The SQLite database of one mini app. The core only knows this interface: in the app it's implemented with Android's system SQLite,
 * in JVM tests by JdbcSqlDb from testFixtures. Both open with WAL on and foreign keys off.
 */
interface SqlDb : Closeable {
    /** Runs one statement that returns no rows (create table, write, PRAGMA setting) and returns the number of rows changed; statements that change no rows return 0. */
    fun exec(sql: String, args: List<Any?> = emptyList()): Int

    /**
     * Fetches rows. Keeps at most [maxRows] rows; [SqlRows.total] is still the total row count without truncation.
     * With [timeoutMs] given, interrupts when the time is up and throws [SqlTimeout].
     */
    fun query(sql: String, args: List<Any?> = emptyList(), maxRows: Int = Int.MAX_VALUE, timeoutMs: Long? = null): SqlRows

    /** Runs [block] in a transaction; if it throws, everything is rolled back. Can be nested: an inner one just joins the outer one. */
    fun <T> tx(block: () -> T): T

    /** Copies the whole database into a standalone database file (for snapshots and export); [target] must not already exist with content, and it can't be called inside [tx]. */
    fun vacuumInto(target: File)

    /** Writes the contents of the WAL back into the main database file. */
    fun checkpoint()
}

/** Query result. Values are only Long, Double, String, ByteArray or null; [total] is the row count without truncation. */
data class SqlRows(val columns: List<String>, val rows: List<List<Any?>>, val total: Int)

/** The query was interrupted for going over its time limit. */
class SqlTimeout : Exception()

/** Opens a database by file; a [readOnly] connection can't write (guaranteed by the connection itself). */
fun interface SqlOpener {
    fun open(file: File, readOnly: Boolean): SqlDb
}
