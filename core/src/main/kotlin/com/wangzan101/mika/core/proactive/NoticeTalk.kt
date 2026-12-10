// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.proactive

/**
 * The message Mika writes into the conversation when the user opens a notice hint: lists the few notifications judged worth a look. Pure function, no model call; the fixed phrases ([Copy]) are given by the app in the UI language.
 *
 * The message is shown as Markdown (on both the chat screen and the floating window). The words in notifications were written by others: they are always cleaned and shortened first ([NoticeFilter.clean]),
 * then the Markdown-significant characters are escaped ([plain]), and the text is put inside quotes, not at the start of a line: links, images, headings and lists written in a notification are just text,
 * can't be clicked and don't format anything. How it is treated when handed to the model is not handled here (see [com.wangzan101.mika.core.agent.NoticeTurn]).
 */
object NoticeTalk {
    /** At most how many items are listed in one message (newest first); for the rest only how many more there are is said. */
    const val ITEMS_MAX = 6
    const val APP_MAX = 40
    const val TITLE_MAX = 60
    const val TEXT_MAX = 200
    const val REASON_MAX = 80

    /**
     * [app] is the app name read from the system by package name, [time] is the time as the app formatted it; [title] (the conversation's name) and [text] (the message, including who said it in a group)
     * come from the notification, [reason] is the reason the model wrote.
     */
    data class Item(val app: String, val time: String, val title: String, val text: String, val reason: String)

    /** The fixed phrases: the opening ([intro], the parameter is the number listed), the reason line ([reason], the parameter is the reason), the unlisted ones ([more], the parameter is the count), and the closing. */
    class Copy(val intro: (Int) -> String, val reason: (String) -> String, val more: (Int) -> String, val outro: String)

    /**
     * The written message, and how many items it actually lists ([shown]: the first few of those passed in). Only listed ones may be recorded as seen:
     * unlisted ones have to stay, and are listed the next time a hint is opened. The count is given here where the message is written, so the caller does not have to work it out again.
     */
    class Composed(val text: String, val shown: Int)

    /** [items] newest first; lists the first [ITEMS_MAX]; returns null when empty (nothing to say). */
    fun compose(items: List<Item>, copy: Copy): Composed? {
        if (items.isEmpty()) return null
        val shown = items.take(ITEMS_MAX)
        val text = buildString {
            append(copy.intro(shown.size))
            shown.forEachIndexed { i, it ->
                append("\n\n")
                // First line: which app, which conversation (the notification title: a person, a group, or something like "到账通知" (payment received)), and the time
                val title = field(it.title, TITLE_MAX)
                append("**").append(i + 1).append(". ").append(field(it.app, APP_MAX))
                if (title.isNotEmpty()) append(" · ").append(title)
                if (it.time.isNotBlank()) append(" · ").append(field(it.time, APP_MAX))
                append("**")
                // Second line: the message (in a group, including who said it)
                val text = field(it.text, TEXT_MAX)
                if (text.isNotEmpty()) append('\n').append('“').append(text).append('”')
                val reason = field(it.reason, REASON_MAX)
                if (reason.isNotEmpty()) append('\n').append(copy.reason(reason))
            }
            if (items.size > shown.size) append("\n\n").append(copy.more(items.size - shown.size))
            append("\n\n").append(copy.outro)
        }
        return Composed(text, shown.size)
    }

    private fun field(s: String, max: Int): String = plain(NoticeFilter.clean(s, max))

    // Characters that take effect in Markdown (CommonMark plus tables and strikethrough): with a backslash in front they are just text
    private const val SPECIAL = "\\`*_[]<>&~#|"

    /** Escapes the Markdown-significant characters in [s]; [s] should already be a single line (cleaned). */
    fun plain(s: String): String = buildString(s.length + 8) {
        for (ch in s) {
            if (ch in SPECIAL) append('\\')
            append(ch)
        }
    }
}
