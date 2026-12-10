// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.capability

import com.wangzan101.mika.core.screen.uistate.ScreenFamily
import com.wangzan101.mika.core.screen.uistate.Surface
import com.wangzan101.mika.core.safety.guard.OffScreenGuard
import com.wangzan101.mika.core.learn.knowledge.BundledScripts
import com.wangzan101.mika.core.screen.observation.Look
import com.wangzan101.mika.core.tool.AgentTool
import com.wangzan101.mika.core.tool.ToolContext
import com.wangzan101.mika.core.tool.ToolExecution
import com.wangzan101.mika.core.tool.Verb
import kotlinx.serialization.json.JsonObject

/** Whether the capability can be used at this moment. */
sealed interface CapabilityStatus {
    data object Available : CapabilityStatus
    /** Usable, but something is still missing (the runtime environment is being prepared, part of the features are absent). */
    data class Degraded(val reason: String) : CapabilityStatus
    data class Unavailable(val reason: String) : CapabilityStatus
}

/**
 * What each group of sections sees when the system prompt is assembled: the tool names and switches this task gives the model;
 * [screens] is how many kinds of screen are among the tools this task gives the model (phone, web..., folded ones given only as an entry tool count too).
 */
class PromptEnv(
    val offered: Set<String>, val inlineScreen: Boolean, val screens: Int = 1,
    /** Capabilities that are open (including those that don't fold); null means all of them are open. A folded capability doesn't contribute its own sections. */
    val open: Set<String>? = null,
    /** The screens among [screens] that are open. */
    val openScreens: Int = screens,
) {
    /** Capability [id] is open (or doesn't fold). */
    fun isOpen(id: String): Boolean = open == null || id in open

    /**
     * A line in a section that only holds when certain tools are offered starts with `<!-- needs: 工具名, … -->`: it is kept (marker removed) only if all those tools are in this task's tool list,
     * otherwise the whole line is dropped. Lines without a marker are kept as is.
     */
    fun gate(text: String): String = text.lines().mapNotNull { line ->
        val m = NEEDS.find(line) ?: return@mapNotNull line
        val tools = m.groupValues[2].split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (tools.all { it in offered }) m.groupValues[1] + m.groupValues[3] else null
    }.joinToString("\n")

    private companion object {
        val NEEDS = Regex("^(\\s*)<!-- needs: ([a-z0-9_, ]+) -->\\s?(.*)$")
    }
}

/** A group of sections in the system prompt; each capability gives one group, and the core has its own too. */
internal fun interface PromptSections {
    fun sections(env: PromptEnv): List<String>
}

/**
 * One capability (phone, web, sandbox...): its own tools, its sections in the system prompt, screens and guards.
 * The core knows capabilities only through this interface; one instance per task, with ports given at construction.
 */
internal interface Capability : PromptSections {
    val id: String

    fun status(): CapabilityStatus

    /** This group of tools opens only when used (see [com.wangzan101.mika.core.tool.ToolGroups]): at the start only the entry tool is there; a group that doesn't fold always has all its tools. */
    val folds: Boolean get() = false

    /** When port availability can change with outside choices, the catalog and execution are rechecked every time; ordinary capabilities still freeze the catalog at the start. */
    val dynamicAvailability: Boolean get() = false

    /** Open this group at the start based on this request ([task]) (when it will surely be needed); not opened by default. */
    fun preload(task: String): Boolean = false

    /** What the user typed themselves: the user's message ([text]) with this capability's notes removed (such as the page notes of the browser screen); returned unchanged when there are no such notes. */
    fun userWords(text: String): String = text

    /** All the tools this capability may offer; whether this task can use them is up to each tool, based on the context. */
    fun tools(): List<AgentTool>

    /** A capability with a screen gives the shape of its set of screen tools (even when no port is connected). */
    val family: ScreenFamily? get() = null

    /** The screen with a port connected; null if none. This capability's set of screen tools only acts on it. */
    val surface: Surface? get() = null

    /** Given when skill scripts can run. */
    val scripts: BundledScripts? get() = null

    /** This task starts: put the ports and state the tools need into the tool context. */
    fun onTaskStart(ctx: ToolContext) {}

    /** This task ends (done, failed and cancelled all count): release what was started during the task (background commands etc.). */
    fun onTaskEnd(ctx: ToolContext) {}

    /** The user said something during the task (answered a follow-up question, handed back after a takeover). */
    fun onUserAnswered(ctx: ToolContext) {}

    /**
     * An outward action (sending, submitting, see [com.wangzan101.mika.core.action.OutwardPacing]) is about to happen on this capability's screen; [site] is the website or app it is on.
     * When it is done, [onOutwardEnd] always follows ([done]: it succeeded).
     */
    fun onOutwardStart(ctx: ToolContext, site: String) {}

    fun onOutwardEnd(ctx: ToolContext, site: String, done: Boolean) {}

    /**
     * An action that changes the screen ([verb]) is about to happen on this capability's screen: first pause according to this capability's pacing (see [com.wangzan101.mika.core.action.ActionExecutor];
     * single steps and each step in a batch all pass through here). [outward]: this step is an outward action (sending, submitting). No pause by default.
     */
    suspend fun beforeWrite(ctx: ToolContext, verb: Verb?, outward: Boolean): Paced = Paced.NONE

    /** That action is done ([result] is its result); not called for actions that [beforeWrite] stopped and didn't do. */
    fun afterWrite(ctx: ToolContext, verb: Verb?, result: JsonObject) {}

    /** Guard for the tools that don't touch the screen, one per task; null if none. */
    fun guard(): OffScreenGuard? = null

    /**
     * Takes another look at how this capability is right now before the check (without changing anything the model holds); with [withImage], together with a frame. null when there's nothing to look at.
     */
    suspend fun freshLook(ctx: ToolContext, withImage: Boolean): Look? = null
}

/**
 * Result of pausing according to the capability's pacing before an action that changes the screen: paused [waitMs] (counted in this call's waiting), scrolled lightly [idleScrolls] times during the dwell (goes only into the run record);
 * when [stop] is not null, the action is not done and [stop] is this call's result (the screen count limit was reached, the user steered during the dwell).
 */
internal class Paced(val waitMs: Long = 0, val idleScrolls: Int = 0, val stop: ToolExecution? = null) {
    companion object {
        val NONE = Paced()
    }
}

/** Key for something a capability puts into the tool context; the core doesn't know what's inside. */
class CapabilityKey<T : Any>(val name: String)
