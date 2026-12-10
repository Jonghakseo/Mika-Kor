// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

/**
 * Tool calls leaked into the reply text: some inference services occasionally fail to parse the model's tool call, and the call comes back as plain text.
 * Such a reply is not an answer and must not be given to the user.
 *
 * Only common tool-call markers are recognized, and one of Mika's tool names (whole word) must appear after the marker: an answer that explains these formats does not count.
 * It only detects; it neither parses nor executes the call in the text.
 */
internal object LeakedToolCall {
    /** Markers models commonly use when writing tool calls. */
    private val MARKERS = listOf(
        "<tool_call>", "<function=",
        "<|python_tag|>",
        "[TOOL_CALLS]",
        "<｜tool▁calls▁begin｜>", "<｜tool▁call▁begin｜>",
        "<|tool_calls_section_begin|>", "<|tool_call_begin|>",
    )

    /**
     * Returns the tool name when [text] leaks a call to one of the tools in [toolNames]; null otherwise.
     * Only tool names appearing after the first call marker are considered, taking the earliest: words such as wait or find that share a tool's name in the text before the marker do not count.
     */
    fun find(text: String, toolNames: Collection<String>): String? {
        val start = MARKERS.mapNotNull { m -> text.indexOf(m).takeIf { it >= 0 } }.minOrNull() ?: return null
        return toolNames.filter { it.isNotEmpty() }
            .mapNotNull { name -> wholeWord(name).find(text, start)?.let { name to it.range.first } }
            .minByOrNull { it.second }?.first
    }

    private fun wholeWord(name: String) = Regex("(?<![A-Za-z0-9_])" + Regex.escape(name) + "(?![A-Za-z0-9_])")
}
