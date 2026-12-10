// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.tool

import com.wangzan101.mika.core.model.ToolSpec
import com.wangzan101.mika.core.prompt.Prompts

/**
 * Tools of this task: [all] is every tool the capabilities and the core may offer (in the order sent to the model); those this task can call are filtered by configuration.
 * Each call finds the tool by name and runs it; the dispatcher doesn't know concrete tools. [groupOf] gives the group a tool belongs to (see [ToolGroups]; null when always there).
 */
internal class ToolRegistry(
    private val ctx: ToolContext,
    private val all: List<AgentTool>,
    private val groupOf: (AgentTool) -> String? = { null },
    private val dynamicCapabilities: Set<String> = emptySet(),
) {
    private val declared: Map<String, AgentTool> = all.associateBy { it.name }
    private fun dynamic(tool: AgentTool) = tool.capability in dynamicCapabilities
    private val tools: Map<String, AgentTool> = all.filter { !dynamic(it) && it.available(ctx) }.associateBy { it.name }

    init {
        check(declared.size == all.size) { "duplicate tool names" }
    }

    operator fun get(name: String): AgentTool? = declared[name]?.let { tool ->
        if (dynamic(tool)) tool.takeIf { it.available(ctx) } else tools[name]
    }

    /** Looks up a tool's declaration by name (risk, check target...), including tools this task doesn't offer; null when unknown. */
    fun declared(name: String): AgentTool? = declared[name]

    private data class RegisteredSlot(val tool: AgentTool, val slot: ToolGroups.Slot)

    /**
     * Definitions of regular tools are frozen when the catalog is first fetched; dynamic capabilities also freeze their immutable definition text, but are filtered by the current port each time.
     * Short descriptions of entry tools are in prompts/entries/<tool name>.md, with the same parameters as the full text.
     */
    private val frozen: List<RegisteredSlot> by lazy {
        all.filter { dynamic(it) || tools.containsKey(it.name) }
            .filter { dynamic(it) || it.offered(ctx) }
            .map { t ->
                val d = t.def(ctx)
                RegisteredSlot(t, ToolGroups.Slot(
                    d.spec(),
                    t.entry?.let { ToolDef(d.name, Prompts.entry(d.name), d.props, d.required).spec() },
                    groupOf(t),
                ))
            }
    }

    private fun currentSlots(): List<ToolGroups.Slot> = frozen.filter { registered ->
        !dynamic(registered.tool) || registered.tool.available(ctx) && registered.tool.offered(ctx)
    }.map { it.slot }

    /** Every tool this task offers right now (every group open, full text). */
    fun definitions(): List<ToolSpec> = currentSlots().map { it.full }

    /** Tools sent to the model at this moment: only the groups in [expanded] are open (see [ToolGroups.layout]). */
    fun layered(expanded: Set<String>, extra: Map<String, List<ToolSpec>>): List<ToolSpec> =
        ToolGroups.layout(currentSlots(), expanded, extra)

    /** Group [group] currently has an entry tool sent to the model. */
    fun hasEntry(group: String): Boolean = currentSlots().any { it.group == group && it.entry != null }

    /** Names of the tools in group [group] currently sent to the model (in registration order). */
    fun members(group: String): List<String> = currentSlots().filter { it.group == group }.map { it.full.name }

    /** Names of tools that can go into do_steps (including ones this task doesn't offer), in registration order. */
    fun batchable(): List<String> = declared.values.filter { it.batchable }.map { it.name }

    /** Names listed in the "unknown tool" message: those available right now (the group that doesn't touch the screen depends on the runtime environment being ready and is not listed). */
    fun listedNames(): List<String> = all.filter { tool ->
        !tool.offScreen && if (dynamic(tool)) tool.available(ctx) else tools.containsKey(tool.name)
    }.map { it.name }
}
