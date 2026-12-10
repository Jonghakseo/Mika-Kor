// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.miniapp

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Contract for [SqlDb]: the checks themselves are in core's [SqlDbChecks] (the app's "Mini app self-test" runs them too); here each one is a test.
 * On the JVM, JdbcSqlDb inherits it (unit tests of core and app); on a real device, AndroidSqlDb inherits it in app's androidTest.
 */
abstract class SqlDbContract {
    @get:Rule val tmp = TemporaryFolder()

    /** Open a database by file; a [readOnly] connection cannot write. */
    abstract fun open(file: File, readOnly: Boolean): SqlDb

    private fun check(name: String) = SqlDbChecks.check(name, SqlOpener(::open), tmp.newFolder(name))

    @Test fun roundTripsTypes() = check("roundTripsTypes")
    @Test fun txRollsBackOnThrow() = check("txRollsBackOnThrow")
    @Test fun opensInWalWithForeignKeysOff() = check("opensInWalWithForeignKeysOff")
    @Test fun readOnlyRejectsWrites() = check("readOnlyRejectsWrites")
    @Test fun maxRowsKeepsTotal() = check("maxRowsKeepsTotal")
    @Test fun timeoutThrowsSqlTimeout() = check("timeoutThrowsSqlTimeout")
    @Test fun vacuumIntoCopies() = check("vacuumIntoCopies")
    @Test fun vacuumAndPragmaRunThroughExec() = check("vacuumAndPragmaRunThroughExec")

    /** Reminder when [SqlDbChecks] gains a check without a test here: every check must have a test of the same name. */
    @Test fun everyCheckHasATest() {
        val tests = SqlDbContract::class.java.declaredMethods.filter { it.isAnnotationPresent(Test::class.java) }.map { it.name }.toSet()
        assertEquals(emptyList<String>(), SqlDbChecks.names.filter { it !in tests })
    }
}
