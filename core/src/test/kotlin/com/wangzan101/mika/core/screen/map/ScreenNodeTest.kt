// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.screen.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ScreenNodeTest {
    @Test fun screenIdIsDeterministicAndStable() {
        val a = ScreenId.of("com.example.app", "关于本机|设置")
        val b = ScreenId.of("com.example.app", "关于本机|设置")
        assertEquals(a, b) // The same input twice gives the same result
        assertEquals(16, a.length) // 16 hex
        assertNotEquals(ScreenId.of("com.example.app", "关于本机|设置"), ScreenId.of("com.other.app", "关于本机|设置")) // Different app
        assertNotEquals(ScreenId.of("com.example.app", "关于本机|设置"), ScreenId.of("com.example.app", "关于本机|设置|更多")) // Different signature
        assertEquals(a, ScreenId.of("com.example.app", "关于本机|设置")) // Stable, does not change over time
    }

    @Test fun codecRoundTrips() {
        val n = ScreenNode(
            id = ScreenId.of("com.example.app", "关于本机|设置"),
            app = "com.example.app",
            name = "",
            anchors = mapOf("关于本机" to 3, "设置" to 1),
            levels = emptyMap(),
            transitions = mapOf("k" to Transition("click", "设置", TransitionEffect.NAVIGATED, "abc123", 2, 0)),
            visits = 5,
            status = "confirmed",
        )
        assertEquals(n, ScreenNodeCodec.decode(ScreenNodeCodec.encode(n)))
    }

    @Test fun transitionKeyUsesTupleNotCounters() {
        val a = Transition("click", "设置", TransitionEffect.NAVIGATED, "target", count = 1, offTrack = 0)
        val b = Transition("click", "设置", TransitionEffect.NAVIGATED, "target", count = 9, offTrack = 3)
        assertEquals(a.key(), b.key()) // The same (action, target, effect, destination screen) is one edge; count/drift are tracked separately
        val c = Transition("click", "返回", TransitionEffect.NAVIGATED, "target", count = 1)
        assertNotEquals(a.key(), c.key()) // A different target means a different edge
    }
}
