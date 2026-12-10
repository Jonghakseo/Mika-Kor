// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.miniapp

/**
 * SQL for creating tables. Table and column names are already restricted by [ManifestCheck] to lowercase letters, digits and underscores,
 * but keywords such as order and group are also valid, so they are always double-quoted.
 */
object SchemaSql {
    /** Internal columns at the front of every user table (design doc §6.3). */
    private const val INTERNAL_COLUMNS =
        "_id INTEGER PRIMARY KEY AUTOINCREMENT, _created INTEGER, _updated INTEGER, _source TEXT"

    /** SQL type of a column. required is not written as NOT NULL: validation is done in actions, so migrations don't fail because of old data. */
    fun sqlType(type: ColType): String = when (type) {
        ColType.text, ColType.date, ColType.enum, ColType.json, ColType.file -> "TEXT"
        ColType.number -> "REAL"
        ColType.money, ColType.bool, ColType.time, ColType.ref -> "INTEGER"
    }

    fun quote(name: String): String = "\"" + name.replace("\"", "\"\"") + "\""

    /** CREATE TABLE for one user table: internal columns first, then the declared columns in manifest order. Running it when the table already exists fails (migrations rely on this to detect leftovers). */
    fun createTable(name: String, t: TableDecl): String {
        val cols = t.columns.entries.joinToString("") { (col, decl) -> ", ${quote(col)} ${sqlType(decl.type)}" }
        return "CREATE TABLE ${quote(name)} ($INTERNAL_COLUMNS$cols)"
    }

    /**
     * Internal tables: _mika_log is the change log (one batch per action, ordered by seq within a batch; op is insert|update|delete,
     * old/new is JSON of the row's affected fields), _mika_meta stores key-values (such as schema_version).
     */
    fun internalTables(): List<String> = listOf(
        "CREATE TABLE IF NOT EXISTS _mika_log (batch INTEGER, seq INTEGER, at INTEGER, action TEXT, source TEXT, " +
            "tbl TEXT, row INTEGER, op TEXT, old TEXT, new TEXT, PRIMARY KEY(batch, seq))",
        "CREATE TABLE IF NOT EXISTS _mika_meta (key TEXT PRIMARY KEY, value TEXT)",
    )

    /** Creates the internal tables and all user tables in the manifest, skipping existing ones; schema_version is written as 1 only when it's not there yet, never overwriting the value after a migration. */
    fun init(db: SqlDb, m: MiniAppManifest) = db.tx {
        internalTables().forEach { db.exec(it) }
        val existing = db.query("SELECT name FROM sqlite_master WHERE type = 'table'").rows.map { it.single() as String }.toSet()
        m.tables.filterKeys { it !in existing }.forEach { (name, t) -> db.exec(createTable(name, t)) }
        db.exec("INSERT OR IGNORE INTO _mika_meta (key, value) VALUES ('schema_version', '1')")
    }
}
