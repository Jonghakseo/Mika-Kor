// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika

import org.junit.Assert.assertEquals
import org.junit.Test

class MikaQuitTest {
    /** On a full quit every one of Mika's tasks is closed (the main screen and the separate one each mini app starts); if one cannot be closed, the rest are still closed. */
    @Test fun quitClosesEveryTaskEvenIfOneFails() {
        val closed = mutableListOf<String>()
        closeAllTasks(listOf("main", "miniapp:app-5922", "miniapp:app-129e")) { task ->
            if (task == "miniapp:app-5922") error("gone already")
            closed += task
        }
        assertEquals(listOf("main", "miniapp:app-129e"), closed)
    }
}
