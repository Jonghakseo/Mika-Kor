// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.browser

import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.task.TaskGate
import com.wangzan101.mika.task.TaskService.Companion.isActive

/** What the bottom of the browser page shows right now: the usual input bar, a half-screen conversation panel, or a collapsed small card. */
enum class PageAskMode { Bar, Panel, Card }

/**
 * How the Ask Mika area on the browser page is shown (pure logic). [state] is the state of the current task in this page's conversation (null when none),
 * [open] means the panel is open (opened when the user asks, taps the small card, or Mika needs your reply; collapsed when the user collapses it or when you act on the page).
 * - When the panel is open, it is the panel;
 * - Collapsed while the task is not over: a small card at the bottom (saying what it is doing right now); when paused because you are acting on the page, the card says "Paused", and a bar at the top says "You're using the page, so Mika paused · Continue";
 * - Otherwise (no task, or finished and collapsed again): the usual input bar.
 */
object PageAskModel {
    fun mode(state: TaskState?, open: Boolean): PageAskMode = when {
        open -> PageAskMode.Panel
        state != null && state.isActive() -> PageAskMode.Card
        else -> PageAskMode.Bar
    }

    /** You are acting on the page yourself, and Mika has stopped to wait for you to tap "Continue". */
    fun pausedForUser(state: TaskState?): Boolean =
        state is TaskState.Held && state.reason.code == "paused" && state.reason.why == TaskGate.USER_ON_PAGE

    /** A glowing edge around the page: Mika is working (not waiting for you, not paused). */
    fun glow(state: TaskState?): Boolean = state is TaskState.Running

    /** Mika needs your reply (an answer, approval, takeover, a hand on the page): the panel opens by itself when this is entered from another state. */
    fun needsYou(state: TaskState?): Boolean = when (state) {
        is TaskState.WaitingInput, is TaskState.WaitingConfirmation, is TaskState.WaitingTakeover -> true
        is TaskState.Held -> state.reason.needsYou
        else -> false
    }

    /**
     * How the panel should change when the state goes from [before] to [after]: true opens, false collapses, null leaves it.
     * When paused because you are acting on the page, it collapses into the small card (out of the page's way); when Mika newly needs your reply, it opens.
     */
    fun follow(before: TaskState?, after: TaskState?): Boolean? = when {
        pausedForUser(after) && !pausedForUser(before) -> false
        needsYou(after) && !needsYou(before) -> true
        else -> null
    }
}
