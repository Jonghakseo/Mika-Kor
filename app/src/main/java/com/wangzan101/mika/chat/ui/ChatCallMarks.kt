// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.chat.ui

import com.wangzan101.mika.chat.ConversationCall

/**
 * The lines of small light text for voice calls on the chat screen: what was said in the call is laid out turn by turn in the conversation as usual, with one line before and after, "Voice call · 9:41" and "Call ended · 3:12";
 * a call where nothing was said takes only one line, "Voice call · 0:05 · nothing said", placed in the conversation by the time it connected.
 */
internal sealed interface CallMark {
    val call: ConversationCall
    /** The line before the first turn spoken in the call; it is also this line while still in the call, or when nothing was said yet but the call hasn't hung up. */
    data class Start(override val call: ConversationCall) : CallMark
    /** The line after the last turn spoken in the call. */
    data class End(override val call: ConversationCall) : CallMark
    /** Hung up without anything said: only this line. */
    data class Silent(override val call: ConversationCall) : CallMark
}

/** This row's key in the list. The opening row (and the nothing-said row) uses [callStartKey]; jumping here from the call log jumps to it. */
internal val CallMark.key: String
    get() = when (this) {
        is CallMark.End -> "call-end-${call.id}"
        else -> callStartKey(call.id)
    }

internal fun callStartKey(callId: String) = "call-$callId"

/** The call rows to insert before each turn ([before], by turn index), and the ones after all turns ([tail]). */
internal class CallMarks(private val before: Map<Int, List<CallMark>>, val tail: List<CallMark>) {
    fun before(index: Int): List<CallMark> = before[index].orEmpty()
    fun isEmpty() = before.isEmpty() && tail.isEmpty()

    companion object {
        val None = CallMarks(emptyMap(), emptyList())
    }
}

/**
 * Lays out the call rows from the stored turns ([Exchange.callId], [Exchange.atMs]) and the call log.
 * - A call with turns: a start row before the first turn, an end row after the last turn (no end drawn while not hung up yet); if the call log entry is lost the start is still drawn, with the time taken from the first turn.
 * - A call without turns: placed before the first turn stored after it connected; when no turn was stored after it, placed at the end.
 */
internal fun callMarks(exchanges: List<Exchange>, calls: List<ConversationCall>): CallMarks {
    if (calls.isEmpty() && exchanges.none { it.callId != null }) return CallMarks.None
    val byId = calls.associateBy { it.id }
    // (turn to place it before, sort time, row); an index equal to the number of turns means it goes at the end
    val placed = mutableListOf<Triple<Int, Long, CallMark>>()
    val segments = exchanges.withIndex().filter { it.value.callId != null }.groupBy { it.value.callId!! }
    segments.forEach { (id, rows) ->
        val first = rows.first().index
        val last = rows.last().index
        val call = byId[id] ?: ConversationCall(id, rows.first().value.atMs ?: 0L)
        placed += Triple(first, call.startMs, CallMark.Start(call))
        call.endMs?.let { placed += Triple(last + 1, it, CallMark.End(call)) }
    }
    calls.filter { it.id !in segments }.forEach { call ->
        val at = exchanges.indexOfFirst { ex -> ex.atMs.let { it == null || it > call.startMs } }.let { if (it < 0) exchanges.size else it }
        placed += Triple(at, call.startMs, if (call.endMs == null) CallMark.Start(call) else CallMark.Silent(call))
    }
    val sorted = placed.sortedWith(compareBy({ it.first }, { it.second }))
    val before = sorted.filter { it.first < exchanges.size }.groupBy({ it.first }, { it.third })
    return CallMarks(before, sorted.filter { it.first >= exchanges.size }.map { it.third })
}
