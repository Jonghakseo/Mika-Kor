// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.agent

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Q3+Q4 prototype validation: in-place loops and failure semantics.
 */
class EachRunnerTest {

    private fun el(ref: String, role: String, name: String): JsonObject = buildJsonObject {
        put("ref", JsonPrimitive(ref))
        put("role", JsonPrimitive(role))
        put("name", JsonPrimitive(name))
    }

    /** Q3: an in-place loop (each item done is removed in place, the list shifts up) is no different to the runner than "open -> back"; contentKey dedupes as usual. */
    @Test
    fun inPlaceRemovalDedupsWhenItemsShiftUp() = runBlocking {
        val list = mutableListOf("A", "B", "C")
        val runner = EachRunner("ViewGroup", null, EachRunner.OnError.Stop)
        val processed = mutableListOf<String>()

        val summary = runner.run(
            read = { list.mapIndexed { i, n -> el("@e$i", "ViewGroup", n) } },
            scroll = { /* An in-place loop has no scrolling */ },
            doItem = { item -> processed += item.name; list.remove(item.name); true },
        )

        assertEquals(listOf("A", "B", "C"), processed)  // Each item exactly once, even though the list shifts up item by item
        assertEquals(3, summary.done)
        assertEquals(0, summary.failed)
        assertNull(summary.stoppedAt)
    }

    /** Q4 Stop (safe default): stop at the first failure; the failed item is not recorded as done (left to the caller to decide on a retry), and later ones are not done. */
    @Test
    fun stopHaltsAtFirstFailure() = runBlocking {
        val items = listOf("A", "B", "C", "D", "E")
        val runner = EachRunner("ViewGroup", null, EachRunner.OnError.Stop)
        val summary = runner.run(
            read = { items.mapIndexed { i, n -> el("@e$i", "ViewGroup", n) } },
            scroll = { },
            doItem = { it.name != "B" },   // B fails
        )
        assertEquals(1, summary.done)                    // Only A
        assertEquals(1, summary.failed)                  // B
        assertEquals("ViewGroup|B", summary.stoppedAt)   // Stopped at B
        assertEquals(listOf("ViewGroup|A", "ViewGroup|B"), summary.perItem.map { it.contentKey })
    }

    /** Q4 Skip: failures are also recorded as done and later items continue; delivery-type work where "one failure doesn't block the whole screen" uses this. */
    @Test
    fun skipContinuesPastFailure() = runBlocking {
        val items = listOf("A", "B", "C", "D", "E")
        val runner = EachRunner("ViewGroup", null, EachRunner.OnError.Skip)
        val summary = runner.run(
            read = { items.mapIndexed { i, n -> el("@e$i", "ViewGroup", n) } },
            scroll = { },
            doItem = { it.name != "B" },
        )
        assertEquals(4, summary.done)                    // A,C,D,E
        assertEquals(1, summary.failed)                  // B
        assertNull(summary.stoppedAt)                    // Ran to the end, didn't stop
        assertEquals(5, summary.perItem.size)
        assertEquals(
            listOf(true, false, true, true, true),
            summary.perItem.map { it.ok },
        )
    }
}
