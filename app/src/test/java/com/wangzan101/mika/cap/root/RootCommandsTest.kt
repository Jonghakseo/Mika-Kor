// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.root

import com.wangzan101.mika.core.cap.root.RootRun
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class RootCommandsTest {
    /** After a task has got its port and the setting is then turned off, the old port can no longer start su either, let alone record it as authorization denied. */
    @Test
    fun turningTheSettingOffStopsAnExistingPort() = runBlocking {
        var suCalls = 0
        var refusalCalls = 0
        val commands = RootCommands(
            su = { suCalls++; "/system/xbin/su" },
            allowed = { false },
            refused = { refusalCalls++ },
        )

        assertEquals(RootRun.Denied, commands.run("id", 1_000))
        assertEquals(0, suCalls)
        assertEquals(0, refusalCalls)
    }
}
