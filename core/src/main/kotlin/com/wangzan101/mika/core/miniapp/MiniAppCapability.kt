// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.miniapp

import com.wangzan101.mika.core.capability.Capability
import com.wangzan101.mika.core.capability.CapabilityKey
import com.wangzan101.mika.core.capability.CapabilityStatus
import com.wangzan101.mika.core.capability.PromptEnv
import com.wangzan101.mika.core.prompt.Prompts
import com.wangzan101.mika.core.run.RunOrigin
import com.wangzan101.mika.core.run.RunSpec
import com.wangzan101.mika.core.tool.AgentTool
import com.wangzan101.mika.core.tool.ToolContext

/** Mini app capability (design doc §10.1): a fixed set of tools that does not change with the number of mini apps; not installed without a port. */
const val MINIAPP = "miniapp"

/**
 * The mini app capability of one task. Tools go only through [port]; [spec] gives the run ID, conversation, read-only flag and [RunSpec.miniappScope].
 * [mentioned] judges whether this message mentions a mini app's name (whether to open this group at the start).
 */
internal class MiniAppCapability(
    val port: MiniAppPort,
    val spec: RunSpec,
    private val mentioned: (String) -> Boolean,
) : Capability {
    // Mini app id -> improvement signals that came up in this task (design doc §11.5), handed to the port when the task ends
    private val signals = LinkedHashMap<String, MutableSet<String>>()

    /** A tool records an improvement signal: `rejected_params` (parameters rejected), `raw_sql` (read-only SQL used). */
    @Synchronized fun note(id: String, signal: String) {
        signals.getOrPut(id) { linkedSetOf() } += signal
    }

    @Synchronized private fun drain(): Map<String, Set<String>> = signals.mapValues { it.value.toSet() }.also { signals.clear() }

    // Whether the user has answered since a save that would delete data was refused (miniapp_needs_confirm) (design doc §11.3: only after the model asked the user with ask_user does it
    // save again with confirmDestructive). Only if refused and the user answered afterwards does this confirmDestructive count; once counted it is cleared, and the next data deletion asks again
    private var lossRefused = false
    private var answeredSinceRefusal = false

    /** A save that would delete data was refused: confirmDestructive only counts after the user answers. */
    @Synchronized fun lossRefused() {
        lossRefused = true
        answeredSinceRefusal = false
    }

    /** Whether confirmDestructive counts this time: the user has answered since the last save that would delete data was refused. */
    @Synchronized fun lossAgreed(): Boolean = lossRefused && answeredSinceRefusal

    /** The data deletion the user agreed to was saved: an approval is used only once, and the next data deletion asks again. */
    @Synchronized fun lossSaved() {
        lossRefused = false
        answeredSinceRefusal = false
    }

    /**
     * Whose name the rows this task writes into a mini app are recorded under (`_source`): a run for a data source records `feed:<data source id>`, the same as a notification data source writing directly,
     * shown as "Added automatically" in the list; others record `mika:<run ID>`.
     */
    val writer: String get() = spec.miniappFeed?.takeIf { spec.miniappScope != null }?.let { "feed:$it" } ?: "mika:${spec.id.value}"

    /**
     * A data source's Run: the fixed ending in the goal (English, with the mini app id) is not the user's words; the reply language is decided only by the goal the data source wrote itself.
     * Values a page-dispatched job (ask_mika) filled into the goal are removed centrally by [com.wangzan101.mika.core.agent.UserWords]; nothing to do here.
     */
    override fun userWords(text: String): String = if (spec.miniappScope != null) Feeds.ownGoal(text) else text

    /** The user has answered (replied to a follow-up question such as ask_user). */
    override fun onUserAnswered(ctx: ToolContext) {
        synchronized(this) { if (lossRefused) answeredSinceRefusal = true }
    }

    // Mini app id -> name and whether someone else wrote it: write results must say which mini app was written to, and ones written by others must be wrapped in untrusted markers;
    // no need to list them every time (listing counts the rows of every table)
    private val known = HashMap<String, IndexApp>()

    /** Noted in passing whenever the list is fetched. */
    @Synchronized fun remember(apps: List<IndexApp>) {
        apps.forEach { known[it.id] = it }
    }

    /** List again when not seen yet in this task. */
    @Synchronized private fun known(id: String): IndexApp? = known[id] ?: run {
        remember(port.list())
        known[id]
    }

    /** The mini app's name; the id if there is none yet. */
    fun nameOf(id: String): String = known(id)?.name ?: id

    /**
     * Mini apps from import or the directory: their description, forMika and files are written by someone else (design doc §4).
     * Ones whose origin still cannot be found after listing again are treated as written by others: better one marker layer too many than passing off someone else's words as our own.
     */
    fun foreign(id: String): Boolean = known(id)?.foreign ?: true

    /** The name may have changed after saving: record the new one; the origin follows the stored entry ([foreign]), no guessing. */
    @Synchronized fun named(id: String, name: String, foreign: Boolean) {
        known[id] = known[id]?.copy(name = name, foreign = foreign) ?: IndexApp(id, name, "", emptyMap(), 0, 0, foreign)
    }

    override val id = MINIAPP
    override val folds = true

    override fun status(): CapabilityStatus = CapabilityStatus.Available

    override fun tools(): List<AgentTool> = MiniAppGroup.tools

    override fun sections(env: PromptEnv): List<String> =
        if (env.isOpen(id) && tools().any { it.name in env.offered }) listOf(env.gate(Prompts.capability(MINIAPP))) else emptyList()

    /** Open at the start: a data source's Run, a conversation with a bound mini app, or this message mentions a mini app's name (design doc §10.1). */
    override fun preload(task: String): Boolean =
        spec.miniappScope != null || runCatching { port.boundTo(spec.threadId) != null || port.list().also(::remember).any { mentioned(it.name) } }.getOrDefault(false)

    override fun onTaskStart(ctx: ToolContext) {
        ctx[KEY] = this
    }

    /** Improvement suggestions are only drafted for tasks with the user present (UI, channel, MCP) (design doc §11.5, §10.2). */
    override fun onTaskEnd(ctx: ToolContext) {
        val found = drain()
        if (spec.provenance.origin !in USER_PRESENT) return
        found.forEach { (app, s) -> runCatching { port.signals(app, s) } }
    }

    companion object {
        val KEY = CapabilityKey<MiniAppCapability>(MINIAPP)

        /** Origins with the user present (design doc §10.2): triggers (data sources, scheduled) and subtasks do not count. */
        val USER_PRESENT = setOf(RunOrigin.Ui, RunOrigin.Channel, RunOrigin.Mcp)
    }
}
