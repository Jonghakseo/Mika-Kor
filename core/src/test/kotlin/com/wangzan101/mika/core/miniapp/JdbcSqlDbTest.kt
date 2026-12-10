// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.miniapp

import java.io.File

/** Runs [SqlDbContract] against the database implementation on the JVM. */
class JdbcSqlDbTest : SqlDbContract() {
    override fun open(file: File, readOnly: Boolean): SqlDb = JdbcOpener.open(file, readOnly)
}
