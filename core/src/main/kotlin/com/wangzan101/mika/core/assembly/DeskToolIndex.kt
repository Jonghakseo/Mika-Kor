// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.assembly

import com.wangzan101.mika.core.model.takeWhole
import com.wangzan101.mika.core.prompt.Prompts
import com.wangzan101.mika.core.tool.AgentTool

/**
 * The task tool index visible to the front desk: the tools a task can use, grouped by capability (in the same order as [allTools]).
 * Generated on the fly straight from the tool declarations, so adding, removing, renaming or redescribing tools is picked up automatically, with no separate hand-written copy.
 *
 * The index lives in the assembly layer: by rule the front desk side (core/frontdesk) does not know capabilities; only here are several capabilities known at once.
 * The caller passes this text into the front desk prompt [com.wangzan101.mika.core.frontdesk.DeskPrompt.user].
 *
 * The tools a particular task holds are computed at the start from its own [com.wangzan101.mika.core.tool.ToolDispatcher.definitions];
 * the front desk has no particular task, so it uses the full set from the declarations, [allTools] (which is where definitions come from): this is "what can be done",
 * and which ones a particular task actually gets is decided by the task from its own settings.
 *
 * Each group gives only its entry tool (calling it brings out the whole group) a short description, and only lists the names of the rest: describing all of them would take three to four thousand tokens,
 * not worth carrying in every front desk request (see the one to two thousand tokens in #1092). The entry tool's short description is taken from `prompts/entries/<tool name>.md`
 * (its first sentence), the same text a background task sees when that group is folded.
 *
 * The same tool list always produces the same text: the system prompt prefix stays stable and prompt caching is not affected.
 */
object DeskToolIndex {
    /** This section is knowledge, not tools the front desk can call; the heading says so once more. */
    private const val HEADING = "Work tools (what a task you dispatch can use; you cannot call them yourself):"

    /** The maximum length of one description line; entry tool short descriptions are all short, this guards against them getting long later. */
    private const val MAX_LINE_CHARS = 300

    /**
     * How each capability is named in the index. When a capability is added, a test points out which one is missing; even if missing it falls back to the capability id, so it never lacks a heading.
     * Capability ids are in each capability's constants (phone, web, sandbox...); the core's own tools have no capability id (null).
     */
    private val LABELS: Map<String?, String> = mapOf(
        null to "General (task basics: questions, memory, knowledge, web search, scheduling, Mika itself)",
        "phone" to "Phone (apps on the phone's virtual display)",
        "web" to "Web (Mika's built-in browser)",
        "sandbox" to "Linux sandbox (shell, files, scripts)",
        "audio" to "Audio (speech and sound files)",
        "transcribe" to "Transcription",
        "image" to "Images",
        "video" to "Video",
        "miniapp" to "Mini apps",
        "root" to "Root commands (rooted phones only)",
        "calls" to "Phone calls",
        "phonedata" to "Phone data (SMS, contacts, calendar, health, files)",
        "device_files" to "Device folders (folders the user granted)",
        "channel_owner" to "Owner chat push: WeChat / Telegram / Discord / Slack (only when the task is asked to send to the user)",
    )

    /** The whole index; generated on first use, then byte-for-byte the same. Used by other modules, hence public. */
    val text: String by lazy { render(allTools()) }

    /** Computed from [tools] (tests use another tool list); groups follow the order in which each capability first appears. */
    internal fun render(tools: List<AgentTool>): String {
        val groups = LinkedHashMap<String?, MutableList<AgentTool>>()
        tools.forEach { groups.getOrPut(it.capability) { mutableListOf() } += it }
        return buildString {
            append(HEADING)
            groups.forEach { (capability, members) ->
                append("\n\n").append(label(capability)).append(':')
                members.forEach { tool ->
                    append("\n- ").append(tool.name)
                    entryLine(tool)?.let { append(" — ").append(it) }
                }
            }
        }
    }

    /** Lets tests check that every capability has a name. */
    internal fun label(capability: String?): String = LABELS[capability] ?: capability ?: "Other"

    internal fun knownCapabilities(): Set<String?> = LABELS.keys

    /** Entry tools use their short description; other tools are only listed by name. */
    private fun entryLine(tool: AgentTool): String? =
        if (tool.entry == null) null else firstSentence(Prompts.entry(tool.name))

    /** The first sentence; the whole text (still no longer than [MAX_LINE_CHARS]) when there is no ending such as a period. */
    private fun firstSentence(text: String): String {
        val sentence = SENTENCE.find(text)?.groupValues?.get(1) ?: text
        val line = sentence.replace(WHITESPACE, " ").trim()
        if (line.length <= MAX_LINE_CHARS) return line
        val cut = line.takeWhole(MAX_LINE_CHARS)
        return cut.substringBeforeLast(' ', cut).trimEnd() + "…"
    }

    /** A period, question mark or exclamation mark followed by whitespace or the end; dots in decimals and paths do not count. */
    private val SENTENCE = Regex("""^(.+?[.!?])(?:\s|$)""", RegexOption.DOT_MATCHES_ALL)
    private val WHITESPACE = Regex("""\s+""")
}
