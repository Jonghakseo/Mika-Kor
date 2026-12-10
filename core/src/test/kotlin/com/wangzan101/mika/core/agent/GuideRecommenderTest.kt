// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.learn.knowledge.GuideInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class GuideRecommenderTest {
    /** Each skill's description in the index is first cut to 199 units: when the cut falls inside an emoji it steps back one, so it never ends with half a surrogate pair. */
    @Test fun anIndexedDescriptionIsNotCutInsideAnEmoji() {
        val long = GuideInfo("skill", "s", "S", "d".repeat(198) + "🎉还有", emptyList(), emptyList(), emptyList())
        assertEquals("- skill:s(S):" + "d".repeat(198) + "…", GuideRecommender.skillLines(listOf(long), budget = 10_000))
    }
}
