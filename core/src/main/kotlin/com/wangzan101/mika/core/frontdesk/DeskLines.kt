// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.frontdesk

import com.wangzan101.mika.core.model.takeWhole

/** Maximum characters in one front desk progress line; longer ones are truncated. Understood at a glance/on one listen; details should not come up here anyway. */
const val DESK_LINE_MAX_CHARS = 40

/** Limit on task result text handed to the front desk: when sent back to the realtime model, the protocol frame limits the total length of tool results, so leave room for the outer wrapping. */
const val DESK_RESULT_MAX_CHARS = 1_800

/**
 * A piece of task result handed to the front desk model: given as is if within [max]; otherwise truncated, with the end marking that it was truncated and how long the full text is, and when [taskId] is not null also saying
 * where to continue reading with [DeskTools.READ_RESULT] (the offset is where it was cut). The truncated text together with the marker does not exceed [max].
 */
fun clipForDesk(text: String, max: Int, taskId: String?): String {
    if (text.length <= max) return text
    val shown = text.takeWhole((max - truncatedMark(max, text.length, taskId).length).coerceAtLeast(0))
    return shown + truncatedMark(shown.length, text.length, taskId)
}

private fun truncatedMark(shown: Int, total: Int, taskId: String?): String =
    if (taskId == null) "\n[truncated: showing $shown of $total chars]"
    else "\n[truncated: showing $shown of $total chars; call ${DeskTools.READ_RESULT} with task_id $taskId and offset $shown to read the rest]"

/**
 * When seeding the history, the most recent Mika message (most likely the full result just written into the conversation) carries at most this many characters: when the user asks "what is item 8" while looking at the full text,
 * the replying model has to see it too, or it would look as if Mika forgot what it just said. Older ones are cut at [DESK_RESULT_MAX_CHARS].
 */
const val DESK_SEED_LATEST_MAX_CHARS = 12_000

/** Coordinate shapes: the [x,y] and (x,y) common in UI trees/tap positions, and their full-width variants; bounds are two adjacent pairs, stripped pair by pair. */
private val COORDINATE_PATTERN = Regex("""[\[\(（【]\s*\d+\s*[,，、]\s*\d+\s*[\]\)）】]""")

/**
 * A quoted span: details such as event titles, contact names and message content are usually quoted, so the whole span is stripped. `【】` is also stripped as a quote span (when not in number form).
 * The ASCII single quote is also the apostrophe in English (don't, it's): it only counts as a quote when neither side touches a letter or digit, so those inside words are left alone.
 */
private val QUOTED_PATTERN = Regex(
    """「[^」]*」|『[^』]*』|《[^》]*》|【[^】]*】|"[^"]*"|“[^”]*”|‘[^’]*’|(?<![\p{L}\p{N}])'[^']*'(?![\p{L}\p{N}])""",
)

private val WHITESPACE_RUN = Regex("""\s+""")

/** Strips details such as coordinates and quoted titles, and collapses the whitespace left behind. */
fun stripDetails(text: String): String =
    WHITESPACE_RUN.replace(COORDINATE_PATTERN.replace(QUOTED_PATTERN.replace(text, ""), ""), " ").trim()

/** Turns one progress sentence into a front desk line: strips details and cuts to [DESK_LINE_MAX_CHARS] characters; null when nothing is left after stripping. */
fun deskLine(narration: String?): String? =
    narration?.let { stripDetails(it).take(DESK_LINE_MAX_CHARS) }?.ifBlank { null }
