// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.miniapp

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Read-only SQL check: after stripping comments and literals, only a single SELECT / WITH is accepted; results render as a compact table. */
class ReadOnlySqlTest {
    @Test fun plainSelectPasses() {
        assertNull(ReadOnlySql.check("SELECT * FROM expense"))
        assertNull(ReadOnlySql.check("  select date, sum(amount) from expense group by date;  "))
        assertNull(ReadOnlySql.check("SELECT 1; -- 结尾的注释"))
        // Keyword fragments inside column names aren't whole words
        assertNull(ReadOnlySql.check("SELECT is_deleted, updated_at, created_by FROM t"))
    }

    @Test fun withSelectPasses() {
        assertNull(ReadOnlySql.check("WITH m AS (SELECT date, amount FROM expense) SELECT max(amount) FROM m"))
        assertNull(ReadOnlySql.check("with recursive n(x) as (select 1 union all select x + 1 from n where x < 5) select x from n"))
    }

    @Test fun hiddenStatementsAreRejected() {
        assertNull(ReadOnlySql.check("SELECT 'a;b'"))
        assertEquals("multiple_statements", ReadOnlySql.check("SELECT 'x'; DROP TABLE t"))
        assertNull(ReadOnlySql.check("SELECT 1 /* ; DELETE */"))
        assertEquals("forbidden_keyword", ReadOnlySql.check("WITH x AS (DELETE FROM t RETURNING *) SELECT * FROM x"))
        // A '' escape doesn't end the literal early
        assertNull(ReadOnlySql.check("SELECT 'it''s; DROP TABLE t'"))
        assertEquals("multiple_statements", ReadOnlySql.check("SELECT 'it''s'; DELETE FROM t"))
        // Semicolons and keywords inside double-quoted identifiers don't count
        assertNull(ReadOnlySql.check("SELECT \"a;b\", \"delete\" FROM t"))
        // A single quote inside double quotes and a double quote inside single quotes don't interrupt each other
        assertNull(ReadOnlySql.check("SELECT \"it's\", 'say \"hi\"' FROM t"))
        // A line comment can't hide a statement after a newline
        assertEquals("multiple_statements", ReadOnlySql.check("SELECT 1 -- ok\n; DROP TABLE t"))
        assertNull(ReadOnlySql.check("SELECT 1 -- ; DROP TABLE t"))
        // Unclosed literals, identifiers and block comments are never let through
        assertEquals("not_select", ReadOnlySql.check("SELECT 'abc"))
        assertEquals("not_select", ReadOnlySql.check("SELECT 'it''s"))
        assertEquals("not_select", ReadOnlySql.check("SELECT \"abc FROM t"))
        assertEquals("not_select", ReadOnlySql.check("SELECT 1 /* ; DELETE FROM t"))
    }

    @Test fun nonSelectIsRejected() {
        assertEquals("not_select", ReadOnlySql.check(""))
        assertEquals("not_select", ReadOnlySql.check("  ;  "))
        assertEquals("not_select", ReadOnlySql.check("-- 只有注释"))
        assertEquals("not_select", ReadOnlySql.check("DELETE FROM t"))
        assertEquals("not_select", ReadOnlySql.check("PRAGMA table_info(t)"))
        assertEquals("not_select", ReadOnlySql.check("/* x */ VALUES (1)"))
        assertEquals("not_select", ReadOnlySql.check("SELECTX 1"))
        assertEquals("forbidden_keyword", ReadOnlySql.check("SELECT * FROM t WHERE 1 = (PRAGMA user_version)"))
        assertEquals("forbidden_keyword", ReadOnlySql.check("select 1 from t where exists (attach database 'x' as y)"))
        assertEquals("forbidden_keyword", ReadOnlySql.check("SELECT 1\nUNION ALL\nInsert INTO t VALUES (1)"))
    }

    @Test fun internalTableIsRejected() {
        assertEquals("internal_table", ReadOnlySql.check("SELECT * FROM _mika_log"))
        assertEquals("internal_table", ReadOnlySql.check("SELECT * FROM _MIKA_META"))
        assertEquals("internal_table", ReadOnlySql.check("SELECT * FROM \"_mika_log\""))
        // SQLite also accepts a single-quoted literal as a table name, and table-valued functions can read the schema: rejected when it appears in single quotes too
        assertEquals("internal_table", ReadOnlySql.check("SELECT * FROM '_mika_log'"))
        assertEquals("internal_table", ReadOnlySql.check("SELECT * FROM main.'_Mika_Log'"))
        assertEquals("internal_table", ReadOnlySql.check("SELECT name FROM pragma_table_info('_mika_log')"))
        // Merely mentioned in a comment doesn't count as querying the table
        assertNull(ReadOnlySql.check("SELECT amount /* _mika_meta */ FROM expense -- _mika_log"))
    }

    private fun rows(columns: List<String>, data: List<List<JsonElement>>, total: Int = data.size) =
        ActionResult.Rows(columns, data, total)

    @Test fun renderShowsHeaderAndValues() {
        val obj = buildJsonObject { put("a", 1) }
        val r = ReadOnlySql.render(
            rows(
                listOf("name", "amount", "note", "tags"),
                listOf(
                    listOf(JsonPrimitive("午饭"), JsonPrimitive(23.5), JsonNull, JsonArray(listOf(JsonPrimitive("x")))),
                    listOf(JsonPrimitive("书"), JsonPrimitive(true), JsonPrimitive("第一行\n第二行"), obj),
                ),
            ),
        )
        assertEquals(
            "name | amount | note | tags\n" +
                "午饭 | 23.5 |  | [\"x\"]\n" +
                "书 | true | 第一行\\n第二行 | {\"a\":1}",
            r.text,
        )
        assertEquals(2, r.shown)
        assertEquals(2, r.total)
        assertFalse(r.truncated)
    }

    @Test fun renderClipsLongValues() {
        val r = ReadOnlySql.render(rows(listOf("v"), listOf(listOf(JsonPrimitive("a".repeat(300))))))
        assertEquals("v\n" + "a".repeat(200) + "…", r.text)
    }

    @Test fun renderTruncatesByRowsAndTotal() {
        val data = (1..80).map { listOf(JsonPrimitive(it)) }
        val r = ReadOnlySql.render(rows(listOf("n"), data, total = 120))
        assertEquals(50, r.shown)
        assertEquals(120, r.total)
        assertTrue(r.truncated)
        assertEquals(51, r.text.lines().size)
        // When the backend fetched only some rows but the total is larger, it also counts as truncated
        val partial = ReadOnlySql.render(rows(listOf("n"), data.take(3), total = 10))
        assertEquals(3, partial.shown)
        assertTrue(partial.truncated)
    }

    @Test fun renderTruncatesByTokens() {
        val data = (1..200).map { i -> listOf(JsonPrimitive(i), JsonPrimitive("很长的备注文字".repeat(25))) }
        val r = ReadOnlySql.render(rows(listOf("n", "note"), data))
        assertTrue(r.truncated)
        assertTrue(r.shown < 50)
        assertTrue(r.shown > 0)
        assertEquals(200, r.total)
        assertEquals(r.shown + 1, r.text.lines().size)
        assertTrue(com.wangzan101.mika.core.model.TokenEstimate.of(r.text) <= 2_000)
    }
}
