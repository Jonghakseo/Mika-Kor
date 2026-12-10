// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DrawerScrollTest {
    private fun row(id: String) = DrawerConversation(
        id = id,
        title = "对话 $id",
        subtitle = "",
        running = false,
        current = false,
        enabled = true,
    )

    @Test
    fun normalFirstKeyFollowsSectionOrder() {
        val empty = DrawerSections(emptyList(), emptyList())
        assertEquals(DRAWER_END_KEY, drawerNormalFirstKey(empty, showProjectsSection = false))
        assertEquals("archive-entry", drawerNormalFirstKey(empty, showProjectsSection = false, hasArchiveEntry = true))
        assertEquals("h-recent", drawerNormalFirstKey(DrawerSections(emptyList(), listOf(row("c1"))), showProjectsSection = false))
        assertEquals("h-pinned", drawerNormalFirstKey(DrawerSections(emptyList(), listOf(row("c1")), pinned = listOf(row("p1"))), showProjectsSection = false))
        assertEquals("h-projects", drawerNormalFirstKey(DrawerSections(emptyList(), listOf(row("c1")), pinned = listOf(row("p1"))), showProjectsSection = true))
        assertEquals("h-running", drawerNormalFirstKey(DrawerSections(listOf(row("r1")), listOf(row("c1"))), showProjectsSection = true))
    }

    @Test
    fun initialCompositionAndUnchangedHeaderNeverResetScroll() {
        assertFalse(shouldResetDrawerScrollToTop(null, "h-projects", "c-18", 42))
        assertFalse(shouldResetDrawerScrollToTop(null, "h-recent", "c-18", 42))
        assertFalse(shouldResetDrawerScrollToTop("h-projects", "h-projects", "h-projects", 0))
        assertFalse(shouldResetDrawerScrollToTop("h-projects", "h-projects", "c-18", 42))
    }

    @Test
    fun firstLoadFromEmptyResetsToTop() {
        assertTrue(shouldResetDrawerScrollToTop(DRAWER_END_KEY, "h-recent", DRAWER_END_KEY, 0))
        assertTrue(shouldResetDrawerScrollToTop(DRAWER_END_KEY, "h-pinned", null, 0))
        assertTrue(shouldResetDrawerScrollToTop(DRAWER_END_KEY, "h-running", DRAWER_END_KEY, 0))
        assertTrue(shouldResetDrawerScrollToTop(DRAWER_END_KEY, "archive-entry", DRAWER_END_KEY, 0))
    }

    @Test
    fun prependedSectionResetsOnlyWhenAlreadyAtTop() {
        assertTrue(shouldResetDrawerScrollToTop("h-projects", "h-running", "h-projects", 0))
        assertTrue(shouldResetDrawerScrollToTop("h-recent", "h-pinned", "h-recent", 0))
        // The user has already scrolled down (the first item is not the old section header, or it has an offset): a new section inserted above does not disturb the current reading position
        assertFalse(shouldResetDrawerScrollToTop("h-projects", "h-running", "c-18", 0))
        assertFalse(shouldResetDrawerScrollToTop("h-projects", "h-running", "c-18", 24))
        assertFalse(shouldResetDrawerScrollToTop("h-projects", "h-running", "h-projects", 12))
    }
}
