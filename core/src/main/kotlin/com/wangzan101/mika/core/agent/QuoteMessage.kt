// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.model.takeWhole

/**
 * How to write it when the user's words quote an earlier message: the first line of the words says whose words are quoted (fixed English, which the model understands at a glance; the chat screen recognizes this line),
 * then each line starting with "> " is the quoted content, and after a blank line comes what the user says this time. For example
 * ```
 * > [Quoting your earlier reply]
 * > Light rain tomorrow morning...
 *
 * Should I bring an umbrella then
 * ```
 * These words are stored in the conversation as is and handed to the task (the same for a new task and a steer); this is exactly what the model sees. The chat screen uses it to draw the quoted content as a small pale block above the bubble.
 * The quoted part: it does not count for the language hint and the answer's language check; it counts for quotes in memories and skills only when it quotes the user's own words (see [UserWords]). Words in old conversations have no such line and are shown as is.
 */
object QuoteMessage {
    /** Whose words are quoted: Mika's answer, or something the user said earlier. */
    enum class From(val header: String) {
        Mika("> [Quoting your earlier reply]"),
        You("> [Quoting my earlier message]"),
    }

    /** At most this many characters of the quoted content are handed to the model; the rest is cut off and "…" is added at the end. */
    const val MAX_CHARS = 1000

    data class Quote(val from: From, val text: String)

    /** A message split apart: [quote] is the quoted message (null when nothing is quoted), [words] is what the user says this time (the original words when nothing is quoted). */
    data class Parsed(val quote: Quote?, val words: String)

    /** Quoted content: trim leading and trailing whitespace, and truncate beyond [max] with "…" added. */
    fun clip(text: String, max: Int = MAX_CHARS): String {
        val t = text.trim()
        return if (t.length <= max) t else t.takeWhole(max).trimEnd() + "…"
    }

    /**
     * Quote first, words after; the original words when there is no quote or the quoted content is empty. The quoted content is cut at [max] (when the user quotes a message in the composer it is [MAX_CHARS];
     * not cut when the front desk hands the complete result of one task to another).
     */
    fun compose(quote: Quote?, words: String, max: Int = MAX_CHARS): String {
        val body = quote?.let { clip(it.text, max) }?.takeIf { it.isNotEmpty() } ?: return words
        val block = (listOf(quote.from.header) + body.lines().map { if (it.isBlank()) ">" else "> $it" }).joinToString("\n")
        return if (words.isEmpty()) block else "$block\n\n$words"
    }

    fun parse(text: String): Parsed {
        val lines = text.lines()
        val from = From.entries.firstOrNull { it.header == lines.firstOrNull()?.trim() } ?: return Parsed(null, text)
        var i = 1
        val quoted = mutableListOf<String>()
        while (i < lines.size && lines[i].startsWith(">")) {
            quoted += lines[i].removePrefix(">").removePrefix(" ")
            i++
        }
        return Parsed(Quote(from, quoted.joinToString("\n").trim()), lines.drop(i).joinToString("\n").trim())
    }

    /** The words with the quote removed; returned as is when there is no quote. */
    fun words(text: String): String = parse(text).words
}
