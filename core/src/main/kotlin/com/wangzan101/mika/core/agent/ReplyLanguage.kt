// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

import java.lang.Character.UnicodeScript

/**
 * Whether the final answer's language follows the user: counts letters by the writing system (Unicode script) they belong to, without looking at the model or a word list. Pure function.
 *
 * Scripts are grouped into language families: Han characters and kana are counted together; with enough kana (at least [KANA_SHARE] of the two) it is Japanese, otherwise Chinese; Hangul is Korean;
 * Latin, Cyrillic, Arabic and other scripts are each a family of their own. Digits, punctuation, whitespace and markdown symbols are not letters.
 *
 * Fairness across scripts: Chinese and Japanese do not split words with spaces, and one Han character (kana) is roughly one word, so they count by character; other scripts that split words with spaces count by word
 * (letters of the same script joined together are one word), not by letter, otherwise one English word would outweigh several Han characters. Latin and Cyrillic words without lowercase letters
 * (GB, OS, model number abbreviations) are mostly units and abbreviations and do not count.
 *
 * Parts of the answer that do not count: inside any kind of quotes (`「」『』“”""` `《》`), inside parentheses (`()` and `（）`), code in backticks, URLs, angle-bracket tags.
 * These are mostly copied or annotated original text, which should be kept anyway. Also, when a line (or a cell separated by `|` or `、`) holds only one run of characters of the same family,
 * no longer than [NAME_UNITS] units, it is treated as a name or label (an app name in a list, a cell in a table) and does not count either: an answer that only lists foreign names is not judged as having switched language.
 *
 * Judging a language switch requires all of: the user's message has at least [MIN_USER_UNITS] units, the remaining answer body has at least [MIN_ANSWER_UNITS] units,
 * the answer's largest family makes up at least [MISMATCH_SHARE], and it is not the largest family in the user's message.
 */
internal object ReplyLanguage {
    const val MIN_USER_UNITS = 3
    const val MIN_ANSWER_UNITS = 20
    const val MISMATCH_SHARE = 0.6
    const val NAME_UNITS = 6
    const val KANA_SHARE = 0.1

    /** Language family; [display] is the wording written for the model. */
    data class Family(val display: String)

    val CHINESE = Family("Chinese")
    val JAPANESE = Family("Japanese")
    val KOREAN = Family("Korean")

    /** The family of the answer [answer] and the family of the user's message [user]. */
    data class Mismatch(val answer: Family, val user: Family)

    /** Returns both families when the answer body is clearly not in the language of the user's message; otherwise (or when there is too little text to judge) null. */
    fun mismatch(user: String, answer: String): Mismatch? {
        val u = units(user, skipNames = false)
        val a = units(stripQuoted(answer), skipNames = true)
        val uTotal = u.values.sum()
        val aTotal = a.values.sum()
        if (uTotal < MIN_USER_UNITS || aTotal < MIN_ANSWER_UNITS) return null
        val userFamily = u.maxBy { it.value }.key
        val (answerFamily, count) = a.maxBy { it.value }
        if (count < aTotal * MISMATCH_SHARE || answerFamily == userFamily) return null
        return Mismatch(answerFamily, userFamily)
    }

    /** The number of units per family in [text] (see the class doc); with [skipNames], lines or cells holding only one short run are not counted. */
    fun units(text: String, skipNames: Boolean): Map<Family, Int> {
        val cells = text.split(CELL).map { cell -> runsOf(cell).filter { it.units > 0 } }
        val counted = (if (skipNames) cells.filterNot { it.size == 1 && it[0].units <= NAME_UNITS } else cells).flatten()
        val han = counted.filter { it.key == HAN }.sumOf { it.units }
        val kana = counted.filter { it.key == KANA }.sumOf { it.units }
        val cjk = if (kana > 0 && kana >= (han + kana) * KANA_SHARE) JAPANESE else CHINESE
        val out = LinkedHashMap<Family, Int>()
        for (r in counted) {
            val family = when (r.key) {
                HAN, KANA -> cjk
                UnicodeScript.HANGUL.name -> KOREAN
                else -> Family(r.key.lowercase().replaceFirstChar(Char::uppercaseChar) + " script")
            }
            out[family] = (out[family] ?: 0) + r.units
        }
        return out
    }

    /** Remove the content inside quotes, parentheses and backticks, plus URLs and tags, from the answer (parentheses can be nested; both inner and outer are removed). */
    fun stripQuoted(text: String): String {
        var s = FENCE.replace(text, " ")
        for (r in listOf(INLINE_CODE, URL, TAG, QUOTES)) s = r.replace(s, " ")
        while (true) {
            val next = PARENS.replace(s, " ")
            if (next == s) return s
            s = next
        }
    }

    /** A run of consecutive characters of the same script: [key] is the script (Han and kana recorded separately before merging), [units] is the number of units. */
    private data class Run(val key: String, var units: Int)

    /**
     * Cut a cell into runs: letters of the same script separated only by spaces, hyphens, apostrophes, combining marks (or letters that belong to no script) are one run.
     * Each Han character or kana is one unit; for other scripts each word is one unit, and Latin and Cyrillic words without lowercase letters do not count.
     */
    private fun runsOf(cell: String): List<Run> {
        val out = mutableListOf<Run>()
        var current: Run? = null
        val word = StringBuilder()
        fun endWord() {
            val r = current
            if (word.isNotEmpty() && r != null && countsAsWord(word)) r.units++
            word.clear()
        }
        var i = 0
        while (i < cell.length) {
            val cp = cell.codePointAt(i)
            i += Character.charCount(cp)
            val type = Character.getType(cp)
            if (type == Character.NON_SPACING_MARK.toInt() || type == Character.COMBINING_SPACING_MARK.toInt()) continue
            // Letters that belong to no script (the prolonged sound mark "ー" etc.) go with the characters around them and do not count on their own
            if (Character.isLetter(cp) && UnicodeScript.of(cp).let { it == UnicodeScript.COMMON || it == UnicodeScript.INHERITED }) continue
            if (Character.isLetter(cp)) {
                val key = keyOf(cp)
                if (current?.key != key) { endWord(); current = Run(key, 0).also { out += it } }
                if (key == HAN || key == KANA) current!!.units++ else word.appendCodePoint(cp)
            } else if (cp == ' '.code || cp == '-'.code || cp == '\''.code || cp == '’'.code) {
                endWord()
            } else {
                endWord()
                current = null
            }
        }
        endWord()
        return out
    }

    private fun countsAsWord(word: CharSequence): Boolean {
        val script = UnicodeScript.of(Character.codePointAt(word, 0))
        if (script != UnicodeScript.LATIN && script != UnicodeScript.CYRILLIC) return true
        return word.codePoints().anyMatch(Character::isLowerCase)
    }

    private fun keyOf(cp: Int): String = when (val s = UnicodeScript.of(cp)) {
        UnicodeScript.HAN -> HAN
        UnicodeScript.HIRAGANA, UnicodeScript.KATAKANA -> KANA
        else -> s.name
    }

    private const val HAN = "HAN"
    private const val KANA = "KANA"

    /** Lines, table cells, and parallel items separated by the enumeration comma are each a cell. */
    private val CELL = Regex("[\\n|、]")
    private val FENCE = Regex("```[\\s\\S]*?```")
    private val INLINE_CODE = Regex("`[^`\\n]*`")
    private val URL = Regex("(?i)\\b(?:https?://|www\\.)\\S+")
    private val TAG = Regex("<[^<>\\n]*>")
    private val QUOTES = Regex("「[^」\\n]*」|『[^』\\n]*』|“[^”\\n]*”|\"[^\"\\n]*\"|《[^》\\n]*》")
    /** Matches only the innermost pair of parentheses, removed repeatedly until none remain; half-width and full-width parentheses can be mixed in a pair. */
    private val PARENS = Regex("[(（][^()（）\\n]*[)）]")
}
