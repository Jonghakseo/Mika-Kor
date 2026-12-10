// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.testing

import com.wangzan101.mika.core.assembly.knownTools
import com.wangzan101.mika.core.assembly.recordedTools
import com.wangzan101.mika.core.cap.sandbox.SANDBOX
import com.wangzan101.mika.core.cap.web.WEB
import com.wangzan101.mika.core.tool.ToolIndex
import com.wangzan101.mika.core.tool.Verb

/** For tests: declarations of all Mika tools. */
internal val TOOLS: ToolIndex get() = knownTools()

/** For tests: tool declarations for reading run records (old names from before renaming are recognized too). */
internal val RECORDED_TOOLS: ToolIndex get() = recordedTools()

/** For tests: look up the action a tool performs by tool name. */
internal fun verb(name: String): Verb? = TOOLS.verb(name)

/** For tests: tool names that can go into do_steps, in definition order. */
internal val BATCHABLE: List<String> get() = TOOLS.names.filter { TOOLS[it]!!.batchable }

/** For tests: tool names of the web and sandbox groups. */
internal val WEB_TOOLS: Set<String> get() = TOOLS.names.filter { TOOLS[it]!!.capability == WEB }.toSet()
internal val SANDBOX_TOOLS: Set<String> get() = TOOLS.names.filter { TOOLS[it]!!.capability == SANDBOX }.toSet()

internal const val WEB_SCRIPT_TOOL = "web_script"
internal const val INTERACT_TOOL = "web_interact"

/** For tests: a reply without calls, i.e. the final answer handed to the user. */
internal fun answerReply(text: String) =
    com.wangzan101.mika.core.model.ModelReply(listOf(com.wangzan101.mika.core.model.Part.Text(text)), com.wangzan101.mika.core.model.StopReason.EndTurn, null)

/** For tests: the task got done, the answer handed over is [answer], and the check found no problem (verified, or nothing to check; sources are tested separately). */
internal fun assertAnswered(answer: String, end: com.wangzan101.mika.core.agent.TaskState) {
    val s = end as? com.wangzan101.mika.core.agent.TaskState.Succeeded ?: throw AssertionError("not succeeded: $end")
    org.junit.Assert.assertEquals(answer, s.answer)
    org.junit.Assert.assertTrue("$end", !s.doubtful && s.unconfirmed.isEmpty())
}
