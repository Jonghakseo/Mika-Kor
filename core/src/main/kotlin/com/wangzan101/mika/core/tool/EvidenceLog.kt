// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.tool

import com.wangzan101.mika.core.model.takeLastWhole
import com.wangzan101.mika.core.model.takeWhole
import com.wangzan101.mika.core.screen.observation.ObsForm
import com.wangzan101.mika.core.screen.observation.ObsKind
import com.wangzan101.mika.core.screen.observation.Observation
import com.wangzan101.mika.core.safety.verify.EvidenceLedger
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal const val RECENT_READS = 3
internal const val MAX_READ_CHARS = EvidenceLedger.READ_CHARS
private const val MAX_ACTION_LOG = 30
/** Facts given by the user: the latest few, each truncated keeping head and tail. */
private const val USER_FACTS = 6
private const val USER_FACT_CHARS = EvidenceLedger.OUTPUT_CHARS

/**
 * Material handed to the verifier before completion. Everything read is an observation ([Observation]: UIs and web pages read, sandbox output and files read,
 * facts in tool results), given by the capability in the tool result, and recorded by the dispatcher through [observe] into the evidence ledger [ledger], with the step number and time;
 * what the user said ([ObsKind.UserSaid]: memory search results, answers to questions) is recorded separately in [userFacts]. There is also the action list and the outcome of each takeover.
 * Each tool decides for itself what it read ([AgentTool.observations]) and what goes into the action list ([AgentTool.logTarget]).
 */
internal class EvidenceLog(private val clock: () -> Long = System::currentTimeMillis) {
    val ledger = EvidenceLedger()
    /** The current step number (set by the scheduler before each tool execution), recorded as the origin in the ledger. */
    var step: Int = 0
    /** The text of the latest few UI states read (for deduplicating UI reads). */
    val recentReads = ArrayDeque<String>()
    val actionLog = ArrayDeque<String>()
    /** Facts given by the user: memory search results, answers to ask_user in this task. */
    val userFacts = ArrayDeque<String>()
    /** App names given by list_apps, included in launch_app's facts. */
    val appLabels = mutableMapOf<String, String>()
    /** The outcome of each takeover; unlimited in number, never scrolled out like the action list. */
    val takeovers = mutableListOf<String>()
    /** Files the assistant wrote with write_file: what read_file later reads back was written by the assistant itself, and doesn't serve as evidence for the answer. */
    val writtenPaths = mutableSetOf<String>()

    /**
     * Record one observation: what the user said goes into [userFacts] (truncated keeping head and tail), the rest into the ledger (redacted, truncated, echoes removed, see [EvidenceLedger.add]).
     * Returns the entry recorded in the ledger; null when it didn't go into the ledger (what the user said, or empty after truncation).
     */
    fun observe(o: Observation): Observation? {
        if (o.kind == ObsKind.UserSaid) {
            noteUserFact(o.text)
            return null
        }
        if (o.form == ObsForm.Interface) {
            recentReads.addLast(o.text)
            while (recentReads.size > RECENT_READS) recentReads.removeFirst()
        }
        return ledger.add(o, step, clock())
    }

    /** Text the assistant typed into an input field (not a password field): the echo in the input field can't serve as evidence for the answer. */
    fun noteTyped(text: String) = ledger.noteTyped(text)

    private fun noteUserFact(text: String) {
        userFacts.addLast(if (text.length <= USER_FACT_CHARS) text else text.takeWhole(USER_FACT_CHARS * 3 / 4) + "\n…(中间省略)…\n" + text.takeLastWhole(USER_FACT_CHARS / 4))
        while (userFacts.size > USER_FACTS) userFacts.removeFirst()
    }

    fun noteTakeover(line: String) {
        ledger.noteTakeover()
        takeovers += line
        actionLog.addLast(line)
        while (actionLog.size > MAX_ACTION_LOG) actionLog.removeFirst()
    }

    /**
     * One line of the action list: [label] is "step N", [target] is the action's target, [typed] is the typed text (both given by the tool),
     * with [wide] the target is kept a bit longer (URLs, commands, paths).
     */
    fun logAction(label: String, name: String, target: String?, typed: String?, r: ToolExecution, wide: Boolean) {
        val effect = when {
            r.content["ok"] != JsonPrimitive(true) -> (r.content["error"] as? JsonPrimitive)?.content
                ?: (r.content["exitCode"] as? JsonPrimitive)?.let { "退出码 ${it.content}" } ?: "失败"
            r.changed == false -> "画面没变化"
            else -> "生效"
        }
        val what = listOfNotNull(target?.take(if (wide) 120 else 40), typed).joinToString(" ")
        actionLog.addLast("$label $name($what) $effect")
        while (actionLog.size > MAX_ACTION_LOG) actionLog.removeFirst()
    }
}

internal fun JsonObject.argStr(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
