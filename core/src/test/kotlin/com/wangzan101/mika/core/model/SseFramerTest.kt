// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class SseFramerTest {
    private fun frame(body: String): List<String> {
        val framer = SseFramer()
        val out = body.lineSequence().mapNotNull { framer.feed(it) }.toMutableList()
        framer.flush()?.let { out += it }
        return out
    }

    /** An event with blank data carries no content, so the framing layer does not hand it out; both streaming reads and whole SSE replies pass through here. */
    @Test fun blankDataEventsAreNotEmitted() {
        val body = "data: a\n\ndata:\n\ndata: \n\ndata:\ndata:\n\nevent: ping\ndata:  \n\ndata: b\n\ndata:"
        assertEquals(listOf("a", "b"), frame(body))
    }

    @Test fun multiLineDataIsJoinedAndKept() {
        assertEquals(listOf("x\ny", "[DONE]"), frame("data: x\ndata: y\n\n: keep-alive\n\ndata: [DONE]\n\n"))
    }
}
