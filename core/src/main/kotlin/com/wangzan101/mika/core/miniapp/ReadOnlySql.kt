// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.miniapp

import com.wangzan101.mika.core.model.TokenEstimate
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/** Query result rendered for the model: the first line of [text] is the column names, then one row per line; [shown] rows made it into [text], out of [total]. */
data class RenderedRows(val text: String, val shown: Int, val total: Int, val truncated: Boolean)

/**
 * Pre-check and result rendering for read-only SQL.
 * The check is only the first barrier: the read-only connection is what really prevents writes; this is here to give an understandable rejection reason as early as possible.
 */
object ReadOnlySql {
    private val FORBIDDEN = Regex(
        "(?<![A-Za-z0-9_$])(ATTACH|DETACH|PRAGMA|INSERT|UPDATE|DELETE|REPLACE|CREATE|DROP|ALTER|VACUUM|REINDEX)(?![A-Za-z0-9_$])",
        RegexOption.IGNORE_CASE,
    )
    private val FIRST_WORD = Regex("^[A-Za-z0-9_$]+")
    private const val INTERNAL = "_mika_"
    private const val MAX_VALUE_CHARS = 200

    /** null means it may run; otherwise an error code multiple_statements / not_select / forbidden_keyword / internal_table. */
    fun check(sql: String): String? {
        // An unclosed literal, identifier or block comment: the statement itself is incomplete, so it isn't let through
        val scanned = strip(sql) ?: return "not_select"
        val code = scanned.code.trim().removeSuffix(";").trimEnd()
        if (';' in code) return "multiple_statements"
        val first = FIRST_WORD.find(code)?.value?.uppercase()
        if (first != "SELECT" && first != "WITH") return "not_select"
        if (FORBIDDEN.containsMatchIn(code)) return "forbidden_keyword"
        // Contents in quotes count too: SQLite accepts '_mika_log' and "_mika_log" as table names, and pragma_table_info('_mika_log') can also read the structure;
        // a literal containing _mika_ (such as LIKE '%_mika_%') gets rejected along with it, which is acceptable; comments don't count
        if ((listOf(code) + scanned.quoted).any { INTERNAL in it.lowercase() }) return "internal_table"
        return null
    }

    /** [code] is the statement with comments, single-quoted literals and double-quoted identifiers removed (all replaced by spaces); [quoted] is the contents of the single and double quotes. */
    private class Scanned(val code: String, val quoted: List<String>)

    /** Removes `--` line comments, block comments, single-quoted literals and double-quoted identifiers following SQLite's lexer (two quotes in a row are an escape); returns null if any is unclosed. */
    private fun strip(sql: String): Scanned? {
        val code = StringBuilder(sql.length)
        val quoted = mutableListOf<String>()
        var i = 0
        while (i < sql.length) {
            val c = sql[i]
            when {
                c == '-' && sql.startsWith("--", i) -> {
                    val end = sql.indexOf('\n', i)
                    // A line comment runs to the end of the line; the newline itself is kept
                    i = if (end < 0) sql.length else end
                    code.append(' ')
                }
                c == '/' && sql.startsWith("/*", i) -> {
                    val end = sql.indexOf("*/", i + 2)
                    if (end < 0) return null
                    i = end + 2
                    code.append(' ')
                }
                c == '\'' || c == '"' -> {
                    val body = StringBuilder()
                    var j = i + 1
                    while (true) {
                        if (j >= sql.length) return null
                        if (sql[j] == c) {
                            if (j + 1 < sql.length && sql[j + 1] == c) {
                                body.append(c)
                                j += 2
                                continue
                            }
                            break
                        }
                        body.append(sql[j])
                        j++
                    }
                    quoted += body.toString()
                    i = j + 1
                    code.append(' ')
                }
                else -> {
                    code.append(c)
                    i++
                }
            }
        }
        return Scanned(code.toString(), quoted)
    }

    /**
     * Renders a compact table: the first line is the column names joined with ` | `, then one row per line; at most [maxRows] rows, the whole thing roughly within [maxTokens] tokens.
     * A single value over 200 characters is truncated with `…`; newlines in values are written as `\n` so it stays one row per line.
     */
    fun render(rows: ActionResult.Rows, maxRows: Int = 50, maxTokens: Int = 2_000): RenderedRows {
        val header = rows.columns.joinToString(" | ")
        val text = StringBuilder(header)
        var tokens = TokenEstimate.of(header)
        var shown = 0
        for (row in rows.rows.take(maxRows)) {
            val line = "\n" + row.joinToString(" | ") { cell(it) }
            // Summing estimates line by line only comes out slightly higher than estimating the whole text, so it never goes over budget
            val cost = TokenEstimate.of(line)
            if (tokens + cost > maxTokens) break
            text.append(line)
            tokens += cost
            shown++
        }
        val total = maxOf(rows.total, rows.rows.size)
        return RenderedRows(text.toString(), shown, total, truncated = shown < total)
    }

    /** JSON null shows as empty; strings, numbers and booleans show their content; objects and arrays show compact JSON. */
    private fun cell(v: JsonElement): String {
        val raw = when (v) {
            is JsonNull -> ""
            is JsonPrimitive -> v.content
            else -> v.toString()
        }
        val flat = raw.replace("\r\n", "\\n").replace("\n", "\\n").replace("\r", "\\n")
        if (flat.length <= MAX_VALUE_CHARS) return flat
        var cut = MAX_VALUE_CHARS
        // Don't split a surrogate pair in two
        if (flat[cut - 1].isHighSurrogate()) cut--
        return flat.substring(0, cut) + "…"
    }
}
