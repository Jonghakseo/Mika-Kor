// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.memory

import com.wangzan101.mika.core.miniapp.PageValues
import java.text.Normalizer

/**
 * A uniform way of writing numbers, shared by memory checks and skill redaction: full-width to half-width; runs of 3 or more Chinese numerals are converted digit by digit to Arabic numerals
 * ("十百千" are dropped: both sides use the same conversion, so comparison is consistent), and spaces, hyphens, dots and commas between digits are removed
 * ("138 0013 8000", "1,234", "一三八零零一三八零零零" all become one run of digits).
 * Decimal digits of every script are first normalized to ASCII, so that digits on Arabic or Persian UIs and Latin digits count as the same value.
 */
internal object NumberText {
    private val CN_DIGIT = mapOf('零' to '0', '〇' to '0', '一' to '1', '二' to '2', '三' to '3', '四' to '4',
        '五' to '5', '六' to '6', '七' to '7', '八' to '8', '九' to '9')
    val CN_RUN = Regex("[零〇一二三四五六七八九十百千]{3,}")
    private val SEPARATED = Regex("\\d(?:[\\s\\-.,]*\\d)+")
    private const val MIN_SEPARATED = 3

    /**
     * The markers of mini app page values (see [PageValues]) do not block digits: search in the plain text, replace in the marked text, so page values stay marked when the replaced text still goes to the model
     * (NFKC does not touch these two format characters).
     */
    fun collapse(s: String): String {
        val t = PageValues.replace(asciiDigits(Normalizer.normalize(s, Normalizer.Form.NFKC)), CN_RUN) { m ->
            m.value.mapNotNull { CN_DIGIT[it] }.joinToString("").ifEmpty { m.value }
        }
        return PageValues.replace(t, SEPARATED) { m ->
            val digits = m.value.filter(Char::isDigit)
            if (digits.length >= MIN_SEPARATED) digits else m.value
        }
    }

    /** NFKC only handles full-width; other decimal digits (Nd) such as Arabic-Indic and Persian must also map to ASCII, otherwise \d in [SEPARATED] does not recognize them. */
    private fun asciiDigits(s: String): String = buildString(s.length) {
        for (c in s) {
            append(if (Character.getType(c) == Character.DECIMAL_DIGIT_NUMBER.toInt()) '0' + Character.digit(c, 10) else c)
        }
    }
}
