// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.assembly

import com.wangzan101.mika.core.frontdesk.DeskTools
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeskToolIndexTest {
    private val tools = allTools()
    private val index = DeskToolIndex.text

    private fun line(name: String): String? =
        index.lines().firstOrNull { it == "- $name" || it.startsWith("- $name — ") }

    /** Every tool on the task side is in the index, not one more, not one less: adding, removing or renaming tools needs no manual copying. */
    @Test fun listsEveryTaskToolExactlyOnce() {
        for (tool in tools) {
            val lines = index.lines().filter { it == "- ${tool.name}" || it.startsWith("- ${tool.name} — ") }
            assertEquals("${tool.name} should be listed once", 1, lines.size)
        }
        val listed = index.lines().filter { it.startsWith("- ") }.map { it.removePrefix("- ").substringBefore(" — ") }
        assertEquals(tools.map { it.name }.toSet(), listed.toSet())
        assertEquals("no tool listed twice", listed.size, listed.distinct().size)
    }

    /** The grouping matches the order sent to the model: core general tools first, then by the order in which each capability first appears. */
    @Test fun groupsFollowTheOrderTheToolsAreRegisteredIn() {
        val firstSeen = LinkedHashMap<String?, Int>()
        tools.forEachIndexed { i, tool -> firstSeen.getOrPut(tool.capability) { i } }
        val headings = index.lines().filter { it.isNotBlank() && !it.startsWith("- ") && it != INDEX_HEADING }
            .map { it.removeSuffix(":") }
        assertEquals(firstSeen.keys.map { DeskToolIndex.label(it) }, headings)
    }

    /** Every capability has a readable label; when a new capability has no label yet, this points it out (instead of quietly writing just an id). */
    @Test fun everyCapabilityHasALabel() {
        val capabilities = tools.map { it.capability }.toSet()
        assertEquals(capabilities, DeskToolIndex.knownCapabilities())
        for (capability in capabilities) assertFalse(capability ?: "general", DeskToolIndex.label(capability) == capability)
    }

    /** Entry tools (calling one brings out the whole group) carry a short description, the same entry description the task side sees while this group is folded. */
    @Test fun entryToolsCarryTheirShortDescription() {
        assertTrue(line("phone_launch_app")!!.contains("Open an installed app on the phone's virtual display"))
        assertTrue(line("run_command")!!.contains("Run a shell command in the Linux sandbox"))
        assertTrue(line("web_read_page")!!.contains("Read a web page in the built-in browser"))
        assertTrue(line("audio_generate")!!.contains("Turn a script into a speech file"))
        assertTrue(line("phone_data_read")!!.contains("Read the phone's SMS"))
    }

    /** Other tools are listed by name only: all descriptions would take three to four thousand tokens, not worth carrying on every front desk request. */
    @Test fun otherToolsAreListedByNamesOnly() {
        for (name in listOf("phone_tap", "phone_observe", "web_tap", "read_file", "memory_save", "image_save", "phone_call_dial")) {
            assertEquals("$name should have no description", "- $name", line(name))
        }
    }

    /** The index only covers the task side; the front desk's own tools aren't in it (it only has the few for talking and dispatching). */
    @Test fun theDeskOwnToolsAreNotInTheIndex() {
        for (name in listOf(DeskTools.DISPATCH, DeskTools.ADD, DeskTools.ANSWER, DeskTools.CANCEL, DeskTools.READ_RESULT, DeskTools.ASK_OWNER)) {
            assertFalse("$name is a desk tool, not a task tool", index.contains(name))
        }
    }

    /** The same tool table produces the same text every time (stable cache prefix), and it is obvious at a glance that it is knowledge, not tools that can be called. */
    @Test fun theIndexIsStableAndReadOnlyKnowledge() {
        assertEquals(index, DeskToolIndex.render(tools))
        assertEquals(index, DeskToolIndex.text)
        assertTrue(index, index.startsWith("Work tools"))
        assertTrue(index.contains("you cannot call them yourself"))
    }

    /** One index is at most two to three thousand tokens: it is now over five thousand characters; once it grows past twelve thousand characters (about three thousand tokens) it is time to rethink. */
    @Test fun theIndexStaysCompact() {
        assertTrue("index grew to ${index.length} chars", index.length <= 12_000)
        for (line in index.lines()) assertTrue("line too long: $line", line.length <= 320)
    }

    private companion object {
        const val INDEX_HEADING = "Work tools (what a task you dispatch can use; you cannot call them yourself):"
    }
}
