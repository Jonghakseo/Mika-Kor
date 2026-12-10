// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.browser

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Lends the page being viewed on the browser page to a task (the user asks Mika on this page): as soon as the user asks, first "promise to lend" it to that conversation ([offer]);
 * when that conversation's task starts it comes to take it ([claim]); once taken, this tab is the task's current web tab, and the task side connects ([bind]).
 * Only one loan at a time (there is only one visible page). Lifetime still belongs to the browser page:
 * - Task ends ([end]): it is given back, and the page stays in front of the user;
 * - The visible tab changes ([swapped], the page opened or closed a pop-up window): the loan switches to the visible one;
 * - The user closes the page ([closing]): the page is handed to the task to keep using (once the task accepts it, the browser page no longer destroys it); only if the task can't accept it does the browser page close it;
 * - The user touches the page ([touched]): the task is notified (and pauses accordingly).
 * For the task side see [Borrower]. [T] is the tab (WebTab in the UI), replaced by something else in tests. Call only on the main thread.
 */
class PageLoans<T : Any> {
    /** What the task side that borrowed the tab has to do. */
    interface Borrower<T : Any> {
        /** Use it as the current tab (borrow it in). Returns false when it can't be borrowed in. */
        fun take(tab: T): Boolean
        /** Give it back (no longer use it). */
        fun giveBack(tab: T)
        /** The borrowed one changed to [next]. */
        fun swap(prev: T, next: T)
        /** The user closed the page: accept [tab] as its own tab and keep using it; returns false when it can't accept it. */
        fun adopt(tab: T): Boolean
        /** The user touched this page themselves. */
        fun touched()
    }

    /** One loan: the task of run [runKey] in conversation [conversationId] is borrowing [tab]; [touches] is how many times the user touched it during the loan. */
    class Loan<T : Any> internal constructor(val conversationId: String, val runKey: String, tab: T) {
        var tab: T = tab
            internal set
        var touches: Int = 0
            internal set
        internal var borrower: Borrower<T>? = null
    }

    private var offered: String? = null
    private var loan: Loan<T>? = null

    private val _lentTo = MutableStateFlow<String?>(null)
    /** The conversation borrowing the page right now; null when not lent. */
    val lentTo: StateFlow<String?> = _lentTo.asStateFlow()

    /** The loan right now; null when none. */
    val current: Loan<T>? get() = loan

    /** The user asked on the page: promise to lend to the next task of conversation [conversationId] (replacing an earlier promise). */
    fun offer(conversationId: String) {
        offered = conversationId
    }

    /** The conversation that was promised and has not taken it yet. */
    val offeredTo: String? get() = offered

    /** The page is gone; the promise is void. */
    fun withdraw() {
        offered = null
    }

    /**
     * Called when task [runKey] of conversation [conversationId] starts: lends when it was promised to this conversation, there is a visible page [tab] right now, and it isn't lent to anyone else,
     * using up the promise; otherwise null.
     */
    fun claim(conversationId: String, runKey: String, tab: T?): Loan<T>? {
        if (offered != conversationId || tab == null || loan != null) return null
        offered = null
        return Loan(conversationId, runKey, tab).also {
            loan = it
            _lentTo.value = conversationId
        }
    }

    /**
     * The task side is ready: connect [borrower] and borrow the current tab into it. Returns false when the loan was already taken back (the page closed before this) or can't be borrowed in;
     * a loan that can't be borrowed in is voided.
     */
    fun bind(l: Loan<T>, borrower: Borrower<T>): Boolean {
        if (loan !== l) return false
        if (!borrower.take(l.tab)) {
            clear()
            return false
        }
        l.borrower = borrower
        return true
    }

    /** Task [runKey] ended: the loan comes back. Leaves it alone if it isn't that task's loan. */
    fun end(runKey: String) {
        val l = loan?.takeIf { it.runKey == runKey } ?: return
        clear()
        l.borrower?.giveBack(l.tab)
    }

    /** The visible tab changed from [prev] to [next]: when the loan is [prev], it switches along. */
    fun swapped(prev: T, next: T) {
        val l = loan?.takeIf { it.tab == prev } ?: return
        l.tab = next
        l.borrower?.swap(prev, next)
    }

    /**
     * The browser page is about to close tab [tab]: returns true when the task borrowing it accepted it (the caller then neither destroys nor manages it), otherwise false.
     * Whether accepted or not, this loan is over; a promise not yet taken is voided too.
     */
    fun closing(tab: T): Boolean {
        offered = null
        val l = loan?.takeIf { it.tab == tab } ?: return false
        clear()
        val b = l.borrower ?: return false
        if (b.adopt(tab)) return true
        b.giveBack(tab)
        return false
    }

    /** The user touched the visible tab [tab] themselves: the task borrowing it is notified. */
    fun touched(tab: T) {
        val l = loan?.takeIf { it.tab == tab } ?: return
        l.touches++
        l.borrower?.touched()
    }

    private fun clear() {
        loan = null
        _lentTo.value = null
    }
}
