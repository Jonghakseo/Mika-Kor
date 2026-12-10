// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.model.takeWhole

/**
 * How the message is written when the user asks Mika about the page they are viewing in Mika's browser: first a note saying which page it is (fixed English, which the model understands at once;
 * the chat screen and cards recognize this part), then a blank line and what the user said this time (as is). For example
 * ```
 * [Web page I'm viewing in Mika's browser. It is attached to this task as your current web tab.]
 * Title: Noise-cancelling headphones - Search results
 * URL: https://shop.example.com/s?k=noise-cancelling-headphones
 * Selected text:
 * | In-ear noise-cancelling headphones B2 Pro
 * [End of page]
 *
 * Pick one on this page under 700
 * ```
 * This message is stored in the conversation as is and handed to the task, and the model sees exactly this; tasks started from a browser page carry it, and so do steers that carry newly selected text.
 * The language hint, the answer's language check and memory quotes only accept the text the user typed after the note ([words]).
 * Each line of selected text starts with "| ", keeping it apart from the other lines of the note; the page title and the selected text are both truncated.
 */
object AttachedPage {
    const val HEADER = "[Web page I'm viewing in Mika's browser. It is attached to this task as your current web tab.]"
    const val END = "[End of page]"
    private const val TITLE = "Title: "
    private const val URL = "URL: "
    private const val SELECTED = "Selected text:"
    private const val SELECTED_LINE = "| "

    /** The page title is at most this many characters. */
    const val MAX_TITLE = 200

    /** At most this many characters of selected text go to the model; the rest is cut off and "…" is appended. */
    const val MAX_SELECTION = 2000

    /** The URL is at most this long (extremely long tracking parameters are not carried in full). */
    const val MAX_URL = 1000

    /** The page being viewed: [selection] is the text the user selected, null if nothing selected. */
    data class Page(val url: String, val title: String, val selection: String? = null)

    /** A message split apart: [page] is the page (null if not carried), [words] is what the user said this time (the original message if no page was carried). */
    data class Parsed(val page: Page?, val words: String)

    /** Note first, words after; when the words are empty there is only the note. */
    fun compose(page: Page, words: String): String {
        val lines = mutableListOf(HEADER)
        oneLine(page.title).takeWhole(MAX_TITLE).takeIf(String::isNotEmpty)?.let { lines += TITLE + it }
        lines += URL + oneLine(page.url).takeWhole(MAX_URL)
        clip(page.selection)?.let { sel ->
            lines += SELECTED
            sel.lines().forEach { lines += SELECTED_LINE + it }
        }
        lines += END
        val block = lines.joinToString("\n")
        val w = words.trim()
        return if (w.isEmpty()) block else "$block\n\n$w"
    }

    fun parse(text: String): Parsed {
        val lines = text.lines()
        if (lines.firstOrNull()?.trim() != HEADER) return Parsed(null, text)
        val end = lines.indexOfFirst { it.trim() == END }
        if (end < 0) return Parsed(null, text)
        var title = ""
        var url = ""
        val selected = mutableListOf<String>()
        var inSelection = false
        for (l in lines.subList(1, end)) {
            when {
                inSelection && l.startsWith(SELECTED_LINE.trimEnd()) -> selected += l.removePrefix(SELECTED_LINE.trimEnd()).removePrefix(" ")
                l.startsWith(TITLE) -> title = l.removePrefix(TITLE)
                l.startsWith(URL) -> url = l.removePrefix(URL)
                l.trim() == SELECTED -> inSelection = true
            }
        }
        val selection = selected.joinToString("\n").trim().ifEmpty { null }
        return Parsed(Page(url.trim(), title.trim(), selection), lines.drop(end + 1).joinToString("\n").trim())
    }

    /** The words with the page note removed; returned as is if no note was carried. */
    fun words(text: String): String = parse(text).words

    /** This message carries a page note. */
    fun has(text: String): Boolean = text.lineSequence().firstOrNull()?.trim() == HEADER

    /** Selected text: leading and trailing whitespace removed, trailing whitespace removed from each line, truncated with "…" beyond [MAX_SELECTION]; null when empty. The note's end line never appears in it. */
    fun clip(selection: String?): String? {
        val t = selection?.lines()?.joinToString("\n") { it.trimEnd() }?.trim()?.takeIf(String::isNotEmpty) ?: return null
        val cut = if (t.length <= MAX_SELECTION) t else t.takeWhole(MAX_SELECTION).trimEnd() + "…"
        return cut.replace(END, "[End]")
    }

    private fun oneLine(s: String) = s.replace(Regex("\\s+"), " ").trim()
}
