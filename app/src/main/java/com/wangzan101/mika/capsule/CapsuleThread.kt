// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.capsule

import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.core.agent.Conversation
import com.wangzan101.mika.core.agent.DeskTurn
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.agent.Turn
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.tool.PACKAGE_NAME_RE
import com.wangzan101.mika.settings.ui.StatusCopy
import com.wangzan101.mika.chat.ui.answerParts
import com.wangzan101.mika.task.SteerNote
import com.wangzan101.mika.chat.ui.steerLabel
import com.wangzan101.mika.chat.ui.steersAroundDraft

/**
 * One item in the chat card. [key] stays stable within a conversation (by run record ID when there is one, otherwise by this turn's position in the conversation):
 * when older turns load above, or the turn in progress gets recorded into the conversation, the list uses it to stay in place.
 */
sealed interface ThreadItem {
    val key: String

    /** What you said (your own words and messages added while the task runs): a small bubble on the right; [note] is the line under an added message saying where it went ("Got it — the next step will adjust the current task"), null if none. */
    data class User(override val key: String, val text: String, val note: String? = null) : ThreadItem

    /** A line of small text: the one-line summary of a turn that operated an app or web page ("✓ WeChat · Done"), or the line for a plain chat that didn't work out, stopped, or is still thinking. */
    data class Note(override val key: String, val text: String, val kind: CapsuleKind) : ThreadItem

    /**
     * Mika's full answer (raw Markdown, laid out in the card); with [streaming] it is still being written.
     * With [cut] it is the part interrupted by a steer (faded like in the chat screen, with an "Interrupted by your message" line below).
     */
    data class Answer(override val key: String, val text: String, val streaming: Boolean = false, val cut: Boolean = false) : ThreadItem
}

/** The chat card's thread, oldest at the top and newest at the bottom; with [hasEarlier] there are older turns above not loaded yet; [title] is the conversation title (its first message). */
data class ChatThread(val items: List<ThreadItem>, val hasEarlier: Boolean = false, val title: String? = null) {
    /** Which item to stop at when opened: your latest message goes at the top of the visible area, so reading starts from that question and answer; with no message from you, from the beginning. */
    val anchor: Int get() = items.indexOfLast { it is ThreadItem.User }.coerceAtLeast(0)
}

/** A turn already recorded in the conversation, with the apps and sites it operated ([places], read from the run record; empty for plain chat or when the record has been cleared). */
data class PastTurn(val turn: Turn, val places: List<String> = emptyList())

/**
 * How the chat card's thread is arranged (pure logic): the turns already recorded in the conversation (the same [com.wangzan101.mika.chat.ConversationStore] as the chat screen) come first,
 * followed by the tasks in this conversation right now that are not recorded yet. A turn that operated an app keeps only one line and the answer, without steps, screen images or sources.
 * Only the latest [PAGE] turns are arranged at first; scrolling to the top arranges [PAGE] more turns before them.
 */
object CapsuleThreads {
    const val PAGE = 10

    /**
     * [past] is every turn recorded in this conversation, of which the last [shown] are arranged; [live] are tasks not recorded yet (see [liveTail]),
     * [livePlaces] gives the apps and sites they operated; [summarizing] are the runs (run IDs) whose post-stop wrap-up is still being written.
     */
    fun build(
        past: List<PastTurn>, shown: Int, live: List<CardRun>, summarizing: Set<String> = emptySet(),
        livePlaces: (CardRun) -> List<String> = { emptyList() },
    ): ChatThread {
        val from = (past.size - shown).coerceAtLeast(0)
        val items = (from until past.size).flatMap { i -> pastItems(i, past[i], summarizing) } +
            live.flatMap { liveItems(it, livePlaces(it), summarizing) }
        val title = past.firstOrNull()?.turn?.userText ?: live.firstOrNull()?.run?.goal
        return ChatThread(items, hasEarlier = from > 0, title = title?.takeIf(String::isNotBlank))
    }

    /**
     * Tasks of this conversation ([conversationId]) in the card that are not recorded in the conversation yet: if the recorded turn carries the same run record ID (present in [recorded]), the recorded one is used;
     * those that ended before a record was started (cancelled while queued) only use the recorded one. Ended ones first (earlier ended on top), in-progress ones after.
     */
    fun liveTail(runs: List<CardRun>, conversationId: String, recorded: Set<String>): List<CardRun> {
        val mine = runs.filter { r ->
            r.run.conversationId == conversationId && (r.run.runId?.let { it !in recorded } ?: r.kind.active)
        }
        val (active, ended) = mine.partition { it.kind.active }
        return ended.reversed() + active
    }

    /** A recorded turn: what you said (and the added messages), the line when it operated an app, then the answer or the reason it didn't work out; for a stopped one, the wrap-up added after stopping. */
    fun pastItems(index: Int, t: PastTurn, summarizing: Set<String> = emptySet()): List<ThreadItem> {
        val turn = t.turn
        val base = turn.runId?.let { "r$it" } ?: "p$index"
        // Replies from the front desk and front desk reports are both normal replies (a report turn has no user message, so no user bubble is drawn above it)
        val kind = when {
            Conversation.replied(turn) -> CapsuleKind.Done
            turn.status == "cancelled" -> CapsuleKind.Cancelled
            else -> CapsuleKind.Failed
        }
        val answer = when (kind) {
            CapsuleKind.Done -> answerParts(turn.outcome).first
            CapsuleKind.Failed -> DeskTurn.failure(turn) ?: turn.outcome
            else -> Conversation.stopSummary(turn).orEmpty()
        }
        // The user's own words, then the added messages; the part of a reply that was already finished before a steer and interrupted by it comes before the steer (same as the chat screen)
        val users = listOfNotNull(turn.userText.takeIf(String::isNotBlank)?.let { ThreadItem.User("$base-u0", it) }) +
            turn.steers.withIndex().filter { it.value.isNotBlank() }.flatMap { (i, text) ->
                listOfNotNull(
                    turn.finishedReplies.getOrNull(i)?.takeIf(String::isNotBlank)?.let { ThreadItem.Answer("$base-f${i + 1}", it) },
                    turn.interruptedReplies.getOrNull(i)?.takeIf(String::isNotBlank)?.let { ThreadItem.Answer("$base-c${i + 1}", it, cut = true) },
                    ThreadItem.User("$base-u${i + 1}", text),
                )
            }
        return users + ended(base, kind, t.places, answer, pending = kind == CapsuleKind.Cancelled && turn.runId in summarizing)
    }

    /** One not yet recorded in the conversation: while in progress the answer is written out as it goes; while waiting for your answer or approval it is that question; once ended it is the same as a recorded one. */
    fun liveItems(r: CardRun, places: List<String>, summarizing: Set<String> = emptySet()): List<ThreadItem> {
        val run = r.run
        val base = run.runId?.let { "r$it" } ?: "l${run.key}"
        // While the task is waiting for the user, a steer only takes effect after it continues; the small line under the added message says so
        val paused = r.kind == CapsuleKind.NeedTakeover || r.kind == CapsuleKind.NeedConfirm ||
            r.kind == CapsuleKind.NeedAnswer || r.kind == CapsuleKind.NeedStep || r.kind == CapsuleKind.Held
        // The user's own words, then the messages added while running (with where they went, same wording as the chat screen); the part of a reply that was already finished before a steer and interrupted by it comes before the steer.
        // Steers not yet given to the model go after the answer being written (same as the chat screen, see steersAroundDraft)
        fun steer(n: SteerNote) = listOfNotNull(
            n.finished?.takeIf(String::isNotBlank)?.let { ThreadItem.Answer("$base-f${n.id}", it) },
            n.interrupted?.takeIf(String::isNotBlank)?.let { ThreadItem.Answer("$base-c${n.id}", it, cut = true) },
            ThreadItem.User("$base-s${n.id}", n.text, steerLabel(n.state, paused)),
        )
        val (joined, waiting) = steersAroundDraft(run.steers)
        val user = listOfNotNull(run.goal.takeIf(String::isNotBlank)?.let { ThreadItem.User("$base-u0", it) }) + joined.flatMap(::steer)
        val rest = when (val s = run.state) {
            is TaskState.Succeeded -> ended(base, CapsuleKind.Done, places, s.answer)
            is TaskState.Failed -> ended(base, CapsuleKind.Failed, places, s.reason)
            TaskState.Cancelled -> ended(base, CapsuleKind.Cancelled, places, "", pending = run.runId in summarizing)
            else -> {
                val note = if (places.isNotEmpty()) ThreadItem.Note("$base-n", appLine(places, r.kind), r.kind) else null
                val answer = when (val c = CapsuleCards.content(r)) {
                    is CardContent.Question -> ThreadItem.Answer("$base-a", c.prompt)
                    is CardContent.Confirm -> ThreadItem.Answer("$base-a", c.title + "\n" + c.body)
                    is CardContent.Takeover -> ThreadItem.Answer("$base-a", listOf(c.need, c.body).filter(String::isNotBlank).joinToString("\n"))
                    is CardContent.Held -> ThreadItem.Note("$base-a", c.why, r.kind)
                    else -> run.exchange?.draft?.takeIf(String::isNotBlank)
                        ?.let { ThreadItem.Answer("$base-a", it, streaming = true) }
                        // No text written yet: say what it is doing right now (when in an app, that line already says it)
                        ?: ThreadItem.Note("$base-a", r.line, r.kind).takeIf { note == null && r.line.isNotBlank() }
                }
                listOfNotNull(note, answer)
            }
        }
        return user + rest + waiting.flatMap(::steer)
    }

    /**
     * An ended turn: the line when it operated an app (plain chat only has a line when it didn't work out or stopped), then the full answer.
     * With [pending] the post-stop wrap-up is still being written: a "Wrapping up what was done…" line under that line.
     */
    private fun ended(base: String, kind: CapsuleKind, places: List<String>, answer: String, pending: Boolean = false): List<ThreadItem> {
        val line = when {
            places.isNotEmpty() -> appLine(places, kind)
            kind == CapsuleKind.Failed -> CapsuleCards.status(kind)
            kind == CapsuleKind.Cancelled -> CapsuleCards.status(kind)
            else -> null
        }
        val text = answer.trim()
        return listOfNotNull(
            line?.let { ThreadItem.Note("$base-n", it, kind) },
            if (pending && text.isEmpty()) ThreadItem.Note("$base-s", StatusCopy.STOP_SUMMARIZING, kind) else null,
            text.takeIf(String::isNotEmpty)?.let { ThreadItem.Answer("$base-a", it) },
        )
    }

    /** The one-line summary of a turn that operated apps: "✓ WeChat, Taobao · Done" "12306 · Didn't work out"; lists at most two places. */
    fun appLine(places: List<String>, kind: CapsuleKind): String {
        val where = places.take(2).joinToString(tr(R.string.list_sep)) + if (places.size > 2) tr(R.string.and_more) else ""
        val mark = if (kind == CapsuleKind.Done) "✓ " else ""
        return "$mark$where · ${CapsuleCards.status(kind)}"
    }

    /** Apps and sites actually operated this turn (activity targets are package names or "网站 <domain>" (site <domain>)), deduplicated in order; package names become app names. */
    fun places(acts: List<RunEvent.Activity>, appLabel: (String) -> String): List<String> =
        acts.mapNotNull { a ->
            val t = a.target?.trim().orEmpty()
            when {
                t.startsWith(SITE_PREFIX) -> t.removePrefix(SITE_PREFIX).trim().ifEmpty { null }
                PACKAGE_NAME_RE.matches(t) -> appLabel(t)
                else -> null
            }
        }.distinct()

    /** In the run record, the target of a web page screen is written as `网站 <domain>` (site <domain>). */
    private const val SITE_PREFIX = "网站 "
}
