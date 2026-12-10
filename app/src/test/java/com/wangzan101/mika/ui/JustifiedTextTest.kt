// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** Chinese justification spreads spacing only between characters; [cjkGapRanges] decides "where it may spread". */
class JustifiedTextTest {
    private fun ranges(text: String) = cjkGapRanges(text, 0, text.length)

    @Test
    fun gapsBetweenHanCharacters() {
        // Four characters have 3 adjacent character pairs
        assertEquals(listOf(0..0, 1..1, 2..2), ranges("中文字数"))
    }

    @Test
    fun noGapsAroundPunctuation() {
        // No spreading on either side of "，": Chinese punctuation has a built-in full-width gap, and stretching it further makes the text fall apart
        assertEquals(listOf(0..0), ranges("中文，字"))
    }

    @Test
    fun noGapsAroundLatinAndDigits() {
        assertEquals(emptyList<IntRange>(), ranges("App123"))
        // No spreading where a Chinese character meets English either, let alone inside an English word
        assertEquals(emptyList<IntRange>(), ranges("读PDF"))
        assertEquals(listOf(1..1), ranges("a中文b"))
    }

    @Test
    fun kanaCounted() {
        assertEquals(listOf(0..0, 1..1, 2..2), ranges("かなカナ"))
    }

    @Test
    fun surrogatePairsStayWhole() {
        // Extension B characters are surrogate pairs; a range must not split them
        val text = "𠀀𠀁" // 𠀀𠀁
        assertEquals(listOf(0..1), ranges(text))
    }

    @Test
    fun clampedToLineWindow() {
        val text = "一二三四五"
        assertEquals(listOf(1..1, 2..2), cjkGapRanges(text, 1, 4))
    }
}
