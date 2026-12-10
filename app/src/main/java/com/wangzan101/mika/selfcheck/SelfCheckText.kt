// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.selfcheck

import java.util.Locale

/**
 * How the self-check compares text when recognizing text on the self-check page. Text from screen reading isn't always identical to what the page shows: by default the system theme shows buttons in all caps,
 * so screen reading sees uppercase; whitespace may also have one extra or one fewer, or be replaced by a non-breaking space. So both sides are normalized before comparing:
 * leading and trailing whitespace trimmed, inner whitespace collapsed into one ordinary space, case ignored.
 */
internal object SelfCheckText {
    private val SPACES = Regex("[\\s\\p{Z}]+")

    /**
     * Turn any decimal digit variant into ASCII digits: Arabic-Indic digits (٠-٩), extended Arabic-Indic digits (۰-۹), full-width digits, etc.
     * In languages such as Arabic, screen reading reports digits in the local script, while the page template and code elsewhere work with ASCII digits, so without normalizing they don't match.
     */
    fun digitsToAscii(s: String): String = buildString(s.length) {
        for (c in s) {
            val d = Character.digit(c, 10)
            append(if (d >= 0) ('0' + d) else c)
        }
    }

    fun normalize(s: String): String = digitsToAscii(s).replace(SPACES, " ").trim().uppercase(Locale.ROOT).lowercase(Locale.ROOT)

    fun same(a: String, b: String): Boolean = normalize(a) == normalize(b)

    fun contains(text: String, part: String): Boolean = normalize(text).contains(normalize(part))

    /**
     * Text with one number ("Taps: %d", "Tick %d", "Row %d"). [template] is the whole sentence with the number replaced by [sentinel];
     * when recognizing, the two parts before and after the number are compared the way described above, and only digits may be in between.
     */
    class Numbered(template: String, sentinel: String) {
        private val parts = normalize(template).split(normalize(sentinel))

        fun matches(s: String): Boolean {
            if (parts.size != 2) return false
            val (head, tail) = parts
            val n = normalize(s)
            if (n.length <= head.length + tail.length || !n.startsWith(head) || !n.endsWith(tail)) return false
            return n.substring(head.length, n.length - tail.length).all(Char::isDigit)
        }
    }
}
