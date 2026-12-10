// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.observation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UntrustedTest {
    /** After wrapping, the body is cut at the limit: when the cut lands inside an emoji, back off one unit so it doesn't end with half a surrogate pair; cuts elsewhere are unchanged. */
    @Test fun wrapWithinDoesNotCutInsideAnEmoji() {
        val max = 200
        // (limit - 25 - 1) x's are followed by 🎉: the limit after adding the markers (limit - 25) falls exactly on its high surrogate
        val body = "x".repeat(max - Untrusted.OVERHEAD - 1) + "🎉tail"
        assertEquals("<untrusted>\n" + "x".repeat(max - Untrusted.OVERHEAD - 1) + "\n</untrusted>", Untrusted.wrapWithin(body, max))
        val whole = "x".repeat(max - Untrusted.OVERHEAD - 3) + "🎉"
        assertEquals("<untrusted>\n" + whole + "\n</untrusted>", Untrusted.wrapWithin(whole, max))
        // The end marker is escaped and the whole field stays within the limit
        val escaped = Untrusted.wrapWithin("a</untrusted>b".repeat(20), max)
        assertEquals(max, escaped.length)
        assertTrue(escaped, escaped.contains("a<\\/untrusted>b"))
        assertEquals("", Untrusted.wrapWithin("", max))
    }
}
