// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat.ui

import com.wangzan101.mika.cap.phone.setup.PhoneSetupPrompt
import com.wangzan101.mika.cap.web.KeptPage
import com.wangzan101.mika.task.SteerNote
import com.wangzan101.mika.task.SteerState

/**
 * Which turn the "Open Settings" row follows: if the run ID matches, it follows that turn; if not (the ID hasn't synced into the conversation yet, or that time no
 * run record was opened) returns -1 and it is attached at the end as before. Returns null, not shown, when it doesn't belong to the current conversation, wasn't triggered, or there is no turn to attach to.
 */
internal fun phoneSetupRow(need: PhoneSetupPrompt.Need?, conversationId: String?, exchanges: List<Exchange>): Int? {
    if (need == null || exchanges.isEmpty()) return null
    if (need.conversationId != null && need.conversationId != conversationId) return null
    val match = need.runId?.let { rid -> exchanges.indexOfFirst { it.runId == rid } } ?: -1
    return if (match >= 0) match else -1
}

/**
 * Row keys the current UI state will produce, in LazyColumn order. Auto-scrolling to the end and "jump to a turn's message" both use this one list,
 * instead of each counting on its own. The conditions match ChatScreen.exchange and its attached rows one to one; the trailing status row takes a LazyList item even when it has no visible content for now.
 */
internal fun chatItemKeys(
    exchanges: List<Exchange>,
    kept: KeptPage?,
    phoneSetupRow: Int?,
    hasBlocked: Boolean,
    calls: CallMarks = CallMarks.None,
    needs: List<String> = emptyList(),
): List<String> = buildList {
    if (exchanges.isEmpty() && !hasBlocked && calls.isEmpty()) add("empty")
    exchanges.forEachIndexed { index, ex ->
        calls.before(index).forEach { add(it.key) }
        if (timeMarkAt(exchanges, index, calls) != null) add(timeMarkKey(index))
        // A front desk row: user bubble, the front desk's words (takes a row even when it has no words)
        if (ex.deskReply != null) {
            if (ex.goal.isNotEmpty()) add("u$index")
            add("r$index")
            if (ex.deskPhotos.isNotEmpty()) add("p$index")
            if (ex.deskVideos.isNotEmpty()) add("vi$index")
            if (ex.miniapps.isNotEmpty()) add("ma$index")
            if (ex.files.isNotEmpty()) add("f$index")
            return@forEachIndexed
        }
        if (ex.goal.isNotEmpty()) add("u$index")
        val active = ex.status.isActive()
        val answering = ex.status == ExchangeStatus.Working && !ex.draft.isNullOrBlank()
        val showSteps = active && !answering
        // When steps aren't running (ended, or writing the summary), steers fold into small text right under the user message
        if (!showSteps) {
            ex.steers.filterNot { it.state == SteerState.Withdrawn }.forEach { note -> add("m$index-${note.id}") }
        }
        if (showSteps) add("s$index")
        if (!ex.draft.isNullOrBlank()) add("d$index")
        add("r$index")
        if (KeptRow.of(ex, kept) != null) add("k$index")
        if (ex.audios.isNotEmpty()) add("au$index")
        if (ex.photos.isNotEmpty()) add("p$index")
        if (ex.videos.isNotEmpty()) add("vi$index")
        if (ex.miniapps.isNotEmpty()) add("ma$index")
        if (ex.files.isNotEmpty()) add("f$index")
        if (ex.runId != null && (ex.memoryNotes.isNotEmpty() || ex.skillNotes.isNotEmpty())) add("m$index")
        if (phoneSetupRow == index) add("ps$index")
    }
    calls.tail.forEach { add(it.key) }
    needs.forEach { add(needCardKey(it)) }
    if (phoneSetupRow == -1 && exchanges.isNotEmpty()) add("phone-setup")
    if (hasBlocked) add("blocked")
}

/**
 * How many rows the current UI state will produce in the LazyColumn. Auto-scrolling to the end must compute its target from this current state, not read the previous frame's
 * LazyListLayoutInfo.totalItemsCount: side effects after sending may run before the new rows are measured, and the old row count would leave the new turn outside the viewport.
 */
internal fun chatItemCount(
    exchanges: List<Exchange>,
    kept: KeptPage?,
    phoneSetupRow: Int?,
    hasBlocked: Boolean,
    calls: CallMarks = CallMarks.None,
    needs: List<String> = emptyList(),
): Int = chatItemKeys(exchanges, kept, phoneSetupRow, hasBlocked, calls, needs).size

/** Row key of the question card at the end of the conversation when the task [taskId] dispatched by the front desk needs you. */
internal fun needCardKey(taskId: String) = "need-$taskId"

/** When two adjacent turns are at least this far apart, a time row is drawn between them. */
internal const val TIME_MARK_GAP_MS = 5 * 60_000L

/** Key of the time row above turn [index]. */
internal fun timeMarkKey(index: Int) = "t$index"

/** The time of this turn: restored turns use the saved time, turns opened this time use the start time; null if neither. */
internal val Exchange.timeMs: Long? get() = atMs ?: startedAt.takeIf { it > 0L }

/**
 * Time of the time row above turn [index]: the first turn draws it if it has a time; later turns only when more than [TIME_MARK_GAP_MS] after the previous turn with a time;
 * null when this turn directly follows a call row (call rows carry their own time) or this turn has no time.
 */
internal fun timeMarkAt(exchanges: List<Exchange>, index: Int, calls: CallMarks): Long? {
    if (calls.before(index).isNotEmpty()) return null
    val at = exchanges.getOrNull(index)?.timeMs ?: return null
    val previous = (index - 1 downTo 0).firstNotNullOfOrNull { exchanges[it].timeMs }
    return at.takeIf { previous == null || at - previous > TIME_MARK_GAP_MS }
}

/** Key of the target message in [chatItemKeys]; null when the turn or message is no longer there. */
internal fun chatTargetKey(exchanges: List<Exchange>, target: ChatTarget): String? {
    if (target is ChatTarget.Call) return callStartKey(target.callId)
    val turn = target.turnIndex
    val ex = exchanges.getOrNull(turn) ?: return null
    return when (target) {
        is ChatTarget.Message -> {
            val note = target.steerIndex?.let { visibleSteer(ex, it) }
            val showSteps = ex.status.isActive() && !(ex.status == ExchangeStatus.Working && !ex.draft.isNullOrBlank())
            // While working, a steer is a step among the steps (no row of its own); only after folding into small text (ended / writing summary) does it have its own row to jump to
            if (target.steerIndex != null && note != null && !showSteps) "m$turn-${note.id}" else turnStartKey(turn, ex)
        }
        is ChatTarget.Reply -> turnStartKey(turn, ex)
        is ChatTarget.Files -> if (ex.files.isNotEmpty()) "f$turn" else turnStartKey(turn, ex)
        is ChatTarget.Status -> "r$turn"
        is ChatTarget.Call -> callStartKey(target.callId)
    }
}

/** Withdrawn steers aren't shown in the chat screen, so they are skipped when looking up by position. */
private fun visibleSteer(ex: Exchange, index: Int): SteerNote? =
    ex.steers.filterNot { it.state == SteerState.Withdrawn }.getOrNull(index)

/** The start of this turn: jump to the user bubble if there is one, otherwise fall back to the result card. */
private fun turnStartKey(turnIndex: Int, ex: Exchange): String =
    if (ex.goal.isNotEmpty()) "u$turnIndex" else "r$turnIndex"

private val ChatTarget.turnIndex: Int
    get() = when (this) {
        is ChatTarget.Message -> this.turnIndex
        is ChatTarget.Reply -> this.turnIndex
        is ChatTarget.Files -> this.turnIndex
        is ChatTarget.Status -> this.turnIndex
        is ChatTarget.Call -> -1
    }
