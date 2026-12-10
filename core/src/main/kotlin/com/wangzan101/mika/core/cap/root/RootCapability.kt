// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.root

import com.wangzan101.mika.core.capability.Capability
import com.wangzan101.mika.core.capability.CapabilityKey
import com.wangzan101.mika.core.capability.CapabilityStatus
import com.wangzan101.mika.core.capability.PromptEnv
import com.wangzan101.mika.core.prompt.Prompts
import com.wangzan101.mika.core.tool.AgentTool
import com.wangzan101.mika.core.tool.ToolContext

internal const val ROOT = "root"

/** Port for running commands as root: provided by the App on a rooted phone when the user has turned on "Allow Mika to run root commands", otherwise not provided (and the tool is not registered either). */
interface RootPort {
    /** Runs [command] as root, for at most [timeoutMs]. Blocks; the implementation switches to an IO thread itself. */
    suspend fun run(command: String, timeoutMs: Long): RootRun
}

/** Outcome of a root command. */
sealed interface RootRun {
    /**
     * It ran. [stdout] and [stderr] keep at most 1 MB each; the rest is dropped and counted in [droppedBytes]; [timedOut]: ended at the time limit.
     */
    data class Done(
        val exitCode: Int, val timedOut: Boolean, val stdout: String, val stderr: String, val droppedBytes: Long, val durationMs: Long,
    ) : RootRun

    /** su refused (the user revoked the grant in the root manager). */
    data object Denied : RootRun

    /** su didn't answer. */
    data object NoAnswer : RootRun

    /** su can no longer be found on the phone. */
    data object Unavailable : RootRun
}

/**
 * Root commands: one tool, [RootRunCommand]. Installed only when the user has turned it on and the App provides the port; doesn't touch the screen and isn't folded (only one tool).
 * Commands that change things ask the user first in Ask mode (the tool declares this per arguments, see [RootRunCommand.approvalRisk]).
 */
internal class RootCapability(val port: RootPort) : Capability {
    override val id = ROOT

    override fun status(): CapabilityStatus = CapabilityStatus.Available

    override fun tools(): List<AgentTool> = RootGroup.tools

    override fun sections(env: PromptEnv): List<String> =
        if (RootGroup.tools.any { it.name in env.offered }) listOf(env.gate(Prompts.capability(ROOT))) else emptyList()

    override fun onTaskStart(ctx: ToolContext) {
        ctx[KEY] = this
    }

    companion object {
        val KEY = CapabilityKey<RootCapability>(ROOT)
    }
}

internal val ToolContext.rootPort: RootPort? get() = this[RootCapability.KEY]?.port
