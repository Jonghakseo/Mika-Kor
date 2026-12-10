// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import androidx.test.platform.app.InstrumentationRegistry

/** For on-device tests: the task environment inside the app-under-test process (swapping the model source, evaluation hooks, viewing screen frames). */
internal val testTasks: TaskEnvironment
    get() = TaskEnvironment.of(InstrumentationRegistry.getInstrumentation().targetContext)
