// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.miniapp

import com.wangzan101.mika.core.prompt.Prompts
import com.wangzan101.mika.core.screen.observation.Untrusted
import kotlinx.serialization.json.JsonPrimitive

/**
 * Mika proactively suggests improvements (design doc §11.5): after a task with the user present used a mini app and the tools recorded a signal (`rejected_params` parameters rejected,
 * `raw_sql` read-only SQL used), once the answer is delivered a light model drafts a suggestion in the background. This only covers the rules:
 * which signals get a draft, the prompt for the model, how the reply is taken, and how many are kept in the record.
 */
object Suggestions {
    /** The most unhandled suggestions kept per mini app. */
    const val MAX = 3

    /** How long the same signal is not drafted again. */
    const val WINDOW_MS = 7 * 24 * 60 * 60 * 1000L

    /** The most characters in the sentence shown to people. */
    const val TEXT_MAX = 40

    /** The most characters in the sentence used as the iteration goal. */
    const val GOAL_MAX = 120

    /**
     * Which of [signals] should be drafted this time: none when the unhandled ones have already reached [MAX];
     * signals already drafted within 7 days are dropped - based on [MiniAppEntry.drafted] (still kept after a suggestion is deleted with "don't use") and the suggestions still there.
     */
    fun shouldDraft(entry: MiniAppEntry, signals: Set<String>, nowMs: Long): Set<String> {
        if (entry.suggestions.size >= MAX) return emptySet()
        fun recent(atMs: Long) = nowMs - atMs < WINDOW_MS
        return signals.filterTo(linkedSetOf()) { signal ->
            entry.drafted[signal]?.let(::recent) != true && entry.suggestions.none { it.signal == signal && recent(it.atMs) }
        }
    }

    /**
     * Prompt for the light model (`roles/miniapp_suggest.md`): the signals, the mini app's card [card], and what the user said this time [userWords].
     * The card and the user's words are both wrapped in untrusted; when the card is empty (the port didn't get it), the name and description from manifest [m] stand in.
     */
    fun prompt(m: MiniAppManifest, card: String, signals: Set<String>, userWords: String): String {
        val shown = card.trim().ifEmpty { listOf(m.name, m.description).filter { it.isNotBlank() }.joinToString("\n") }
        return Prompts.fill(
            Prompts.role("miniapp_suggest"),
            mapOf(
                "signals" to signals.sorted().joinToString(", "),
                "card" to Untrusted.wrap(shown, "miniapp"),
                "words" to Untrusted.wrap(userWords.trim(), "user"),
                "text_max" to TEXT_MAX,
                "goal_max" to GOAL_MAX,
            ),
        )
    }

    /**
     * Turns `{"text":"…","goal":"…"}` in the model's reply (possibly wrapped in explanation or a code block) into a suggestion;
     * null when, after trimming surrounding whitespace, text is empty or over [TEXT_MAX] characters, goal is empty or over [GOAL_MAX] characters, or either isn't a string.
     */
    fun parse(reply: String, signal: String, nowMs: Long, id: String): Suggestion? {
        val obj = firstJsonObject(reply) ?: return null
        fun field(name: String, max: Int): String? =
            (obj[name] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() && it.length <= max }
        val text = field("text", TEXT_MAX) ?: return null
        val goal = field("goal", GOAL_MAX) ?: return null
        return Suggestion(id, text, goal, signal, nowMs)
    }

    /** Adds [s] to the record: keeps only the newest [MAX] by time, newest first (one with the same id is replaced); [MiniAppEntry.drafted] records when this kind of signal was drafted (only ever moves later). */
    fun add(entry: MiniAppEntry, s: Suggestion): MiniAppEntry {
        val kept = (entry.suggestions.filter { it.id != s.id } + s).sortedByDescending { it.atMs }.take(MAX)
        val at = maxOf(entry.drafted[s.signal] ?: s.atMs, s.atMs)
        return entry.copy(suggestions = kept, drafted = entry.drafted + (s.signal to at))
    }
}
