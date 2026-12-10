// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PageLoansTest {
    /** The task side: records what it did; [accept]/[adopts] decide whether it can borrow and whether it takes it. */
    private class Task(var accept: Boolean = true, var adopts: Boolean = true) : PageLoans.Borrower<String> {
        val log = mutableListOf<String>()
        override fun take(tab: String) = accept.also { log += "take $tab" }
        override fun giveBack(tab: String) { log += "give $tab" }
        override fun swap(prev: String, next: String) { log += "swap $prev>$next" }
        override fun adopt(tab: String) = adopts.also { log += "adopt $tab" }
        override fun touched() { log += "touch" }
    }

    @Test fun offeredPageGoesToThatConversationsTaskOnly() {
        val loans = PageLoans<String>()
        assertNull(loans.claim("c1", "r1", "tab"))
        loans.offer("c1")
        assertNull(loans.claim("c2", "r2", "tab"))
        assertNull(loans.claim("c1", "r1", null))
        val l = loans.claim("c1", "r1", "tab")!!
        assertEquals("c1", loans.lentTo.value)
        assertNull(loans.offeredTo)
        // Already lent out: neither another task nor the same conversation can borrow it again (the offer is used up)
        loans.offer("c1")
        assertNull(loans.claim("c1", "r3", "tab"))
        val t = Task()
        assertTrue(loans.bind(l, t))
        assertEquals(listOf("take tab"), t.log)
    }

    @Test fun taskEndReturnsThePage() {
        val loans = PageLoans<String>()
        loans.offer("c1")
        val l = loans.claim("c1", "r1", "tab")!!
        val t = Task()
        loans.bind(l, t)
        loans.end("other")
        assertSame(l, loans.current)
        loans.end("r1")
        assertNull(loans.current)
        assertNull(loans.lentTo.value)
        assertEquals(listOf("take tab", "give tab"), t.log)
        // After it is returned, touching or closing the page has nothing to do with the task
        loans.touched("tab")
        assertFalse(loans.closing("tab"))
        assertEquals(2, t.log.size)
    }

    @Test fun loanFollowsTheVisibleTabAndCountsTouches() {
        val loans = PageLoans<String>()
        loans.offer("c1")
        val l = loans.claim("c1", "r1", "page")!!
        val t = Task()
        loans.bind(l, t)
        loans.swapped("page", "popup")
        assertEquals("popup", l.tab)
        loans.touched("page")
        loans.touched("popup")
        loans.touched("popup")
        assertEquals(2, l.touches)
        loans.swapped("other", "x")
        assertEquals(listOf("take page", "swap page>popup", "touch", "touch"), t.log)
    }

    @Test fun closingHandsThePageToTheTaskOrLetsTheBrowserDestroyIt() {
        val loans = PageLoans<String>()
        loans.offer("c1")
        val kept = Task(adopts = true)
        loans.bind(loans.claim("c1", "r1", "tab")!!, kept)
        assertTrue(loans.closing("tab"))
        assertNull(loans.current)
        assertEquals(listOf("take tab", "adopt tab"), kept.log)

        loans.offer("c2")
        val refused = Task(adopts = false)
        loans.bind(loans.claim("c2", "r2", "tab2")!!, refused)
        assertFalse(loans.closing("tab2"))
        assertEquals(listOf("take tab2", "adopt tab2", "give tab2"), refused.log)
    }

    @Test fun closingBeforeTheTaskIsReadyCancelsTheLoan() {
        val loans = PageLoans<String>()
        loans.offer("c1")
        val l = loans.claim("c1", "r1", "tab")!!
        // The page was closed before the task picked it up: the browser page closes it itself
        assertFalse(loans.closing("tab"))
        val t = Task()
        assertFalse(loans.bind(l, t))
        assertEquals(emptyList<String>(), t.log)
        // Page closed after the offer but before it was taken: the offer is void
        loans.offer("c2")
        loans.closing("other")
        assertNull(loans.claim("c2", "r2", "tab"))
    }

    @Test fun refusedTakeEndsTheLoan() {
        val loans = PageLoans<String>()
        loans.offer("c1")
        val l = loans.claim("c1", "r1", "tab")!!
        assertFalse(loans.bind(l, Task(accept = false)))
        assertNull(loans.current)
        assertNull(loans.lentTo.value)
    }
}
