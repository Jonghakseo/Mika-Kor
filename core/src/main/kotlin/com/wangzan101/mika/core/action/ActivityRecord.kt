// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.action

import com.wangzan101.mika.core.run.record.Redactor
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.tool.Risk
import com.wangzan101.mika.core.tool.ToolDispatcher
import com.wangzan101.mika.core.tool.ToolExecution
import com.wangzan101.mika.core.tool.Verb
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Builds activities from real execution results, so what was done is not guessed from the model's progress text. */
internal object ActivityRecord {
    private val controls = setOf(
        Verb.Wait, Verb.AskUser, Verb.RequestConfirmation, Verb.HandToUser,
        Verb.HandleObstacle, Verb.EndNotDone,
    )
    // Element refs only mean something to the model; they are not used as the object shown to people
    private val targetKeys = listOf("package", "url", "path", "query")

    fun of(
        tools: ToolDispatcher, tool: String, args: JsonObject, exec: ToolExecution,
        step: Int, source: String, callId: String, atMs: Long, outward: Boolean = false,
    ): RunEvent.Activity? {
        val verb = tools.verb(tool)
        if (verb in controls) return null
        // The text used to filter notifications (a person's name, a conversation name) is not recorded as the object
        val target = if (verb == Verb.NoticesRead) null else RunEvent.placeLabel(exec.place)
            ?: targetKeys.firstNotNullOfOrNull { (args[it] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }
        val content = exec.content
        val failed = content["ok"] == JsonPrimitive(false)
        val effect = if (failed) {
            (content["error"] as? JsonPrimitive)?.contentOrNull ?: "failed"
        } else {
            ((content["effect"] as? JsonObject)?.get("kind") as? JsonPrimitive)?.contentOrNull
                ?: when (exec.changed) { true -> "changed"; false -> "unchanged"; null -> "completed" }
        }
        return RunEvent.Activity(
            atMs, step, if (tools.declaredRisk(tool) == Risk.Read) "observe" else "act",
            tool, target?.let { RunEvent.clip(Redactor.text(it)) }, effect,
            exec.observations.map { it.id }.filter { it > 0 }.distinct(), source, callId,
            exec.observations.lastOrNull { !it.title.isNullOrBlank() }?.title?.let { RunEvent.clip(Redactor.text(it)) },
            failed, outward,
            mcpConnector = (exec.record["mcpConnector"] as? JsonPrimitive)?.contentOrNull?.let { RunEvent.clip(Redactor.text(it)) },
        )
    }
}
