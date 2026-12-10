// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.frontdesk

/**
 * Checking of the user's own words (words) in front desk tools, provided by the entry point (chat screen, call). The span the front desk gives is only used for checking: whichever sentence the user actually said contains it,
 * the whole of that sentence is what goes to the background. Picking a fragment can't change what the user meant ("不要删除那些照片" (don't delete those photos) picked down to "删除那些照片" (delete those photos) still hands over the whole sentence).
 * One message can do several things: each carries the whole sentence, and which part each one does is explained by the front desk's title and note.
 * "Which sentence contains it" is always judged with [matches]: rewording by the front desk when restating (how numbers are written, a few words left out, punctuation, language variants) is accepted too.
 */
interface DeskWords {
    /** Which sentence the user said (this turn or earlier) contains [fragment], returned whole; null if none matches. Used for dispatch, steer and answer. */
    fun said(fragment: String): String?

    /** Only accepts what the user said this turn: returns the whole sentence when [fragment] is in this turn's words, otherwise null. Used for cancel: stopping a task has to be what the user wants right now. */
    fun saidNow(fragment: String): String?

    companion object {
        /** This turn was not started by the user (the front desk is giving a report): accepts nothing, and the user's earlier words can't be used to dispatch, steer, answer or cancel. */
        val None: DeskWords = object : DeskWords {
            override fun said(fragment: String): String? = null
            override fun saidNow(fragment: String): String? = null
        }

        /** At least this share of adjacent character pairs in the restatement must appear in the user's sentence for it to count as that sentence. */
        const val MIN_SHARED = 0.6

        /**
         * Whether the [fragment] the front desk gave restates the user's [sentence]: both are [normalize]d first, and a substring counts right away; otherwise, look at what share of the adjacent character pairs in the restatement
         * (character bigrams) appear in the original sentence; at least [MIN_SHARED] counts.
         * The front desk (especially a realtime voice model) hears the voice, not the transcript, so when it restates, different number forms, dropped words and small word-order changes are common;
         * if it adds long stretches the original does not have, or talks about something else entirely, the share does not get high enough.
         */
        fun matches(sentence: String, fragment: String): Boolean {
            val f = normalize(fragment)
            val s = normalize(sentence)
            if (f.isEmpty() || s.isEmpty()) return false
            if (f in s) return true
            if (f.length < 2 || s.length < 2) return false
            val grams = s.windowed(2).toHashSet()
            val asked = f.windowed(2)
            return asked.count { it in grams } >= asked.size * MIN_SHARED
        }

        /**
         * Normalization for checking: all lowercase, only letters and digits kept (including CJK ideographs), and numbers in every form unified into Arabic digits
         * (full-width digits, Chinese numerals "七" (7), "十二" (12), "两" (2), "一百零五" (105)).
         */
        fun normalize(text: String): String {
            val out = StringBuilder(text.length)
            val run = StringBuilder()
            fun flush() {
                if (run.isNotEmpty()) out.append(chineseNumber(run))
                run.setLength(0)
            }
            for (c in text.lowercase()) {
                when {
                    c in CN_DIGITS || c in CN_UNITS -> run.append(c)
                    c.isDigit() -> { flush(); out.append('0' + c.digitToInt()) }
                    c.isLetterOrDigit() -> { flush(); out.append(c) }
                    else -> flush()
                }
            }
            flush()
            return out.toString()
        }

        private const val CN_DIGITS = "零〇一二两三四五六七八九"
        private const val CN_UNITS = "十百千万亿"

        private fun cnDigit(c: Char): Int = when (c) {
            '零', '〇' -> 0
            '两' -> 2
            else -> "一二三四五六七八九".indexOf(c) + 1
        }

        /** A run of consecutive Chinese numeral characters: without units, converted digit by digit ("二零二六" → 2026); with units, computed by place value ("一百零五" → 105). */
        private fun chineseNumber(run: CharSequence): String {
            if (run.none { it in CN_UNITS }) return run.map { cnDigit(it) }.joinToString("")
            // A single large unit on its own (the "万" in "万一") is not a number and is left as is
            if (run.length == 1 && run[0] != '十') return run.toString()
            var total = 0L
            var section = 0L
            var number = 0L
            for (c in run) {
                when (c) {
                    '十' -> { section += (if (number == 0L) 1 else number) * 10; number = 0 }
                    '百' -> { section += number * 100; number = 0 }
                    '千' -> { section += number * 1000; number = 0 }
                    '万' -> { total += (section + number) * 10_000; section = 0; number = 0 }
                    '亿' -> { total = (total + section + number) * 100_000_000; section = 0; number = 0 }
                    else -> number = cnDigit(c).toLong()
                }
            }
            return (total + section + number).toString()
        }
    }
}
